package dev.ltp.control.audit;

import static dev.ltp.control.BrowserCsrf.browserCsrf;
import static dev.ltp.control.auth.AuthTestSupport.PASSWORD;
import static dev.ltp.control.auth.AuthTestSupport.TEST_LOGIN_PREFIX;
import static dev.ltp.control.auth.AuthTestSupport.login;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import dev.ltp.control.IntegrationTest;
import dev.ltp.control.auth.Role;
import dev.ltp.control.auth.User;
import dev.ltp.control.auth.UserService;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * The audit log (NFR-06): actions land in {@code audit_log}, admins read and filter it, old entries are
 * deleted after the retention. Tests are rolled back, but refusals and failed sign-ins are committed on
 * purpose (they must survive a rollback), so every test looks only at its own logins or time window.
 */
@IntegrationTest
@Transactional
class AuditApiTests {

    static final String URL = "/api/v1/admin/audit";

    @Autowired
    MockMvc mvc;

    @Autowired
    JdbcTemplate jdbc;

    @Autowired
    JsonMapper json;

    @Autowired
    UserService userService;

    @Autowired
    AuditRetention retention;

    @Autowired
    AuditProperties properties;

    MockHttpSession admin;

    @BeforeEach
    void signIn() throws Exception {
        admin = login(mvc, IntegrationTest.ADMIN_LOGIN, IntegrationTest.ADMIN_PASSWORD);
    }

    // --- What is written -----------------------------------------------------------------------------

    @Test
    void aLimitsChangeIsStoredWithTheAdminTheAddressAndTheFactsInTheirOrder() throws Exception {
        Instant before = Instant.now().minusSeconds(1);

        mvc.perform(put("/api/v1/settings/limits")
                        .session(admin)
                        .with(browserCsrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"maxRps\": 500, \"maxDurationSec\": 900, \"k6Cpus\": 2, \"k6MemoryMb\": 1024, \"warmupSec\": 15}"))
                .andExpect(status().isOk());

        JsonNode entry = newest(page("?action=limits.changed&from=" + before));
        assertThat(entry.path("actorKind").asString()).isEqualTo("USER");
        assertThat(entry.path("actor").asString()).isEqualTo(IntegrationTest.ADMIN_LOGIN);
        assertThat(entry.path("ip").asString()).isEqualTo("127.0.0.1");
        assertThat(entry.path("details").propertyNames())
                .containsExactly("maxRps", "maxDurationSec", "k6Cpus", "k6MemoryMb", "warmupSec");
        assertThat(entry.path("details").path("maxRps").asString()).isEqualTo("1000->500");
    }

    @Test
    void aFailedSignInIsStoredUnderTheTriedLoginAlthoughTheAnswerStaysTheSame() throws Exception {
        String tried = TEST_LOGIN_PREFIX + "nobody-" + System.nanoTime();

        mvc.perform(post("/api/v1/auth/login")
                        .with(browserCsrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"login\": \"" + tried + "\", \"password\": \"wrong-password\"}"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.detail").value("Invalid login or password"));
        mvc.perform(post("/api/v1/auth/login")
                        .with(browserCsrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"login\": \"" + IntegrationTest.ADMIN_LOGIN + "\", \"password\": \"wrong-password\"}"))
                .andExpect(status().isUnauthorized());

        JsonNode entry = newest(page("?action=auth.sign_in_failed&actor=" + tried));
        assertThat(entry.path("actorKind").asString()).isEqualTo("ANONYMOUS");
        assertThat(entry.path("actor").asString()).isEqualTo(tried);
        assertThat(entry.path("ip").asString()).isEqualTo("127.0.0.1");
        assertThat(entry.path("details").path("reason").asString()).isEqualTo("bad_credentials");
        assertThat(page("?action=auth.sign_in_failed&actor=" + IntegrationTest.ADMIN_LOGIN).path("total").asLong())
                .as("a wrong password for an existing login is recorded the same way")
                .isPositive();
    }

    @Test
    void aVeryLongTriedLoginIsCutTo100Characters() throws Exception {
        String tried = "x".repeat(150) + System.nanoTime();

        mvc.perform(post("/api/v1/auth/login")
                        .with(browserCsrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"login\": \"" + tried + "\", \"password\": \"wrong-password\"}"))
                .andExpect(status().isUnauthorized());

        assertThat(jdbc.queryForObject(
                        "select count(*) from audit_log where action = 'auth.sign_in_failed' and actor = ?",
                        Long.class, tried.substring(0, Audit.MAX_ACTOR)))
                .isOne();
    }

    @Test
    void creatingAUserAndChangingTheRoleAreStoredUnderTheAdmin() throws Exception {
        String login = TEST_LOGIN_PREFIX + "audited-" + System.nanoTime();
        Instant before = Instant.now().minusSeconds(1);

        String created = mvc.perform(post("/api/v1/users")
                        .session(admin)
                        .with(browserCsrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"login\": \"" + login + "\", \"password\": \"" + PASSWORD + "\", \"role\": \"DEVELOPER\"}"))
                .andExpect(status().isCreated())
                .andReturn()
                .getResponse()
                .getContentAsString();
        long id = json.readTree(created).path("id").asLong();
        mvc.perform(patch("/api/v1/users/" + id)
                        .session(admin)
                        .with(browserCsrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"role\": \"VIEWER\"}"))
                .andExpect(status().isOk());

        JsonNode creation = newest(page("?action=user.created&from=" + before));
        assertThat(creation.path("actor").asString()).isEqualTo(IntegrationTest.ADMIN_LOGIN);
        assertThat(creation.path("details").path("user").asLong()).isEqualTo(id);
        assertThat(creation.path("details").path("login").asString()).isEqualTo(login);
        assertThat(creation.path("details").path("role").asString()).isEqualTo("DEVELOPER");
        assertThat(creation.path("details").has("email")).as("no more personal data than needed").isFalse();

        JsonNode change = newest(page("?action=user.role_changed&from=" + before));
        assertThat(change.path("actor").asString()).isEqualTo(IntegrationTest.ADMIN_LOGIN);
        assertThat(change.path("details").path("role").asString()).isEqualTo("DEVELOPER->VIEWER");
    }

    @Test
    void aUserCreatedWithoutASignedInUserIsStoredAsTheSystem() {
        String login = TEST_LOGIN_PREFIX + "by-system-" + System.nanoTime();

        User user = userService.create(login, null, PASSWORD, Role.VIEWER);

        assertThat(jdbc.queryForMap(
                        "select actor_kind, actor from audit_log where action = 'user.created' and details->>'user' = ?",
                        Long.toString(user.getId())))
                .containsEntry("actor_kind", "SYSTEM")
                .containsEntry("actor", null);
    }

    // --- Reading -------------------------------------------------------------------------------------

    @Test
    void entriesComeNewestFirstInPagesAndCanBeFilteredByActionLoginAndTime() throws Exception {
        String dana = TEST_LOGIN_PREFIX + "Dana-" + System.nanoTime();
        Instant t0 = Instant.now().truncatedTo(ChronoUnit.SECONDS).minus(Duration.ofDays(3));
        insert(t0, "run.started", dana, "{\"run\": 1}");
        insert(t0.plusSeconds(60), "run.refused", dana, "{\"reason\": \"max_rps\"}");
        insert(t0.plusSeconds(120), "run.started", dana, "{\"run\": 2}");
        insert(t0.plusSeconds(180), "run.started", TEST_LOGIN_PREFIX + "someone-else", "{\"run\": 3}");

        JsonNode all = page("?actor=" + dana.toUpperCase());
        assertThat(all.path("total").asLong()).as("login matched ignoring case").isEqualTo(3);
        assertThat(all.path("items").valueStream().map(item -> item.path("details").toString()))
                .containsExactly("{\"run\":2}", "{\"reason\":\"max_rps\"}", "{\"run\":1}");

        assertThat(page("?actor=" + dana + "&action=run.started").path("total").asLong()).isEqualTo(2);
        assertThat(page("?actor=" + dana + "&from=" + t0.plusSeconds(60) + "&to=" + t0.plusSeconds(120))
                        .path("items").valueStream().map(item -> item.path("action").asString()))
                .as("from is inclusive, to exclusive")
                .containsExactly("run.refused");

        JsonNode second = page("?actor=" + dana + "&size=2&page=1");
        assertThat(second.path("total").asLong()).isEqualTo(3);
        assertThat(second.path("page").asInt()).isEqualTo(1);
        assertThat(second.path("size").asInt()).isEqualTo(2);
        assertThat(second.path("items").size()).isOne();
        assertThat(second.path("items").get(0).path("details").path("run").asInt()).isEqualTo(1);
    }

    @Test
    void theActionsListHasEveryActionOnce() throws Exception {
        insert(Instant.now(), "target.verified", TEST_LOGIN_PREFIX + "x", "{}");
        insert(Instant.now(), "target.verified", TEST_LOGIN_PREFIX + "y", "{}");

        String body = mvc.perform(get(URL + "/actions").session(admin))
                .andExpect(status().isOk())
                .andReturn()
                .getResponse()
                .getContentAsString();
        List<String> actions = json.readerForListOf(String.class).readValue(body);
        assertThat(actions).contains("target.verified").doesNotHaveDuplicates().isSorted();
    }

    @Test
    void onlyAdminsReadTheAuditLog() throws Exception {
        for (Role role : List.of(Role.DEVELOPER, Role.VIEWER)) {
            MockHttpSession session = signInAs(role);
            mvc.perform(get(URL).session(session)).andExpect(status().isForbidden());
            mvc.perform(get(URL + "/actions").session(session)).andExpect(status().isForbidden());
        }
        mvc.perform(get(URL)).andExpect(status().isUnauthorized());
    }

    @Test
    void badPagingOrTimesAre400NamingTheParameter() throws Exception {
        mvc.perform(get(URL + "?size=0").session(admin))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errors[0].field").value("size"));
        mvc.perform(get(URL + "?size=201").session(admin)).andExpect(status().isBadRequest());
        mvc.perform(get(URL + "?page=-1").session(admin))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errors[0].field").value("page"));
        mvc.perform(get(URL + "?from=2026-12-02T00:00:00Z&to=2026-12-01T00:00:00Z").session(admin))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errors[0].field").value("to"));
        mvc.perform(get(URL + "?from=yesterday").session(admin)).andExpect(status().isBadRequest());
    }

    // --- Retention -----------------------------------------------------------------------------------

    @Test
    void theRetentionIs90DaysByDefault() {
        assertThat(properties.retention()).isEqualTo(Duration.ofDays(90));
    }

    @Test
    void entriesOlderThanTheRetentionAreDeletedAndThePurgeIsItselfAnEntry() {
        Instant now = Instant.now();
        String who = TEST_LOGIN_PREFIX + "old-" + System.nanoTime();
        insert(now.minus(Duration.ofDays(91)), "run.started", who, "{\"run\": 1}");
        insert(now.minus(Duration.ofDays(89)), "run.started", who, "{\"run\": 2}");

        int deleted = retention.purge(now);

        assertThat(deleted).isOne();
        assertThat(jdbc.queryForList("select details->>'run' from audit_log where actor = ?", String.class, who))
                .containsExactly("2");
        Map<String, Object> purge = jdbc.queryForMap(
                "select actor_kind, details::text as details from audit_log where action = 'audit.purged' order by id desc limit 1");
        assertThat(purge.get("actor_kind")).isEqualTo("SYSTEM");
        assertThat((String) purge.get("details")).contains("\"deleted\":" + deleted).contains("\"retentionDays\":90");
        assertThat(retention.purge(now)).as("nothing left to delete").isZero();
    }

    @Test
    void afterAPurgeOrdinaryDeletesAreRefusedAgain() {
        retention.purge(Instant.now());

        long id = insert(Instant.now(), "run.started", TEST_LOGIN_PREFIX + "keep", "{}");
        assertThat(jdbc.queryForObject("select current_setting('ltp.audit_purge', true)", String.class)).isEqualTo("off");
        try {
            jdbc.update("delete from audit_log where id = ?", id);
            throw new AssertionError("the delete should have been refused");
        } catch (org.springframework.dao.DataAccessException e) {
            assertThat(e).hasMessageContaining("append-only");
        }
    }

    // --- Helpers -------------------------------------------------------------------------------------

    JsonNode page(String query) throws Exception {
        String body = mvc.perform(get(URL + query).session(admin))
                .andExpect(status().isOk())
                .andReturn()
                .getResponse()
                .getContentAsString();
        return json.readTree(body);
    }

    static JsonNode newest(JsonNode page) {
        assertThat(page.path("items").size()).as("an entry should be there").isPositive();
        return page.path("items").get(0);
    }

    long insert(Instant at, String action, String actor, String details) {
        return jdbc.queryForObject(
                "insert into audit_log (at, action, actor_kind, actor, details) values (?, ?, 'USER', ?, cast(? as json))"
                        + " returning id",
                Long.class, java.sql.Timestamp.from(at), action, actor, details);
    }

    MockHttpSession signInAs(Role role) throws Exception {
        String login = TEST_LOGIN_PREFIX + role.name().toLowerCase() + "-" + System.nanoTime();
        userService.create(login, null, PASSWORD, role);
        return login(mvc, login, PASSWORD);
    }
}
