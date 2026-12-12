package dev.ltp.control.run;

import static dev.ltp.control.BrowserCsrf.browserCsrf;
import static dev.ltp.control.auth.AuthTestSupport.login;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import dev.ltp.control.DatabaseOwner;
import dev.ltp.control.IntegrationTest;
import dev.ltp.control.auth.UserRepository;
import dev.ltp.control.baseline.BaselineFixture;
import dev.ltp.control.scenario.ScenarioService;
import dev.ltp.control.worker.WorkerProperties;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.web.servlet.MockMvc;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * US-13 acceptance, end to end with committed data and the real background passes: given a scenario with a
 * baseline and rules, a run is started, its workers report and end k6, the run COMPLETES, the aggregator stores
 * its summary and the verdict pass stores the verdict within 5 s (AC; KPI-4: within 5 s of the last worker
 * report), with baseline value, actual value and status for each rule.
 *
 * <p>Not rolled back, like {@link LivePushTests}: it deletes the run it measured (its verdict goes with it) and its
 * workers. The scenario, its baseline run and rules stay: baselines are history and cannot be deleted. The
 * scenario's name does not start with "it-", so the scenario list test does not count it.
 */
@IntegrationTest
class VerdictTimingTests {

    static final Duration KPI_4 = Duration.ofSeconds(5);

    @Autowired
    MockMvc mvc;

    @Autowired
    JsonMapper json;

    @Autowired
    JdbcTemplate jdbc;

    @Autowired
    DatabaseOwner owner;

    @Autowired
    UserRepository users;

    @Autowired
    ScenarioService scenarioService;

    @Autowired
    WorkerProperties workerProperties;

    final List<Long> runs = new ArrayList<>();
    final List<String> workers = new ArrayList<>();

    @AfterEach
    void deleteWhatTheTestMade() {
        for (long runId : runs) {
            for (String table : List.of("run_summary", "run_metrics", "metric_points")) {
                owner.update("delete from " + table + " where run_id = ?", runId);
            }
            owner.update("delete from run_segment_attempts where run_segment_id in (select id from run_segments where run_id = ?)", runId);
            owner.update("delete from run_segments where run_id = ?", runId);
            owner.update("delete from runs where id = ?", runId);
        }
        workers.forEach(name -> owner.update("delete from workers where name = ?", name));
    }

    @Test
    void givenRulesWhenARunCompletesThenItsVerdictIsStoredWithinFiveSecondsAndEachRuleShowsBaselineActualAndStatus()
            throws Exception {
        // Workers left ONLINE by other tests must not take a segment that nobody here starts
        jdbc.update("update workers set status = 'OFFLINE' where status in ('ONLINE', 'BUSY')");
        long adminId = users.findActiveByLogin(IntegrationTest.ADMIN_LOGIN).orElseThrow().getId();
        long scenarioId = scenarioService.create("verdict-timing-" + System.nanoTime(), null, RunApiTests.SCRIPT, adminId).id();
        BaselineFixture fixture = new BaselineFixture(jdbc);
        long baselineRun = fixture.run(scenarioId, 1, adminId, "COMPLETED", BaselineFixture.Results.COMPLETE, 100);
        fixture.baseline(scenarioId, baselineRun, adminId);
        // Wide tolerances: the run's few requests must keep them, so the verdict is PASS for sure
        fixture.rule(scenarioId, "P95", "LTE", "ABSOLUTE", 1_000_000, adminId);
        fixture.rule(scenarioId, "ERROR_RATE", "LTE", "ABSOLUTE", 100, adminId);

        MockHttpSession admin = login(mvc, IntegrationTest.ADMIN_LOGIN, IntegrationTest.ADMIN_PASSWORD);
        FakeWorker worker = worker();
        long runId = start(admin, scenarioId);
        long segment = RunApiTests.startK6(worker);
        long s = Instant.now().getEpochSecond() - 1;
        worker.metrics(segment, 1, List.of(FakeWorker.second(s, 4, 0, 5, 40, 42, 44, 48))).andExpect(status().isNoContent());

        worker.finish(segment, 1, 0, null).andExpect(status().is2xxSuccessful());
        Instant ended = Instant.now();
        String verdict = waitForVerdict(runId, KPI_4.plusSeconds(5));
        Duration took = Duration.between(ended, Instant.now());

        assertThat(verdict).isEqualTo("PASS");
        assertThat(took).as("AC: the verdict is stored within 5 s of the run's end").isLessThan(KPI_4);
        Map<String, Object> stored = jdbc.queryForMap("select last_report_at, computed_at from verdicts where run_id = ?", runId);
        Duration kpi4 = Duration.between(((Timestamp) stored.get("last_report_at")).toInstant(),
                ((Timestamp) stored.get("computed_at")).toInstant());
        assertThat(kpi4).as("KPI-4 as stored: last worker report to verdict").isLessThan(KPI_4).isGreaterThanOrEqualTo(Duration.ZERO);

        JsonNode details = json.readTree(mvc.perform(get("/api/v1/runs/" + runId).session(admin))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString());
        assertThat(details.path("run").path("status").asString()).isEqualTo("COMPLETED");
        assertThat(details.path("run").path("verdict").asString()).isEqualTo("PASS");
        JsonNode rules = details.path("verdict").path("rules");
        assertThat(rules.size()).isEqualTo(2);
        for (JsonNode rule : rules) {
            assertThat(rule.path("baseline").isNumber()).as("baseline value").isTrue();
            assertThat(rule.path("actual").isNumber()).as("actual value").isTrue();
            assertThat(rule.path("status").asString()).isEqualTo("PASS");
        }
        assertThat(rules.get(0).path("baseline").asDouble()).isEqualTo(100);
        assertThat(rules.get(0).path("actual").asDouble()).isEqualTo(details.path("summary").path("p95").asDouble());
        assertThat(rules.get(1).path("actual").asDouble()).isZero();
    }

    /** Polls the run's verdict until it is no longer PENDING, at most {@code timeout}. */
    String waitForVerdict(long runId, Duration timeout) throws InterruptedException {
        Instant until = Instant.now().plus(timeout);
        String verdict = verdictOf(runId);
        while ("PENDING".equals(verdict) && Instant.now().isBefore(until)) {
            Thread.sleep(20);
            verdict = verdictOf(runId);
        }
        return verdict;
    }

    String verdictOf(long runId) {
        return jdbc.queryForObject("select verdict from runs where id = ?", String.class, runId);
    }

    FakeWorker worker() throws Exception {
        String name = "it-verdict-timing-worker-" + System.nanoTime();
        workers.add(name);
        return FakeWorker.register(mvc, json, workerProperties.registrationToken(), name);
    }

    long start(MockHttpSession session, long scenarioId) throws Exception {
        String response = mvc.perform(post("/api/v1/runs")
                        .session(session)
                        .with(browserCsrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(RunApiTests.body(scenarioId, 1))))
                .andExpect(status().isAccepted())
                .andReturn()
                .getResponse()
                .getContentAsString();
        long runId = json.readTree(response).path("runId").asLong();
        runs.add(runId);
        return runId;
    }
}
