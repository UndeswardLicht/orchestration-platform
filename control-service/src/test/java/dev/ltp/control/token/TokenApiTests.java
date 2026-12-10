package dev.ltp.control.token;

import static dev.ltp.control.BrowserCsrf.browserCsrf;
import static dev.ltp.control.auth.AuthTestSupport.PASSWORD;
import static dev.ltp.control.auth.AuthTestSupport.TEST_LOGIN_PREFIX;
import static dev.ltp.control.auth.AuthTestSupport.login;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import dev.ltp.control.IntegrationTest;
import dev.ltp.control.auth.Role;
import dev.ltp.control.auth.UserService;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * US-24: API tokens for CI. The acceptance criterion (a revoked token gets 401), and the rules around it:
 * shown once and stored as a hash; DEVELOPER rights at most; no CSRF and no session for token calls; a token
 * cannot manage tokens; expiry; owner-only list and revoke; tokens revoked when the owner becomes a VIEWER;
 * audit as {@code TOKEN} with the prefix only; the token never in the logs (BE-4).
 *
 * <p>Transactional: every test is rolled back.
 */
@IntegrationTest
@Transactional
@ExtendWith(OutputCaptureExtension.class)
class TokenApiTests {

    @Autowired
    MockMvc mvc;

    @Autowired
    JsonMapper json;

    @Autowired
    JdbcTemplate jdbc;

    @Autowired
    UserService userService;

    @PersistenceContext
    EntityManager entityManager;

    MockHttpSession developer;
    String developerLogin;

    @BeforeEach
    void aDeveloper() throws Exception {
        developerLogin = TEST_LOGIN_PREFIX + "tokens-" + System.nanoTime();
        userService.create(developerLogin, null, PASSWORD, Role.DEVELOPER);
        developer = login(mvc, developerLogin, PASSWORD);
    }

    // --- Acceptance criterion ------------------------------------------------------------------------

    @Test
    void givenICreatedATokenWhenIRevokeItThenTheNextApiCallWithThatTokenReturns401() throws Exception {
        JsonNode created = create(developer, "{\"name\": \"GitHub Actions\"}").andExpect(status().isCreated()).andReturnJson();
        String token = created.path("value").asString();
        long id = created.path("token").path("id").asLong();

        mvc.perform(get("/api/v1/scenarios").with(bearer(token))).andExpect(status().isOk());

        mvc.perform(delete("/api/v1/tokens/" + id).session(developer).with(browserCsrf())).andExpect(status().isNoContent());

        mvc.perform(get("/api/v1/scenarios").with(bearer(token)))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.detail").value(TokenService.Refusal.REVOKED.detail()));
        assertThat(audit("token.revoked", id)).contains("\"prefix\":\"" + token.substring(0, 12) + "\"");
    }

    // --- Shown once, stored as a hash ----------------------------------------------------------------

    @Test
    void theTokenIsShownOnceAndOnlyItsHashAndPrefixAreStored() throws Exception {
        JsonNode created = create(developer, "{\"name\": \"once\", \"expiry\": \"NEVER\"}").andReturnJson();
        String token = created.path("value").asString();
        long id = created.path("token").path("id").asLong();

        assertThat(token).matches("^ltp_[0-9A-Za-z]{43}$");
        assertThat(created.path("token").path("prefix").asString()).isEqualTo(token.substring(0, 12));
        assertThat(created.path("token").path("status").asString()).isEqualTo("ACTIVE");
        Map<String, Object> row = jdbc.queryForMap("select * from api_tokens where id = ?", id);
        assertThat(row.get("token_hash")).isEqualTo(TokenValue.hash(token));
        assertThat(row.values()).as("no column holds the token").noneMatch(value -> token.equals(String.valueOf(value)));

        String list = list(developer).andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        assertThat(list).contains(token.substring(0, 12)).doesNotContain(token);
    }

    // --- Signing in with a token ---------------------------------------------------------------------

    @Test
    void aTokenSignsInAsItsOwnerWithoutCsrfOrSessionAndTheAuditNamesTheTokenByItsPrefix() throws Exception {
        String token = newToken(developer);
        String host = "token-" + System.nanoTime() + ".us24.test";

        JsonNode target = new Json(mvc.perform(post("/api/v1/targets")
                        .with(bearer(token))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"host\": \"" + host + "\"}")))
                .andExpect(status().isCreated())
                .andReturnJson();
        assertThat(target.path("createdBy").asString()).isEqualTo(developerLogin);

        Map<String, Object> entry = jdbc.queryForMap(
                "select actor_kind, actor, details::text as details from audit_log where action = 'target.created' and details->>'host' = ?",
                host);
        assertThat(entry.get("actor_kind")).isEqualTo("TOKEN");
        assertThat(entry.get("actor")).isEqualTo(developerLogin);
        assertThat((String) entry.get("details")).endsWith("\"token\":\"" + token.substring(0, 12) + "\"}").doesNotContain(token);
    }

    @Test
    void theBearerSchemeIsCaseInsensitiveAndAWrongTokenNeverFallsBackToTheSession() throws Exception {
        String token = newToken(developer);

        mvc.perform(get("/api/v1/scenarios").header(HttpHeaders.AUTHORIZATION, "bearer " + token)).andExpect(status().isOk());
        mvc.perform(get("/api/v1/scenarios").session(developer).header(HttpHeaders.AUTHORIZATION, "Bearer ltp_" + "x".repeat(43)))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.detail").value(TokenService.Refusal.UNKNOWN.detail()));
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "ltp_", "ltp_tooShort", "LTP_0123456789012345678901234567890123456789012", "ghp_0123456789012345678901234567890123456789012"})
    void textThatIsNotAnLtpTokenIs401WithAHint(String text) throws Exception {
        mvc.perform(get("/api/v1/scenarios").header(HttpHeaders.AUTHORIZATION, "Bearer " + text))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.detail").value(TokenService.Refusal.MALFORMED.detail()));
    }

    @Test
    void anAdminsTokenHasDeveloperRightsOnly() throws Exception {
        String admin = TEST_LOGIN_PREFIX + "tokens-admin-" + System.nanoTime();
        userService.create(admin, null, PASSWORD, Role.ADMIN);
        String token = newToken(login(mvc, admin, PASSWORD));

        mvc.perform(get("/api/v1/scenarios").with(bearer(token))).andExpect(status().isOk());
        for (String adminOnly : List.of("/api/v1/users", "/api/v1/admin/audit")) {
            mvc.perform(get(adminOnly).with(bearer(token)))
                    .andExpect(status().isForbidden())
                    .andExpect(jsonPath("$.detail").value("API tokens have DEVELOPER rights at most. Sign in with your password for this action."));
        }
    }

    @Test
    void aTokenCannotListCreateOrRevokeTokens() throws Exception {
        String token = newToken(developer);

        mvc.perform(get("/api/v1/tokens").with(bearer(token)))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.detail").value("API tokens cannot list API tokens. Sign in with your password."));
        mvc.perform(post("/api/v1/tokens").with(bearer(token)).contentType(MediaType.APPLICATION_JSON).content("{\"name\": \"x\"}"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.detail").value("API tokens cannot create API tokens. Sign in with your password."));
        mvc.perform(delete("/api/v1/tokens/1").with(bearer(token)))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.detail").value("API tokens cannot revoke API tokens. Sign in with your password."));
    }

    // --- Lifetime -------------------------------------------------------------------------------------

    @Test
    void theDefaultLifetimeIs90DaysAndNeverMeansNoExpiry() throws Exception {
        JsonNode standard = create(developer, "{\"name\": \"default\"}").andReturnJson().path("token");
        JsonNode never = create(developer, "{\"name\": \"never\", \"expiry\": \"NEVER\"}").andReturnJson().path("token");
        JsonNode month = create(developer, "{\"name\": \"month\", \"expiry\": \"DAYS_30\"}").andReturnJson().path("token");

        assertThat(lifetime(standard)).isEqualTo(Duration.ofDays(90));
        assertThat(lifetime(month)).isEqualTo(Duration.ofDays(30));
        assertThat(never.path("expiresAt").isNull()).isTrue();
    }

    @Test
    void anExpiredTokenIs401AndListedAsExpired() throws Exception {
        JsonNode created = create(developer, "{\"name\": \"short\", \"expiry\": \"DAYS_30\"}").andReturnJson();
        String token = created.path("value").asString();
        long id = created.path("token").path("id").asLong();
        jdbc.update("update api_tokens set created_at = now() - interval '31 days', expires_at = now() - interval '1 second' where id = ?", id);
        endOfRequest();

        mvc.perform(get("/api/v1/scenarios").with(bearer(token)))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.detail").value(TokenService.Refusal.EXPIRED.detail()));
        list(developer).andExpect(jsonPath("$[0].status").value("EXPIRED"));
    }

    @Test
    void aUseIsRecordedAtMostOnceAMinute() throws Exception {
        JsonNode created = create(developer, "{\"name\": \"used\"}").andReturnJson();
        String token = created.path("value").asString();
        long id = created.path("token").path("id").asLong();
        assertThat(created.path("token").path("lastUsedAt").isNull()).isTrue();

        mvc.perform(get("/api/v1/scenarios").with(bearer(token))).andExpect(status().isOk());
        endOfRequest();
        Instant first = lastUsed(id);
        mvc.perform(get("/api/v1/scenarios").with(bearer(token))).andExpect(status().isOk());

        assertThat(first).isNotNull();
        endOfRequest();
        assertThat(lastUsed(id)).isEqualTo(first);
        list(developer).andExpect(jsonPath("$[0].lastUsedAt").isNotEmpty());
    }

    // --- Who may do what ------------------------------------------------------------------------------

    @Test
    void viewersHaveNoTokens() throws Exception {
        String viewer = TEST_LOGIN_PREFIX + "tokens-viewer-" + System.nanoTime();
        userService.create(viewer, null, PASSWORD, Role.VIEWER);
        MockHttpSession session = login(mvc, viewer, PASSWORD);

        list(session).andExpect(status().isForbidden());
        create(session, "{\"name\": \"mine\"}").andExpect(status().isForbidden());
    }

    @Test
    void everyoneSeesAndRevokesOnlyTheirOwnTokens() throws Exception {
        long mine = create(developer, "{\"name\": \"mine\"}").andReturnJson().path("token").path("id").asLong();
        String other = TEST_LOGIN_PREFIX + "tokens-other-" + System.nanoTime();
        userService.create(other, null, PASSWORD, Role.ADMIN);
        MockHttpSession admin = login(mvc, other, PASSWORD);

        list(admin).andExpect(status().isOk()).andExpect(jsonPath("$.length()").value(0));
        mvc.perform(delete("/api/v1/tokens/" + mine).session(admin).with(browserCsrf()))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.detail").value("No API token of yours with id " + mine));
        list(developer).andExpect(jsonPath("$[0].status").value("ACTIVE"));
    }

    @Test
    void revokingTwiceChangesNothingAndIsAuditedOnce() throws Exception {
        long id = create(developer, "{\"name\": \"twice\"}").andReturnJson().path("token").path("id").asLong();

        mvc.perform(delete("/api/v1/tokens/" + id).session(developer).with(browserCsrf())).andExpect(status().isNoContent());
        endOfRequest();
        Instant revokedAt = jdbc.queryForObject("select revoked_at from api_tokens where id = ?", OffsetDateTime.class, id).toInstant();
        mvc.perform(delete("/api/v1/tokens/" + id).session(developer).with(browserCsrf())).andExpect(status().isNoContent());
        endOfRequest();

        assertThat(jdbc.queryForObject("select revoked_at from api_tokens where id = ?", OffsetDateTime.class, id).toInstant())
                .isEqualTo(revokedAt);
        assertThat(jdbc.queryForObject(
                        "select count(*) from audit_log where action = 'token.revoked' and (details->>'tokenId')::bigint = ?", Integer.class, id))
                .isEqualTo(1);
    }

    @Test
    void whenTheOwnerBecomesAViewerAllTheirTokensAreRevoked() throws Exception {
        JsonNode first = create(developer, "{\"name\": \"ci one\"}").andReturnJson();
        JsonNode second = create(developer, "{\"name\": \"ci two\"}").andReturnJson();
        long userId = jdbc.queryForObject("select id from users where login = ?", Long.class, developerLogin);

        userService.changeRole(userId, Role.VIEWER);

        for (JsonNode created : List.of(first, second)) {
            mvc.perform(get("/api/v1/scenarios").with(bearer(created.path("value").asString())))
                    .andExpect(status().isUnauthorized())
                    .andExpect(jsonPath("$.detail").value(TokenService.Refusal.REVOKED.detail()));
            assertThat(audit("token.revoked", created.path("token").path("id").asLong())).contains("\"reason\":\"role changed to VIEWER\"");
        }
    }

    @Test
    void aTokenOfADeletedUserIsUnknown() throws Exception {
        String token = newToken(developer);
        jdbc.update("update users set deleted_at = now() where login = ?", developerLogin);
        endOfRequest();

        mvc.perform(get("/api/v1/scenarios").with(bearer(token)))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.detail").value(TokenService.Refusal.UNKNOWN.detail()));
    }

    // --- Validation (BVA on the name) -----------------------------------------------------------------

    @Test
    void theNameIs1To100CharactersAndTheExpiryOneOfTheListedValues() throws Exception {
        create(developer, "{\"name\": \"" + "n".repeat(100) + "\"}").andExpect(status().isCreated());
        create(developer, "{\"name\": \"a\"}").andExpect(status().isCreated());

        create(developer, "{\"name\": \"" + "n".repeat(101) + "\"}")
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errors[0].field").value("name"));
        create(developer, "{\"name\": \"   \"}")
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errors[0].field").value("name"));
        create(developer, "{}").andExpect(status().isBadRequest()).andExpect(jsonPath("$.errors[0].field").value("name"));
        create(developer, "{\"name\": \"x\", \"expiry\": \"DAYS_7\"}").andExpect(status().isBadRequest());
    }

    @Test
    void theNameIsStoredTrimmedAndCreationIsAuditedWithoutTheToken() throws Exception {
        JsonNode created = create(developer, "{\"name\": \"  nightly smoke  \", \"expiry\": \"NEVER\"}").andReturnJson();
        long id = created.path("token").path("id").asLong();

        assertThat(created.path("token").path("name").asString()).isEqualTo("nightly smoke");
        assertThat(audit("token.created", id))
                .isEqualTo("{\"tokenId\":" + id + ",\"prefix\":\"" + created.path("token").path("prefix").asString()
                        + "\",\"name\":\"nightly smoke\",\"expiresAt\":\"never\"}");
    }

    // --- BE-4 ------------------------------------------------------------------------------------------

    @Test
    void theTokenNeverAppearsInTheLogs(CapturedOutput output) throws Exception {
        JsonNode created = create(developer, "{\"name\": \"logged?\"}").andReturnJson();
        String token = created.path("value").asString();
        mvc.perform(post("/api/v1/targets")
                        .with(bearer(token))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"host\": \"log-" + System.nanoTime() + ".us24.test\"}"))
                .andExpect(status().isCreated());
        mvc.perform(delete("/api/v1/tokens/" + created.path("token").path("id").asLong()).session(developer).with(browserCsrf()));
        mvc.perform(get("/api/v1/scenarios").with(bearer(token))).andExpect(status().isUnauthorized());

        assertThat(output.getAll()).contains("action=token.created", token.substring(0, 12)).doesNotContain(token);
    }

    // --- Helpers ---------------------------------------------------------------------------------------

    /**
     * The test runs in one transaction, so JPA would keep serving the entities it already loaded. In production
     * each request has its own: write what is pending and forget the rest, as the end of a request would.
     */
    void endOfRequest() {
        entityManager.flush();
        entityManager.clear();
    }

    static org.springframework.test.web.servlet.request.RequestPostProcessor bearer(String token) {
        return request -> {
            request.addHeader(HttpHeaders.AUTHORIZATION, "Bearer " + token);
            return request;
        };
    }

    Json create(MockHttpSession session, String body) throws Exception {
        return new Json(mvc.perform(post("/api/v1/tokens")
                .session(session)
                .with(browserCsrf())
                .contentType(MediaType.APPLICATION_JSON)
                .content(body)));
    }

    ResultActions list(MockHttpSession session) throws Exception {
        MockHttpServletRequestBuilder request = get("/api/v1/tokens").session(session);
        return mvc.perform(request);
    }

    String newToken(MockHttpSession session) throws Exception {
        return create(session, "{\"name\": \"test\"}").andExpect(status().isCreated()).andReturnJson().path("value").asString();
    }

    Instant lastUsed(long id) {
        OffsetDateTime at = jdbc.queryForObject("select last_used_at from api_tokens where id = ?", OffsetDateTime.class, id);
        return at == null ? null : at.toInstant();
    }

    static Duration lifetime(JsonNode token) {
        return Duration.between(Instant.parse(token.path("createdAt").asString()), Instant.parse(token.path("expiresAt").asString()));
    }

    String audit(String action, long tokenId) {
        return jdbc.queryForObject(
                "select details::text from audit_log where action = ? and (details->>'tokenId')::bigint = ? order by id desc limit 1",
                String.class, action, tokenId);
    }

    /** {@link ResultActions} that can also give the answer as JSON. */
    final class Json implements ResultActions {

        private final ResultActions actions;

        Json(ResultActions actions) {
            this.actions = actions;
        }

        @Override
        public Json andExpect(org.springframework.test.web.servlet.ResultMatcher matcher) throws Exception {
            actions.andExpect(matcher);
            return this;
        }

        @Override
        public Json andDo(org.springframework.test.web.servlet.ResultHandler handler) throws Exception {
            actions.andDo(handler);
            return this;
        }

        @Override
        public org.springframework.test.web.servlet.MvcResult andReturn() {
            return actions.andReturn();
        }

        JsonNode andReturnJson() throws Exception {
            return json.readTree(actions.andReturn().getResponse().getContentAsString());
        }
    }
}
