package dev.ltp.control.regression;

import static dev.ltp.control.BrowserCsrf.browserCsrf;
import static dev.ltp.control.auth.AuthTestSupport.PASSWORD;
import static dev.ltp.control.auth.AuthTestSupport.TEST_LOGIN_PREFIX;
import static dev.ltp.control.auth.AuthTestSupport.login;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import dev.ltp.control.IntegrationTest;
import dev.ltp.control.auth.Role;
import dev.ltp.control.auth.UserService;
import dev.ltp.control.baseline.BaselineFixture;
import dev.ltp.control.baseline.BaselineFixture.Results;
import java.time.Instant;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.RequestPostProcessor;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * US-16: the quality gate for a pipeline. The acceptance criterion (with an API token: PENDING while the run is
 * active, then the verdict and the violated rules), the states of the gate (PENDING → PASS | FAIL | NO_BASELINE |
 * ERROR, TS-6, including a run from before verdicts), "never changes" (D-2), 404, and viewers (RT-2). WARN is not
 * produced before US-14. The run URL behind Caddy (X-Forwarded-*) is checked on the real stack by Newman.
 *
 * <p>Runs and summaries are written with plain SQL ({@link BaselineFixture}); the verdict is computed by calling
 * the pass with a chosen time, as in {@link VerdictApiTests}. Transactional: every test is rolled back.
 */
@IntegrationTest
@Transactional
class GateApiTests {

    @Autowired
    MockMvc mvc;

    @Autowired
    JsonMapper json;

    @Autowired
    JdbcTemplate jdbc;

    @Autowired
    UserService userService;

    @Autowired
    VerdictService verdicts;

    BaselineFixture fixture;
    MockHttpSession developer;
    long developerId;
    long scenarioId;
    long baselineRun;

    @BeforeEach
    void aScenarioWithABaselineAndThreeRules() throws Exception {
        fixture = new BaselineFixture(jdbc);
        String login = TEST_LOGIN_PREFIX + "gate-" + System.nanoTime();
        userService.create(login, null, PASSWORD, Role.DEVELOPER);
        developerId = jdbc.queryForObject("select id from users where login = ?", Long.class, login);
        developer = login(mvc, login, PASSWORD);
        scenarioId = fixture.scenario(developerId);
        baselineRun = fixture.run(scenarioId, developerId, "COMPLETED", 100.0, 300.0, 40.0, 50, 0.004, 1250);
        fixture.baseline(scenarioId, baselineRun, developerId);
        fixture.rule(scenarioId, "P95", "LTE", "PERCENT", 10, developerId);
        fixture.rule(scenarioId, "ERROR_RATE", "LTE", "ABSOLUTE", 1, developerId);
        fixture.rule(scenarioId, "RPS", "GTE", "PERCENT", 5, developerId);
    }

    // --- Acceptance criterion ------------------------------------------------------------------------

    @Test
    void givenARunOfThePipelineWhenItAsksForTheGateThenItGetsPendingWhileActiveThenTheVerdictAndTheViolatedRules()
            throws Exception {
        String token = newToken();
        long runId = fixture.run(scenarioId, 1, developerId, "RUNNING", Results.NONE, 0);
        jdbc.update("update runs set source = 'API' where id = ?", runId);

        JsonNode pending = gate(runId, bearer(token));
        assertThat(pending.path("runId").asLong()).isEqualTo(runId);
        assertThat(pending.path("gate").asString()).isEqualTo("PENDING");
        assertThat(pending.path("runStatus").asString()).isEqualTo("RUNNING");
        assertThat(pending.path("reason").asString()).isEqualTo("The run is RUNNING. Ask again in a few seconds.");
        assertThat(pending.path("violatedRules").isEmpty()).isTrue();
        assertThat(pending.path("decidedAt").isNull()).isTrue();
        assertThat(pending.path("runUrl").asString()).isEqualTo("http://localhost/runs/" + runId);

        // The run ends with p95 +30 % (as the Demo Target's factor 1.3 gives it) and its verdict is stored
        jdbc.update("update runs set status = 'COMPLETED', finished_at = now() - interval '2 seconds' where id = ?", runId);
        fixture.summary(runId, 130.0, 300.0, 40.0, 49, 0.008, 1225);
        assertThat(verdicts.decide(runId, Instant.now())).contains(Verdict.FAIL);

        JsonNode failed = gate(runId, bearer(token));
        assertThat(failed.path("gate").asString()).isEqualTo("FAIL");
        assertThat(failed.path("runStatus").asString()).isEqualTo("COMPLETED");
        assertThat(failed.path("reason").asString()).isEqualTo("1 of 3 rules broken: p95 <= baseline + 10 %");
        assertThat(failed.path("baselineRunId").asLong()).isEqualTo(baselineRun);
        assertThat(failed.path("rulesChecked").asInt()).isEqualTo(3);
        assertThat(Instant.parse(failed.path("decidedAt").asString())).isBeforeOrEqualTo(Instant.now());

        JsonNode violated = failed.path("violatedRules");
        assertThat(violated.size()).as("only the broken rule").isEqualTo(1);
        JsonNode p95 = violated.get(0);
        assertThat(p95.path("metric").asString()).isEqualTo("P95");
        assertThat(p95.path("condition").asString()).isEqualTo("p95 <= baseline + 10 %");
        assertThat(p95.path("baseline").asDouble()).isEqualTo(100);
        assertThat(p95.path("actual").asDouble()).isEqualTo(130);
        assertThat(p95.path("limit").asDouble()).isEqualTo(110);
        assertThat(p95.path("diffPct").asDouble()).isCloseTo(30, within(1e-9));
        assertThat(p95.path("status").asString()).isEqualTo("FAIL");
        assertThat(p95.path("ruleId").asLong()).isPositive();
    }

    @Test
    void aRunThatKeepsEveryRulePassesWithNoViolatedRules() throws Exception {
        long runId = fixture.run(scenarioId, developerId, "COMPLETED", 110.0, 300.0, 40.0, 47.5, 0.014, 1188);
        assertThat(verdicts.decide(runId, Instant.now())).as("every value exactly at its limit").contains(Verdict.PASS);

        JsonNode gate = gate(runId, session(developer));
        assertThat(gate.path("gate").asString()).isEqualTo("PASS");
        assertThat(gate.path("reason").asString()).isEqualTo("All 3 rules kept");
        assertThat(gate.path("rulesChecked").asInt()).isEqualTo(3);
        assertThat(gate.path("violatedRules").isEmpty()).isTrue();
        assertThat(gate.path("baselineRunId").asLong()).isEqualTo(baselineRun);
    }

    // --- The states of the gate (TS-6) ---------------------------------------------------------------

    @Test
    void aQueuedRunAndAnEndedRunWithoutItsVerdictYetArePending() throws Exception {
        long queued = fixture.run(scenarioId, 1, developerId, "QUEUED", Results.NONE, 0);
        long waiting = fixture.run(scenarioId, 1, developerId, "COMPLETED", Results.NONE, 0);
        assertThat(verdicts.decide(waiting, Instant.now())).as("waits for its summary").isEmpty();

        assertThat(gate(queued, session(developer)).path("gate").asString()).isEqualTo("PENDING");
        JsonNode ended = gate(waiting, session(developer));
        assertThat(ended.path("gate").asString()).isEqualTo("PENDING");
        assertThat(ended.path("runStatus").asString()).isEqualTo("COMPLETED");
        assertThat(ended.path("reason").asString()).contains("its verdict is being computed");
    }

    @Test
    void aScenarioWithoutBaselineGivesNoBaselineWithTheReason() throws Exception {
        long other = fixture.scenario(developerId);
        long runId = fixture.run(other, developerId, "COMPLETED", 130.0, 300.0, 40.0, 50, 0, 1250);
        assertThat(verdicts.decide(runId, Instant.now())).contains(Verdict.NO_BASELINE);

        JsonNode gate = gate(runId, session(developer));
        assertThat(gate.path("gate").asString()).isEqualTo("NO_BASELINE");
        assertThat(gate.path("reason").asString()).contains("no baseline yet");
        assertThat(gate.path("baselineRunId").isNull()).isTrue();
        assertThat(gate.path("rulesChecked").asInt()).isZero();
        assertThat(gate.path("violatedRules").isEmpty()).isTrue();
    }

    @Test
    void aCancelledRunAndARunThatMeasuredNothingAreErrors() throws Exception {
        long cancelled = fixture.run(scenarioId, 1, developerId, "CANCELLED", Results.NONE, 0);
        long empty = fixture.run(scenarioId, 1, developerId, "COMPLETED", Results.NONE, 0);
        verdicts.decide(cancelled, Instant.now());
        verdicts.decide(empty, Instant.now().plus(VerdictService.SUMMARY_WAIT));

        JsonNode cancelledGate = gate(cancelled, session(developer));
        assertThat(cancelledGate.path("gate").asString()).isEqualTo("ERROR");
        assertThat(cancelledGate.path("runStatus").asString()).isEqualTo("CANCELLED");
        assertThat(cancelledGate.path("reason").asString()).startsWith("The run was CANCELLED");

        JsonNode emptyGate = gate(empty, session(developer));
        assertThat(emptyGate.path("gate").asString()).isEqualTo("ERROR");
        assertThat(emptyGate.path("reason").asString()).contains("measured no requests");
        assertThat(emptyGate.path("baselineRunId").isNull()).as("not compared").isTrue();
    }

    @Test
    void aRunFromBeforeVerdictsIsAnErrorNotAPass() throws Exception {
        long copied = fixture.run(scenarioId, developerId, "COMPLETED", 90.0, 300.0, 40.0, 50, 0, 1250);
        // As V15 left the runs that had ended before it: verdict NULL
        long runId = jdbc.queryForObject("""
                        insert into runs (scenario_version_id, target_url, target_host, profile_type, vus, duration_sec, worker_count,
                                          status, started_by, source, started_at, finished_at, verdict)
                        select scenario_version_id, target_url, target_host, profile_type, vus, duration_sec, worker_count, status,
                               started_by, source, started_at, finished_at, null
                        from runs where id = ? returning id""",
                Long.class, copied);

        JsonNode gate = gate(runId, session(developer));
        assertThat(gate.path("gate").asString()).isEqualTo("ERROR");
        assertThat(gate.path("reason").asString()).isEqualTo(GateService.BEFORE_VERDICTS);
        assertThat(gate.path("decidedAt").isNull()).isTrue();
    }

    // --- Decision D-2, 404 and viewers ---------------------------------------------------------------

    @Test
    void theGateNeverChangesOnceItLeftPending() throws Exception {
        long runId = fixture.run(scenarioId, developerId, "COMPLETED", 115.0, 300.0, 40.0, 50, 0.004, 1250);
        verdicts.decide(runId, Instant.now());
        JsonNode before = gate(runId, session(developer));
        assertThat(before.path("gate").asString()).isEqualTo("FAIL");

        // Afterwards: the p95 rule is widened and the summary recomputed
        jdbc.update("update rules set tolerance = 20, updated_by = ?, updated_at = now() where scenario_id = ? and metric = 'P95'",
                developerId, scenarioId);
        jdbc.update("update run_summary set p95 = 100 where run_id = ?", runId);

        assertThat(gate(runId, session(developer))).isEqualTo(before);
    }

    @Test
    void anUnknownRunIs404() throws Exception {
        mvc.perform(get("/api/v1/runs/{id}/gate", Long.MAX_VALUE).session(developer))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.detail").value("No run with id " + Long.MAX_VALUE));
    }

    @Test
    void aViewerGetsTheSameGateWhichHoldsNoLoginOrTarget() throws Exception {
        long runId = fixture.run(scenarioId, developerId, "COMPLETED", 130.0, 300.0, 40.0, 50, 0, 1250);
        verdicts.decide(runId, Instant.now());
        String viewerLogin = TEST_LOGIN_PREFIX + "gate-viewer-" + System.nanoTime();
        userService.create(viewerLogin, null, PASSWORD, Role.VIEWER);
        MockHttpSession viewer = login(mvc, viewerLogin, PASSWORD);

        JsonNode asViewer = gate(runId, session(viewer));
        assertThat(asViewer).isEqualTo(gate(runId, session(developer)));
        assertThat(asViewer.path("gate").asString()).isEqualTo("FAIL");
        assertThat(asViewer.toString()).doesNotContain(TEST_LOGIN_PREFIX).doesNotContain("demo-target");
    }

    // --- Helpers -------------------------------------------------------------------------------------

    JsonNode gate(long runId, RequestPostProcessor signIn) throws Exception {
        return json.readTree(mvc.perform(get("/api/v1/runs/{id}/gate", runId).with(signIn))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString());
    }

    static RequestPostProcessor session(MockHttpSession session) {
        return request -> {
            request.setSession(session);
            return request;
        };
    }

    static RequestPostProcessor bearer(String token) {
        return request -> {
            request.addHeader(HttpHeaders.AUTHORIZATION, "Bearer " + token);
            return request;
        };
    }

    String newToken() throws Exception {
        return json.readTree(mvc.perform(post("/api/v1/tokens")
                                .session(developer)
                                .with(browserCsrf())
                                .contentType(MediaType.APPLICATION_JSON)
                                .content("{\"name\": \"GitHub Actions\"}"))
                        .andExpect(status().isCreated())
                        .andReturn().getResponse().getContentAsString())
                .path("value").asString();
    }
}
