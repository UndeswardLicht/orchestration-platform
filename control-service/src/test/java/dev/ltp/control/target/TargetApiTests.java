package dev.ltp.control.target;

import static dev.ltp.control.BrowserCsrf.browserCsrf;
import static dev.ltp.control.auth.AuthTestSupport.PASSWORD;
import static dev.ltp.control.auth.AuthTestSupport.TEST_LOGIN_PREFIX;
import static dev.ltp.control.auth.AuthTestSupport.login;
import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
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
import dev.ltp.control.worker.WorkerProperties;
import java.net.URI;
import java.net.http.HttpTimeoutException;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import javax.net.ssl.SSLHandshakeException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * US-21: a run may load a host only after its owner proved control of it, by publishing the issued token as a
 * file (HTTPS on 443, then HTTP on 80) or as a DNS TXT record. KPI-6: a never-verified host, a wrong token and
 * another sub-domain of a verified host are all refused. The network is {@link FakeTargetNetwork}: each test
 * uses host names of its own ({@code *.us21.test}), so the tests do not see each other's targets.
 *
 * <p>Transactional: every test is rolled back. Refused run starts are audited in their own transaction and
 * stay (as in production).
 */
@IntegrationTest
@Transactional
class TargetApiTests {

    static final String SCRIPT = "import http from 'k6/http';\nexport default function () { http.get(__ENV.BASE_URL); }\n";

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

    @Autowired
    FakeTargetNetwork network;

    MockHttpSession developer;
    String host;

    @BeforeEach
    void aDeveloperAndAHostOfThisTest() throws Exception {
        jdbc.update("update workers set status = 'OFFLINE'");
        developer = signInAs(Role.DEVELOPER);
        host = "api-" + System.nanoTime() + ".us21.test";
    }

    // --- Acceptance criterion ------------------------------------------------------------------------

    @Test
    void anUnverifiedHostIsRejectedAndAfterTheTokenIsPublishedItIsVerifiedAndRunsAreAllowed() throws Exception {
        long scenarioId = scenario();
        worker();
        JsonNode target = create(developer, host).andExpect(status().isCreated()).andReturnJson();
        long id = target.path("id").asLong();
        String token = target.path("proof").path("token").asString();
        assertThat(target.path("status").asString()).isEqualTo("PENDING");

        startRun(developer, scenarioId, "https://" + host + "/shop")
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errors[0].field").value("targetUrl"))
                .andExpect(jsonPath("$.errors[0].message").value(containsString(
                        "host '" + host + "' is added (target " + id + ") but not verified yet")));
        assertThat(refusal(host)).isEqualTo("{\"reason\":\"host_not_verified\",\"host\":\"" + host + "\",\"target\":" + id + "}");

        network.serveToken(host, token);
        verify(developer, id, null)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("VERIFIED"))
                .andExpect(jsonPath("$.verifiedBy").value("HTTP"))
                .andExpect(jsonPath("$.lastError").isEmpty());

        // The port is not part of ownership
        long runId = runIdOf(startRun(developer, scenarioId, "http://" + host + ":8443/shop").andExpect(status().isAccepted()));
        assertThat(jdbc.queryForObject("select target_id from runs where id = ?", Long.class, runId)).isEqualTo(id);
        assertThat(jdbc.queryForObject(
                        "select details->>'target' from audit_log where action = 'run.started' and (details->>'run')::bigint = ?",
                        String.class, runId))
                .isEqualTo(Long.toString(id));
    }

    @Test
    void theFileIsTriedOverHttpsFirstThenHttpAtTheWellKnownPath() throws Exception {
        JsonNode target = create(developer, host).andReturnJson();
        String token = target.path("proof").path("token").asString();
        network.serveFile("https", host, token, 200, token);

        verify(developer, target.path("id").asLong(), null).andExpect(jsonPath("$.status").value("VERIFIED"));

        assertThat(network.askedFor(host))
                .containsExactly(URI.create("https://" + host + "/.well-known/ltp-verification/" + token));
    }

    @Test
    void aHostIsVerifiedByItsDnsTxtRecord() throws Exception {
        JsonNode target = create(developer, host).andReturnJson();
        String token = target.path("proof").path("token").asString();
        assertThat(target.path("proof").path("dnsName").asString()).isEqualTo("_ltp-challenge." + host);
        assertThat(target.path("proof").path("dnsValue").asString()).isEqualTo("ltp-verify=" + token);
        network.txt("_ltp-challenge." + host, "v=spf1 -all", "ltp-verify=" + token);

        verify(developer, target.path("id").asLong(), "DNS")
                .andExpect(jsonPath("$.status").value("VERIFIED"))
                .andExpect(jsonPath("$.verifiedBy").value("DNS"));
        assertThat(network.askedFor(host)).as("DNS only: no file fetched").isEmpty();
    }

    // --- KPI-6: never verified, wrong token, other sub-domain -------------------------------------------

    @Test
    void aHostThatWasNeverAddedIsRejected() throws Exception {
        startRun(developer, scenario(), "https://" + host + "/")
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errors[0].message").value(containsString("'" + host + "' is not a verified target")));
        assertThat(refusal(host)).isEqualTo("{\"reason\":\"host_unknown\",\"host\":\"" + host + "\"}");
    }

    @Test
    void aWrongTokenLeavesTheHostUnverifiedAndSaysWhatWasFoundButNotTheContent() throws Exception {
        long scenarioId = scenario();
        JsonNode target = create(developer, host).andReturnJson();
        long id = target.path("id").asLong();
        String token = target.path("proof").path("token").asString();
        network.serveFile("http", host, token, 200, "secret page of somebody else");
        network.txt("_ltp-challenge." + host, "ltp-verify=" + "x".repeat(43));

        String error = verify(developer, id, null)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("FAILED"))
                .andExpect(jsonPath("$.verifiedAt").isEmpty())
                .andReturnJson()
                .path("lastError")
                .asString();

        assertThat(error).isEqualTo("HTTPS: connection refused or unreachable; HTTP: the file does not contain this target's "
                + "token; DNS: 1 TXT record at _ltp-challenge." + host + ", none is ltp-verify=<this target's token>");
        assertThat(error).doesNotContain("secret");
        startRun(developer, scenarioId, "http://" + host).andExpect(status().isBadRequest());
        assertThat(audit("target.verification_failed", id)).contains("\"error\":\"HTTPS: connection refused");
    }

    @Test
    void verificationIsPerExactHostSoOtherSubDomainsAndTheParentAreRejected() throws Exception {
        long scenarioId = scenario();
        worker();
        verified(developer, host);

        for (String other : List.of("www." + host, host.substring(host.indexOf('.') + 1), host + ".evil.test")) {
            startRun(developer, scenarioId, "https://" + other + "/")
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.errors[0].message").value(containsString("'" + other + "' is not a verified target")));
        }
        startRun(developer, scenarioId, "https://" + host.toUpperCase() + "/").andExpect(status().isAccepted());
    }

    // --- How the file is checked ------------------------------------------------------------------------

    @Test
    void aRedirectIsNotFollowed() throws Exception {
        JsonNode target = create(developer, host).andReturnJson();
        String token = target.path("proof").path("token").asString();
        network.serveFile("https", host, token, 302, "");
        network.serveFile("http", host, token, 301, "");
        network.serveToken("elsewhere-" + host, token);

        String error = verify(developer, target.path("id").asLong(), "HTTP")
                .andExpect(jsonPath("$.status").value("FAILED"))
                .andReturnJson()
                .path("lastError")
                .asString();

        assertThat(error).isEqualTo("HTTPS: redirect (status 302) not followed; serve the file at this address; "
                + "HTTP: redirect (status 301) not followed; serve the file at this address");
        assertThat(network.askedFor("elsewhere-" + host)).as("the redirect was not followed").isEmpty();
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', textBlock = """
            404 | small | HTTP: status 404
            200 | large | HTTP: the file is longer than 1024 bytes, so it is not the token
            """)
    void aMissingOrOversizedFileIsNotTheToken(int status, String size, String expected) throws Exception {
        JsonNode target = create(developer, host).andReturnJson();
        String token = target.path("proof").path("token").asString();
        network.serveFile("http", host, token, status, size.equals("large") ? token + " ".repeat(2000) : "");

        verify(developer, target.path("id").asLong(), "HTTP")
                .andExpect(jsonPath("$.status").value("FAILED"))
                .andExpect(jsonPath("$.lastError").value(containsString(expected)));
    }

    @Test
    void connectionProblemsAreNamed() throws Exception {
        JsonNode target = create(developer, host).andReturnJson();
        String token = target.path("proof").path("token").asString();
        network.failFile("https", host, token, new SSLHandshakeException("PKIX path building failed"));
        network.failFile("http", host, token, new HttpTimeoutException("request timed out"));
        network.failDns("_ltp-challenge." + host);

        verify(developer, target.path("id").asLong(), null)
                .andExpect(jsonPath("$.lastError").value("HTTPS: TLS failed (certificate not trusted or no HTTPS on port 443); "
                        + "HTTP: no answer within 5 s; DNS: lookup of _ltp-challenge." + host + " failed (no answer from the DNS server)"));
    }

    // --- Verification does not expire (D13); deletion ---------------------------------------------------

    @Test
    void aFailedRecheckKeepsTheTargetVerifiedAndRunsAllowed() throws Exception {
        long scenarioId = scenario();
        worker();
        long id = verified(developer, host);
        network.removeFiles(host);

        verify(developer, id, "HTTP")
                .andExpect(jsonPath("$.status").value("VERIFIED"))
                .andExpect(jsonPath("$.lastError").value(containsString("HTTP: connection refused")));

        startRun(developer, scenarioId, "https://" + host + "/").andExpect(status().isAccepted());
    }

    @Test
    void aDeletedTargetAllowsNoRunsKeepsItsRunsAndTheHostCanBeAddedAgainWithANewToken() throws Exception {
        long scenarioId = scenario();
        worker();
        long id = verified(developer, host);
        String oldToken = jdbc.queryForObject("select token from targets where id = ?", String.class, id);
        long runId = runIdOf(startRun(developer, scenarioId, "https://" + host + "/").andExpect(status().isAccepted()));

        mvc.perform(delete("/api/v1/targets/" + id).session(developer).with(browserCsrf())).andExpect(status().isNoContent());

        mvc.perform(get("/api/v1/targets/" + id).session(developer)).andExpect(status().isNotFound());
        startRun(developer, scenarioId, "https://" + host + "/")
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errors[0].message").value(containsString("is not a verified target")));
        assertThat(jdbc.queryForObject("select target_id from runs where id = ?", Long.class, runId)).isEqualTo(id);
        assertThat(audit("target.deleted", id)).isEqualTo("{\"target\":" + id + ",\"host\":\"" + host + "\"}");

        JsonNode again = create(developer, host).andExpect(status().isCreated()).andReturnJson();
        assertThat(again.path("id").asLong()).isNotEqualTo(id);
        assertThat(again.path("status").asString()).isEqualTo("PENDING");
        assertThat(again.path("proof").path("token").asString()).isNotEqualTo(oldToken);
    }

    // --- Rights (D12) and masking ---------------------------------------------------------------------

    @Test
    void onlyTheCreatorOrAnAdminVerifiesAndDeletesButEveryDeveloperMayRunAgainstAVerifiedHost() throws Exception {
        long scenarioId = scenario();
        worker();
        long id = verified(developer, host);
        MockHttpSession colleague = signInAs(Role.DEVELOPER);

        mvc.perform(get("/api/v1/targets/" + id).session(colleague))
                .andExpect(jsonPath("$.canManage").value(false))
                .andExpect(jsonPath("$.proof").isEmpty())
                .andExpect(jsonPath("$.createdBy").value(containsString(TEST_LOGIN_PREFIX + "developer-")));
        verify(colleague, id, null)
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.detail").value(containsString("Only the user who added host '" + host + "'")));
        mvc.perform(delete("/api/v1/targets/" + id).session(colleague).with(browserCsrf())).andExpect(status().isForbidden());
        startRun(colleague, scenarioId, "https://" + host + "/").andExpect(status().isAccepted());

        MockHttpSession admin = login(mvc, IntegrationTest.ADMIN_LOGIN, IntegrationTest.ADMIN_PASSWORD);
        mvc.perform(get("/api/v1/targets/" + id).session(admin))
                .andExpect(jsonPath("$.canManage").value(true))
                .andExpect(jsonPath("$.proof.token").isNotEmpty());
        verify(admin, id, "HTTP").andExpect(status().isOk());
        mvc.perform(delete("/api/v1/targets/" + id).session(admin).with(browserCsrf())).andExpect(status().isNoContent());
    }

    @Test
    void aViewerReadsTargetsWithTheCreatorMaskedButCannotAddVerifyOrDelete() throws Exception {
        long id = create(developer, host).andReturnJson().path("id").asLong();
        MockHttpSession viewer = signInAs(Role.VIEWER);

        JsonNode listed = json.readTree(mvc.perform(get("/api/v1/targets").session(viewer))
                        .andExpect(status().isOk())
                        .andReturn()
                        .getResponse()
                        .getContentAsString())
                .valueStream()
                .filter(t -> t.path("id").asLong() == id)
                .findFirst()
                .orElseThrow();
        assertThat(listed.path("createdBy").asString()).isEqualTo("i***");
        assertThat(listed.path("proof").isNull()).isTrue();
        assertThat(listed.path("canManage").asBoolean()).isFalse();

        create(viewer, "viewer-" + host).andExpect(status().isForbidden());
        verify(viewer, id, null).andExpect(status().isForbidden());
        mvc.perform(delete("/api/v1/targets/" + id).session(viewer).with(browserCsrf())).andExpect(status().isForbidden());
    }

    // --- Input ----------------------------------------------------------------------------------------

    @Test
    void aUrlIsAcceptedAndOnlyItsLowerCaseHostKept() throws Exception {
        create(developer, "HTTPS://" + host.toUpperCase() + ":8443/path?q=1")
                .andExpect(status().isCreated())
                .andExpect(header().string("Location", containsString("/api/v1/targets/")))
                .andExpect(jsonPath("$.host").value(host));
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "x.us21.test:8090", "[::1]", "a_b.us21.test", "-x.us21.test", "x..us21.test", "http://u:p@x.us21.test/"})
    void somethingThatIsNotAHostIsRejected(String bad) throws Exception {
        create(developer, bad).andExpect(status().isBadRequest()).andExpect(jsonPath("$.errors[0].field").value("host"));
    }

    @Test
    void aHostCanBeAddedOnlyOnceWhileItIsLive() throws Exception {
        long id = create(developer, host).andReturnJson().path("id").asLong();

        create(signInAs(Role.DEVELOPER), host)
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.detail").value(containsString("already added (target " + id + ")")));
    }

    @Test
    void addingAndVerifyingAreAudited() throws Exception {
        long id = verified(developer, host);

        assertThat(audit("target.created", id)).isEqualTo("{\"target\":" + id + ",\"host\":\"" + host + "\"}");
        assertThat(audit("target.verified", id)).isEqualTo("{\"target\":" + id + ",\"host\":\"" + host + "\",\"method\":\"HTTP\"}");
    }

    @Test
    void anUnknownTargetIs404() throws Exception {
        verify(developer, Long.MAX_VALUE, null).andExpect(status().isNotFound());
        mvc.perform(get("/api/v1/targets/" + Long.MAX_VALUE).session(developer)).andExpect(status().isNotFound());
    }

    // --- Helpers --------------------------------------------------------------------------------------

    /** Adds {@code host}, publishes its token over HTTP and verifies it; returns the target id. */
    long verified(MockHttpSession session, String host) throws Exception {
        JsonNode target = create(session, host).andExpect(status().isCreated()).andReturnJson();
        network.serveToken(host, target.path("proof").path("token").asString());
        verify(session, target.path("id").asLong(), null).andExpect(jsonPath("$.status").value("VERIFIED"));
        return target.path("id").asLong();
    }

    Json create(MockHttpSession session, String host) throws Exception {
        return new Json(mvc.perform(post("/api/v1/targets")
                .session(session)
                .with(browserCsrf())
                .contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsString(Map.of("host", host)))));
    }

    Json verify(MockHttpSession session, long id, String method) throws Exception {
        var request = post("/api/v1/targets/" + id + "/verify").session(session).with(browserCsrf());
        if (method != null) {
            request.param("method", method);
        }
        return new Json(mvc.perform(request));
    }

    ResultActions startRun(MockHttpSession session, long scenarioId, String url) throws Exception {
        Map<String, Object> body = new HashMap<>();
        body.put("scenarioId", scenarioId);
        body.put("targetUrl", url);
        body.put("profile", Map.of("type", "constant-vus", "vus", 1));
        body.put("durationSec", 10);
        body.put("workers", 1);
        return mvc.perform(post("/api/v1/runs")
                .session(session)
                .with(browserCsrf())
                .contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsString(body)));
    }

    long runIdOf(ResultActions result) throws Exception {
        return json.readTree(result.andReturn().getResponse().getContentAsString()).path("runId").asLong();
    }

    /** The details of the refused run start for {@code host} (committed in its own transaction). */
    String refusal(String host) {
        return jdbc.queryForObject(
                "select details::text from audit_log where action = 'run.refused' and details->>'host' = ? order by id desc limit 1",
                String.class, host);
    }

    String audit(String action, long target) {
        return jdbc.queryForObject(
                "select details::text from audit_log where action = ? and (details->>'target')::bigint = ? order by id desc limit 1",
                String.class, action, target);
    }

    MockHttpSession signInAs(Role role) throws Exception {
        String login = TEST_LOGIN_PREFIX + role.name().toLowerCase() + "-" + System.nanoTime();
        userService.create(login, null, PASSWORD, role);
        return login(mvc, login, PASSWORD);
    }

    long scenario() {
        long adminId = users.findActiveByLogin(IntegrationTest.ADMIN_LOGIN).orElseThrow().getId();
        return scenarioService.create("it-target-scenario-" + System.nanoTime(), null, SCRIPT, adminId).id();
    }

    void worker() throws Exception {
        dev.ltp.control.run.FakeWorker.register(mvc, json, workerProperties.registrationToken(), "it-target-worker-" + System.nanoTime());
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
