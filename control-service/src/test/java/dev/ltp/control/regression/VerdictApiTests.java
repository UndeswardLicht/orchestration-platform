package dev.ltp.control.regression;

import static dev.ltp.control.auth.AuthTestSupport.PASSWORD;
import static dev.ltp.control.auth.AuthTestSupport.TEST_LOGIN_PREFIX;
import static dev.ltp.control.auth.AuthTestSupport.login;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import dev.ltp.control.IntegrationTest;
import dev.ltp.control.auth.Role;
import dev.ltp.control.auth.UserService;
import dev.ltp.control.baseline.BaselineFixture;
import dev.ltp.control.baseline.BaselineFixture.Results;
import java.time.Instant;
import java.util.Optional;
import java.util.stream.StreamSupport;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * US-13: the automatic verdict. The acceptance criterion (a verdict is stored once the run has ended, and each
 * rule shows baseline value, actual value and status) through the run API, and around it: the states of the
 * verdict (PENDING → PASS | FAIL | NO_BASELINE | ERROR, TS-6), the wait for the summary, "computed once" (D-2),
 * the rule copy, the run list (RT-1), masking for viewers (RT-2) and runs from before verdicts. The timing
 * (within 5 s of the last worker report) is measured end to end in {@code VerdictTimingTests}; the decision
 * table is in {@link RegressionDetectorTest}, the database rules in {@code SchemaV15Tests}.
 *
 * <p>The runs and their summaries are written with plain SQL ({@link BaselineFixture}); the verdict is computed
 * by calling the pass with a chosen time, as the aggregator tests do. Transactional: every test is rolled back.
 */
@IntegrationTest
@Transactional
class VerdictApiTests {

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

    @Autowired
    VerdictWatch watch;

    BaselineFixture fixture;
    MockHttpSession developer;
    long developerId;
    long scenarioId;
    long baselineRun;

    @BeforeEach
    void aScenarioWithABaselineAndThreeRules() throws Exception {
        fixture = new BaselineFixture(jdbc);
        String login = TEST_LOGIN_PREFIX + "verdict-" + System.nanoTime();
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
    void givenRulesWhenARunCompletesThenItsVerdictIsStoredAndEachRuleShowsBaselineActualAndStatus() throws Exception {
        // +30 % p95, as the Demo Target's factor 1.3 gives it
        long runId = fixture.run(scenarioId, developerId, "COMPLETED", 130.0, 320.0, 50.0, 49, 0.008, 1225);
        assertThat(verdictOf(runId)).as("before the pass").isEqualTo("PENDING");

        assertThat(verdicts.decide(runId, Instant.now())).contains(Verdict.FAIL);

        JsonNode details = run(runId, developer);
        assertThat(details.path("run").path("verdict").asString()).isEqualTo("FAIL");
        JsonNode verdict = details.path("verdict");
        assertThat(verdict.path("verdict").asString()).isEqualTo("FAIL");
        assertThat(verdict.path("reason").isNull()).isTrue();
        assertThat(verdict.path("baselineRunId").asLong()).isEqualTo(baselineRun);
        assertThat(verdict.path("baselineId").asLong()).isEqualTo(details.path("baseline").path("id").asLong());
        assertThat(Instant.parse(verdict.path("computedAt").asString())).isBeforeOrEqualTo(Instant.now());

        JsonNode rules = verdict.path("rules");
        assertThat(rules.size()).isEqualTo(3);
        JsonNode p95 = rules.get(0);
        assertThat(p95.path("condition").asString()).isEqualTo("p95 <= baseline + 10 %");
        assertThat(p95.path("baseline").asDouble()).isEqualTo(100);
        assertThat(p95.path("actual").asDouble()).isEqualTo(130);
        assertThat(p95.path("limit").asDouble()).isEqualTo(110);
        assertThat(p95.path("diff").asDouble()).isEqualTo(30);
        assertThat(p95.path("diffPct").asDouble()).isCloseTo(30, within(1e-9));
        assertThat(p95.path("status").asString()).isEqualTo("FAIL");

        JsonNode errorRate = rules.get(1);
        assertThat(errorRate.path("condition").asString()).isEqualTo("error rate <= baseline + 1 pp");
        assertThat(errorRate.path("baseline").asDouble()).isEqualTo(0.004);
        assertThat(errorRate.path("actual").asDouble()).isEqualTo(0.008);
        assertThat(errorRate.path("limit").asDouble()).isEqualTo(0.014);
        assertThat(errorRate.path("status").asString()).isEqualTo("PASS");

        JsonNode rps = rules.get(2);
        assertThat(rps.path("condition").asString()).isEqualTo("rps >= baseline - 5 %");
        assertThat(rps.path("limit").asDouble()).isEqualTo(47.5);
        assertThat(rps.path("diff").asDouble()).isEqualTo(-1);
        assertThat(rps.path("status").asString()).isEqualTo("PASS");
    }

    @Test
    void aRunThatKeepsEveryRulePassesAndTheRunListShowsIt() throws Exception {
        long runId = fixture.run(scenarioId, developerId, "COMPLETED", 110.0, 300.0, 40.0, 47.5, 0.014, 1188);

        assertThat(verdicts.decide(runId, Instant.now())).as("every value exactly at its limit").contains(Verdict.PASS);

        JsonNode rules = run(runId, developer).path("verdict").path("rules");
        assertThat(StreamSupport.stream(rules.spliterator(), false).map(rule -> rule.path("status").asString()))
                .containsExactly("PASS", "PASS", "PASS");
        assertThat(listed(runId, developer).path("verdict").asString()).isEqualTo("PASS");
    }

    // --- The states of a verdict (TS-6) --------------------------------------------------------------

    @Test
    void aRunThatIsGoingIsPendingAndHasNoVerdictYet() throws Exception {
        long runId = fixture.run(scenarioId, 1, developerId, "RUNNING", Results.NONE, 0);

        assertThat(verdicts.decide(runId, Instant.now())).isEmpty();
        assertThat(verdicts.pending()).doesNotContain(runId);
        JsonNode details = run(runId, developer);
        assertThat(details.path("run").path("verdict").asString()).isEqualTo("PENDING");
        assertThat(details.path("verdict").isNull()).isTrue();
        assertThat(listed(runId, developer).path("verdict").asString()).isEqualTo("PENDING");
    }

    @Test
    void aCompletedRunWaitsForItsSummary() throws Exception {
        long runId = fixture.run(scenarioId, 1, developerId, "COMPLETED", Results.NONE, 0);
        assertThat(verdicts.pending()).contains(runId);

        assertThat(verdicts.decide(runId, Instant.now())).as("ended 5 s ago, no summary yet").isEmpty();
        assertThat(run(runId, developer).path("run").path("verdict").asString()).isEqualTo("PENDING");

        jdbc.update("""
                        insert into run_summary (run_id, window_from, window_to, seconds, warmup_left_out, reqs, failed, rps,
                                                 error_rate, p50, p95, p99, mean, max, digest, partial, points, computed_at)
                        select ?, window_from, window_to, seconds, warmup_left_out, reqs, failed, rps, error_rate, p50, p95, p99,
                               mean, max, digest, false, points, now()
                        from run_summary where run_id = ?""",
                runId, baselineRun);
        assertThat(verdicts.decide(runId, Instant.now())).as("the summary is there: same values as the baseline")
                .contains(Verdict.PASS);
    }

    @Test
    void aCompletedRunWithoutAnySummaryAfterTheWaitMeasuredNothing() throws Exception {
        long runId = fixture.run(scenarioId, 1, developerId, "COMPLETED", Results.NONE, 0);

        // Ended 5 s ago (fixture); 10 s after the end
        assertThat(verdicts.decide(runId, Instant.now().plus(VerdictService.SUMMARY_WAIT).minusSeconds(4))).contains(Verdict.ERROR);

        JsonNode verdict = run(runId, developer).path("verdict");
        assertThat(verdict.path("reason").asString()).contains("measured no requests");
        assertThat(verdict.path("baselineRunId").asLong()).as("it was meant to be compared").isEqualTo(baselineRun);
        assertThat(verdict.path("rules").isEmpty()).isTrue();
    }

    @Test
    void aRunThatFailedOrWasCancelledIsAnErrorAtOnce() throws Exception {
        long failed = fixture.run(scenarioId, developerId, "FAILED", 90.0, 300.0, 40.0, 50, 0, 600);
        long cancelled = fixture.run(scenarioId, 1, developerId, "CANCELLED", Results.NONE, 0);

        assertThat(verdicts.decide(failed, Instant.now())).contains(Verdict.ERROR);
        assertThat(verdicts.decide(cancelled, Instant.now())).as("no summary needed").contains(Verdict.ERROR);

        JsonNode failedVerdict = run(failed, developer).path("verdict");
        assertThat(failedVerdict.path("reason").asString()).startsWith("The run FAILED");
        assertThat(failedVerdict.path("baselineId").isNull()).isTrue();
        assertThat(run(cancelled, developer).path("verdict").path("reason").asString()).startsWith("The run was CANCELLED");
    }

    @Test
    void aScenarioWithoutBaselineGetsNoBaselineWhateverRulesItHas() throws Exception {
        long other = fixture.scenario(developerId);
        fixture.rule(other, "P95", "LTE", "PERCENT", 10, developerId);
        long runId = fixture.run(other, developerId, "COMPLETED", 130.0, 300.0, 40.0, 50, 0, 1250);

        assertThat(verdicts.decide(runId, Instant.now())).contains(Verdict.NO_BASELINE);

        JsonNode details = run(runId, developer);
        assertThat(details.path("run").path("verdict").asString()).isEqualTo("NO_BASELINE");
        assertThat(details.path("verdict").path("reason").asString()).contains("no baseline yet");
        assertThat(details.path("verdict").path("baselineId").isNull()).isTrue();
        assertThat(details.path("verdict").path("rules").isEmpty()).isTrue();
    }

    // --- Decision D-2: computed once, never changed --------------------------------------------------

    @Test
    void theVerdictIsComputedOnceAndKeepsTheRulesAsTheyWere() throws Exception {
        long runId = fixture.run(scenarioId, developerId, "COMPLETED", 115.0, 300.0, 40.0, 50, 0.004, 1250);
        assertThat(verdicts.decide(runId, Instant.now())).contains(Verdict.FAIL);
        JsonNode before = run(runId, developer).path("verdict");

        // Afterwards: the p95 rule is widened, the summary recomputed, a new baseline set
        jdbc.update("update rules set tolerance = 20, updated_by = ?, updated_at = now() where scenario_id = ? and metric = 'P95'",
                developerId, scenarioId);
        jdbc.update("update run_summary set p95 = 100 where run_id = ?", runId);
        fixture.baseline(scenarioId, fixture.run(scenarioId, developerId, "COMPLETED", 200.0, 300.0, 40.0, 50, 0, 1250), developerId);

        assertThat(verdicts.decide(runId, Instant.now())).as("not PENDING any more").isEmpty();
        assertThat(verdicts.pending()).doesNotContain(runId);
        JsonNode after = run(runId, developer).path("verdict");
        assertThat(after).isEqualTo(before);
        assertThat(after.path("rules").get(0).path("condition").asString()).isEqualTo("p95 <= baseline + 10 %");
    }

    @Test
    void aRunFromBeforeVerdictsHasNone() throws Exception {
        long copied = fixture.run(scenarioId, developerId, "COMPLETED", 130.0, 300.0, 40.0, 50, 0, 1250);
        // As V15 left the runs that had ended before it: verdict NULL
        long runId = jdbc.queryForObject("""
                        insert into runs (scenario_version_id, target_url, target_host, profile_type, vus, duration_sec, worker_count,
                                          status, started_by, source, started_at, finished_at, verdict)
                        select scenario_version_id, target_url, target_host, profile_type, vus, duration_sec, worker_count, status,
                               started_by, source, started_at, finished_at, null
                        from runs where id = ? returning id""",
                Long.class, copied);

        assertThat(verdicts.pending()).doesNotContain(runId);
        assertThat(verdicts.decide(runId, Instant.now())).isEmpty();
        JsonNode details = run(runId, developer);
        assertThat(details.path("run").path("verdict").isNull()).isTrue();
        assertThat(details.path("verdict").isNull()).isTrue();
    }

    // --- The pass and masking ------------------------------------------------------------------------

    @Test
    void thePassDecidesEveryDueRunAndLeavesTheOthers() {
        long due = fixture.run(scenarioId, developerId, "COMPLETED", 90.0, 300.0, 40.0, 50, 0, 1250);
        long failed = fixture.run(scenarioId, 1, developerId, "FAILED", Results.NONE, 0);
        long waiting = fixture.run(scenarioId, 1, developerId, "COMPLETED", Results.NONE, 0);
        long going = fixture.run(scenarioId, 1, developerId, "RUNNING", Results.NONE, 0);

        watch.check(Instant.now());

        assertThat(verdictOf(due)).isEqualTo("PASS");
        assertThat(verdictOf(failed)).isEqualTo("ERROR");
        assertThat(verdictOf(waiting)).isEqualTo("PENDING");
        assertThat(verdictOf(going)).isEqualTo("PENDING");
    }

    @Test
    void aViewerSeesTheSameVerdictWithTheRunsLoginsMasked() throws Exception {
        long runId = fixture.run(scenarioId, developerId, "COMPLETED", 130.0, 300.0, 40.0, 50, 0, 1250);
        verdicts.decide(runId, Instant.now());
        String viewerLogin = TEST_LOGIN_PREFIX + "verdict-viewer-" + System.nanoTime();
        userService.create(viewerLogin, null, PASSWORD, Role.VIEWER);
        MockHttpSession viewer = login(mvc, viewerLogin, PASSWORD);

        JsonNode asViewer = run(runId, viewer);
        JsonNode asDeveloper = run(runId, developer);

        assertThat(asViewer.path("verdict")).isEqualTo(asDeveloper.path("verdict"));
        assertThat(asViewer.path("run").path("verdict").asString()).isEqualTo("FAIL");
        assertThat(asViewer.path("run").path("startedBy").asString()).isEqualTo(TEST_LOGIN_PREFIX.charAt(0) + "***");
        assertThat(asViewer.path("baseline").path("setBy").asString()).endsWith("***");
        assertThat(listed(runId, viewer).path("verdict").asString()).isEqualTo("FAIL");
    }

    String verdictOf(long runId) {
        return jdbc.queryForObject("select verdict from runs where id = ?", String.class, runId);
    }

    JsonNode run(long runId, MockHttpSession session) throws Exception {
        return json.readTree(mvc.perform(get("/api/v1/runs/" + runId).session(session))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString());
    }

    /** The run as the run list shows it. */
    JsonNode listed(long runId, MockHttpSession session) throws Exception {
        JsonNode page = json.readTree(mvc.perform(get("/api/v1/runs?size=100").session(session))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString());
        Optional<JsonNode> found = StreamSupport.stream(page.path("items").spliterator(), false)
                .filter(item -> item.path("id").asLong() == runId)
                .findFirst();
        assertThat(found).as("run %d on the first page", runId).isPresent();
        return found.orElseThrow();
    }
}
