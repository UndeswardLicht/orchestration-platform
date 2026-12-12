package dev.ltp.control.run;

import static dev.ltp.control.BrowserCsrf.browserCsrf;
import static dev.ltp.control.auth.AuthTestSupport.PASSWORD;
import static dev.ltp.control.auth.AuthTestSupport.TEST_LOGIN_PREFIX;
import static dev.ltp.control.auth.AuthTestSupport.login;
import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.matchesPattern;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import dev.ltp.control.IntegrationTest;
import dev.ltp.control.auth.Role;
import dev.ltp.control.auth.UserRepository;
import dev.ltp.control.auth.UserService;
import dev.ltp.control.scenario.ScenarioService;
import dev.ltp.control.token.TokenService;
import dev.ltp.control.worker.WorkerProperties;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.RequestPostProcessor;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * US-15: a pipeline starts a run with an API token. The acceptance criterion (202 and a run id), the
 * {@code Location} of the run, and the run's {@code source}: API for a token, UI for the web app, in the run, the
 * run list and the {@code run.started} audit entry. A revoked token starts nothing; a pipeline can cancel its run
 * with the same token. The start is the same handler as US-03, so its checks are tested in {@link RunApiTests}.
 *
 * <p>Transactional: every test is rolled back. Only the test's own workers are free.
 */
@IntegrationTest
@Transactional
class CiStartApiTests {

    @Autowired
    MockMvc mvc;

    @Autowired
    JsonMapper json;

    @Autowired
    JdbcTemplate jdbc;

    @Autowired
    UserService userService;

    @Autowired
    UserRepository users;

    @Autowired
    ScenarioService scenarioService;

    @Autowired
    WorkerProperties workerProperties;

    @PersistenceContext
    EntityManager entityManager;

    MockHttpSession developer;
    String developerLogin;
    long scenarioId;

    @BeforeEach
    void aDeveloperAScenarioAndOneFreeWorker() throws Exception {
        jdbc.update("update workers set status = 'OFFLINE'");
        developerLogin = TEST_LOGIN_PREFIX + "ci-" + System.nanoTime();
        userService.create(developerLogin, null, PASSWORD, Role.DEVELOPER);
        developer = login(mvc, developerLogin, PASSWORD);
        long adminId = users.findActiveByLogin(IntegrationTest.ADMIN_LOGIN).orElseThrow().getId();
        scenarioId = scenarioService.create("it-ci-scenario-" + System.nanoTime(), null, RunApiTests.SCRIPT, adminId).id();
        FakeWorker.register(mvc, json, workerProperties.registrationToken(), "it-ci-worker-" + System.nanoTime());
    }

    // --- Acceptance criterion ------------------------------------------------------------------------

    @Test
    void givenAValidTokenWhenThePipelineStartsARunWithScenarioAndTargetThenItGets202AndARunId() throws Exception {
        String token = newToken();

        // Only the token: no session cookie, no CSRF header, as a CI job sends it
        JsonNode started = read(startWith(bearer(token))
                .andExpect(status().isAccepted())
                .andExpect(header().string(HttpHeaders.LOCATION, matchesPattern("/api/v1/runs/\\d+")))
                .andExpect(jsonPath("$.status").value("QUEUED")));
        long runId = started.path("runId").asLong();
        assertThat(runId).isPositive();

        String location = "/api/v1/runs/" + runId;
        JsonNode run = read(mvc.perform(get(location).with(bearer(token))).andExpect(status().isOk())).path("run");
        assertThat(run.path("id").asLong()).isEqualTo(runId);
        assertThat(run.path("status").asString()).isEqualTo("QUEUED");
        assertThat(run.path("scenarioId").asLong()).isEqualTo(scenarioId);
        assertThat(run.path("targetUrl").asString()).isEqualTo(RunApiTests.TARGET);
    }

    // --- Where the run came from (v2 notes, S3 exit demo) --------------------------------------------------

    @Test
    void aRunStartedWithATokenIsSourceApiInTheRunTheListAndTheAudit() throws Exception {
        String token = newToken();
        long runId = idOf(startWith(bearer(token)).andExpect(status().isAccepted()));
        endOfRequest();

        assertThat(runDto(runId).path("source").asString()).isEqualTo("API");
        assertThat(listed(runId).path("source").asString()).isEqualTo("API");
        assertThat(jdbc.queryForObject("select source from runs where id = ?", String.class, runId)).isEqualTo("API");

        Map<String, Object> entry = jdbc.queryForMap(
                "select actor_kind, actor, details->>'source' as source from audit_log"
                        + " where action = 'run.started' and (details->>'run')::bigint = ?",
                runId);
        assertThat(entry.get("actor_kind")).isEqualTo("TOKEN");
        assertThat(entry.get("actor")).isEqualTo(developerLogin);
        assertThat(entry.get("source")).isEqualTo("API");
    }

    @Test
    void aRunStartedInTheWebAppStaysSourceUi() throws Exception {
        long runId = idOf(startWith(webApp()).andExpect(status().isAccepted()));
        endOfRequest();

        assertThat(runDto(runId).path("source").asString()).isEqualTo("UI");
        assertThat(jdbc.queryForObject(
                        "select details->>'source' from audit_log where action = 'run.started' and (details->>'run')::bigint = ?",
                        String.class,
                        runId))
                .isEqualTo("UI");
    }

    // --- Around the start ----------------------------------------------------------------------------

    @Test
    void aRevokedTokenStartsNoRun() throws Exception {
        JsonNode created = createToken();
        String token = created.path("value").asString();
        mvc.perform(delete("/api/v1/tokens/" + created.path("token").path("id").asLong())
                        .session(developer)
                        .with(browserCsrf()))
                .andExpect(status().isNoContent());
        Integer before = jdbc.queryForObject("select count(*) from runs", Integer.class);

        startWith(bearer(token))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.detail").value(TokenService.Refusal.REVOKED.detail()));

        assertThat(jdbc.queryForObject("select count(*) from runs", Integer.class)).isEqualTo(before);
    }

    @Test
    void thePipelineCanCancelItsRunWithTheSameToken() throws Exception {
        String token = newToken();
        long runId = idOf(startWith(bearer(token)).andExpect(status().isAccepted()));

        mvc.perform(post("/api/v1/runs/" + runId + "/cancel").with(bearer(token)))
                .andExpect(status().isAccepted())
                .andExpect(jsonPath("$.status").value("CANCELLING"));
    }

    // --- Helpers -------------------------------------------------------------------------------------

    static RequestPostProcessor bearer(String token) {
        return request -> {
            request.addHeader(HttpHeaders.AUTHORIZATION, "Bearer " + token);
            return request;
        };
    }

    JsonNode createToken() throws Exception {
        return read(mvc.perform(post("/api/v1/tokens")
                        .session(developer)
                        .with(browserCsrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\": \"GitHub Actions\"}"))
                .andExpect(status().isCreated()));
    }

    String newToken() throws Exception {
        return createToken().path("value").asString();
    }

    /** The web app's sign-in: its session cookie and its CSRF header. */
    RequestPostProcessor webApp() {
        return request -> {
            request.setSession(developer);
            return browserCsrf().postProcessRequest(request);
        };
    }

    /** {@code POST /api/v1/runs} with one worker, signed in as {@code signIn} says. */
    ResultActions startWith(RequestPostProcessor signIn) throws Exception {
        return mvc.perform(post("/api/v1/runs")
                .contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsString(RunApiTests.body(scenarioId, 1)))
                .with(signIn));
    }

    JsonNode read(ResultActions result) throws Exception {
        return json.readTree(result.andReturn().getResponse().getContentAsString());
    }

    long idOf(ResultActions result) throws Exception {
        return read(result).path("runId").asLong();
    }

    JsonNode runDto(long runId) throws Exception {
        return read(mvc.perform(get("/api/v1/runs/" + runId).session(developer)).andExpect(status().isOk()))
                .path("run");
    }

    JsonNode listed(long runId) throws Exception {
        JsonNode items = read(mvc.perform(get("/api/v1/runs?size=100").session(developer)).andExpect(status().isOk()))
                .path("items");
        return items.valueStream()
                .filter(run -> run.path("id").asLong() == runId)
                .findFirst()
                .orElseThrow(() -> new AssertionError("run " + runId + " not in the list"));
    }

    /** One transaction for the whole test: write what is pending and forget the loaded entities, as a request end would. */
    void endOfRequest() {
        entityManager.flush();
        entityManager.clear();
    }
}
