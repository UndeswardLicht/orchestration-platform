package dev.ltp.control.run;

import static dev.ltp.control.BrowserCsrf.browserCsrf;
import static dev.ltp.control.auth.AuthTestSupport.PASSWORD;
import static dev.ltp.control.auth.AuthTestSupport.TEST_LOGIN_PREFIX;
import static dev.ltp.control.auth.AuthTestSupport.login;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.data.Percentage.withPercentage;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.tdunning.math.stats.TDigest;
import dev.ltp.common.digest.DigestCodec;
import dev.ltp.control.IntegrationTest;
import dev.ltp.control.auth.Role;
import dev.ltp.control.auth.UserRepository;
import dev.ltp.control.auth.UserService;
import dev.ltp.control.metrics.ClusterService;
import dev.ltp.control.scenario.ScenarioService;
import dev.ltp.control.worker.HeartbeatMonitor;
import dev.ltp.control.worker.WorkerProperties;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Random;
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
 * US-10 through the API: workers send per-second digests (T-05), the Control Service merges them into
 * cluster seconds ({@code run_metrics}) and a run summary over the steady seconds ({@code run_summary}).
 * The aggregator is called with a chosen time, like the watchdog in {@link RunApiTests}; rolled back.
 */
@IntegrationTest
@Transactional
class ClusterApiTests {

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
    ClusterService cluster;

    @Autowired
    HeartbeatMonitor heartbeatMonitor;

    @Autowired
    RunWatchdog watchdog;

    @Autowired
    jakarta.persistence.EntityManager entityManager;

    MockHttpSession developer;

    final Random random = new Random(20261130);

    @BeforeEach
    void onlyTheTestsOwnWorkersAreFree() throws Exception {
        jdbc.update("update workers set status = 'OFFLINE'");
        developer = signInAs(Role.DEVELOPER);
    }

    /**
     * US-10 AC end to end: a reference data set split unevenly over two workers with different latencies;
     * the run's p95 and p99 differ from the exact values of the steady seconds by at most 5 %.
     */
    @Test
    void theSummaryOfACompletedRunMergesAllWorkersOverItsSteadySecondsWithinFivePercent() throws Exception {
        setWarmup(2);
        FakeWorker one = worker();
        FakeWorker two = worker();
        long runId = start(2, 10);
        long segmentOne = RunApiTests.startK6(one);
        long segmentTwo = RunApiTests.startK6(two);
        Instant startedAt = startedAt(runId);
        long first = startedAt.getEpochSecond();
        // The window ends before the first worker's k6 does: its start + 10 s
        long last = firstSegmentStart(runId).plusSeconds(10).getEpochSecond() - 1;

        // Seconds from just before the start to after the duration: warm-up and tail must be left out
        List<Double> steady = new ArrayList<>();
        long steadyRequests = 0;
        for (long s = first - 1; s <= first + 11; s++) {
            double[] fast = latencies(600, 1.0);
            double[] slow = latencies(300, 1.6);
            one.metrics(segmentOne, 1, List.of(second(s, fast, 1, 100))).andExpect(status().isNoContent());
            two.metrics(segmentTwo, 1, List.of(second(s, slow, 0, 50))).andExpect(status().isNoContent());
            if (s >= first + 3 && s <= last) {
                Arrays.stream(fast).forEach(steady::add);
                Arrays.stream(slow).forEach(steady::add);
                steadyRequests += fast.length + slow.length;
            }
        }
        aggregate(runId, Instant.now());

        // Cluster seconds: one per second, both workers merged
        JsonNode seconds = seconds(runId);
        assertThat(seconds).hasSize(13);
        assertThat(seconds.get(5).path("workers").asInt()).isEqualTo(2);
        assertThat(seconds.get(5).path("requests").asLong()).isEqualTo(900);
        assertThat(seconds.get(5).path("failed").asLong()).isEqualTo(1);
        assertThat(seconds.get(5).path("vus").asInt()).isEqualTo(150);

        // While running: a summary of the seconds so far, not done
        JsonNode running = details(runId).path("summary");
        assertThat(running.path("done").asBoolean()).isFalse();
        assertThat(running.path("partial").asBoolean()).isFalse();

        one.finish(segmentOne, 1, 0, null).andExpect(status().isNoContent());
        two.finish(segmentTwo, 1, 0, null).andExpect(status().isNoContent());
        aggregate(runId, Instant.now());

        JsonNode summary = details(runId).path("summary");
        assertThat(summary.path("done").asBoolean()).isTrue();
        assertThat(summary.path("partial").asBoolean()).isFalse();
        assertThat(summary.path("warmupSec").asInt()).isEqualTo(2);
        assertThat(summary.path("warmupLeftOut").asBoolean()).isTrue();
        // startedAt + 2 s warm-up → the next whole second; startedAt + 10 s duration → the second before
        assertThat(Instant.parse(summary.path("from").asString())).isEqualTo(Instant.ofEpochSecond(first + 3));
        assertThat(Instant.parse(summary.path("to").asString())).isEqualTo(Instant.ofEpochSecond(last));
        assertThat(summary.path("seconds").asInt()).isEqualTo((int) (last - first - 2));
        assertThat(summary.path("requests").asLong()).isEqualTo(steadyRequests);
        assertThat(summary.path("rps").asDouble()).isEqualTo(900.0);
        assertThat(summary.path("errorRate").asDouble()).isCloseTo((double) (last - first - 2) / steadyRequests, withPercentage(0.001));
        double[] reference = steady.stream().mapToDouble(Double::doubleValue).toArray();
        assertThat(summary.path("p95").asDouble()).isCloseTo(exactQuantile(reference, 0.95), withPercentage(5));
        assertThat(summary.path("p99").asDouble()).isCloseTo(exactQuantile(reference, 0.99), withPercentage(5));
        assertThat(jdbc.queryForObject("select count(*) from run_summary where run_id = ?", Integer.class, runId)).isEqualTo(1);
    }

    @Test
    void aSecondIsWrittenOnceEveryWorkerReportedItOrOneSecondAfterTheFirstReport() throws Exception {
        FakeWorker one = worker();
        FakeWorker two = worker();
        long runId = start(2, 30);
        long segmentOne = RunApiTests.startK6(one);
        long segmentTwo = RunApiTests.startK6(two);
        long s = startedAt(runId).getEpochSecond() + 1;

        one.metrics(segmentOne, 1, List.of(second(s, latencies(10, 1), 0, 5))).andExpect(status().isNoContent());
        Instant firstReport = firstReport(runId, s);
        aggregate(runId, firstReport.plusMillis(999));
        assertThat(seconds(runId)).as("worker two has not reported second s, and the grace has not run out").isEmpty();

        // The last worker's report closes it at once (US-09, D7), before the grace runs out
        two.metrics(segmentTwo, 1, List.of(second(s, latencies(10, 1), 0, 5))).andExpect(status().isNoContent());
        aggregate(runId, firstReport.plusMillis(999));
        assertThat(seconds(runId)).singleElement().satisfies(second -> assertThat(second.path("workers").asInt()).isEqualTo(2));

        // Worker two is late with second s + 1: it is written with one worker 1 s after the first report
        one.metrics(segmentOne, 1, List.of(second(s + 1, latencies(10, 1), 0, 5))).andExpect(status().isNoContent());
        Instant firstOfNext = firstReport(runId, s + 1);
        aggregate(runId, firstOfNext.plusMillis(999));
        assertThat(seconds(runId)).hasSize(1);
        aggregate(runId, firstOfNext.plusSeconds(1));
        assertThat(seconds(runId).get(1).path("workers").asInt()).isEqualTo(1);
        assertThat(seconds(runId).get(1).path("requests").asLong()).isEqualTo(10);

        // Its late second arrives: merged again
        two.metrics(segmentTwo, 1, List.of(second(s + 1, latencies(20, 1), 0, 5))).andExpect(status().isNoContent());
        aggregate(runId, firstOfNext.plusSeconds(2));
        assertThat(seconds(runId).get(1).path("workers").asInt()).isEqualTo(2);
        assertThat(seconds(runId).get(1).path("requests").asLong()).isEqualTo(30);
    }

    @Test
    void aSecondIsWrittenFiveSecondsAfterItsEndAtTheLatest() throws Exception {
        FakeWorker one = worker();
        FakeWorker two = worker();
        long runId = start(2, 30);
        long segmentOne = RunApiTests.startK6(one);
        RunApiTests.startK6(two);
        // A second far enough in the past that its end + 5 s comes before its report + 1 s
        long s = startedAt(runId).getEpochSecond() - 30;

        one.metrics(segmentOne, 1, List.of(second(s, latencies(10, 1), 0, 5))).andExpect(status().isNoContent());
        aggregate(runId, Instant.ofEpochSecond(s + 1 + 4));
        assertThat(seconds(runId)).isEmpty();
        aggregate(runId, Instant.ofEpochSecond(s + 1 + 5));
        assertThat(seconds(runId)).singleElement().satisfies(second -> assertThat(second.path("workers").asInt()).isEqualTo(1));
    }

    @Test
    void aFailedRunGetsAPartialSummaryOfWhatItMeasured() throws Exception {
        FakeWorker one = worker();
        long runId = start(1, 30);
        long segment = RunApiTests.startK6(one);
        long first = startedAt(runId).getEpochSecond();
        for (long s = first; s < first + 15; s++) {
            one.metrics(segment, 1, List.of(second(s, latencies(50, 1), 0, 5))).andExpect(status().isNoContent());
        }

        one.finish(segment, 1, 107, null).andExpect(status().isNoContent());
        aggregate(runId, Instant.now());

        JsonNode summary = details(runId).path("summary");
        assertThat(details(runId).path("run").path("status").asString()).isEqualTo("FAILED");
        assertThat(summary.path("done").asBoolean()).isTrue();
        assertThat(summary.path("partial").asBoolean()).isTrue();
        // warm-up 10 s (the default): seconds 11..14 of the 30 s run
        assertThat(summary.path("warmupLeftOut").asBoolean()).isTrue();
        assertThat(summary.path("seconds").asInt()).isEqualTo(4);
    }

    // US-04: what was measured until the cancel stays, marked partial
    @Test
    void aCancelledRunGetsAPartialSummaryOfWhatItMeasured() throws Exception {
        FakeWorker one = worker();
        long runId = start(1, 30);
        long segment = RunApiTests.startK6(one);
        long first = startedAt(runId).getEpochSecond();
        for (long s = first; s < first + 15; s++) {
            one.metrics(segment, 1, List.of(second(s, latencies(50, 1), 0, 5))).andExpect(status().isNoContent());
        }

        mvc.perform(post("/api/v1/runs/" + runId + "/cancel").session(developer).with(browserCsrf()))
                .andExpect(status().isAccepted());
        aggregate(runId, Instant.now());
        assertThat(details(runId).path("summary").path("done").asBoolean()).as("still CANCELLING").isFalse();

        one.finish(segment, 1, 105, null).andExpect(status().isNoContent());
        aggregate(runId, Instant.now());

        JsonNode summary = details(runId).path("summary");
        assertThat(details(runId).path("run").path("status").asString()).isEqualTo("CANCELLED");
        assertThat(summary.path("done").asBoolean()).isTrue();
        assertThat(summary.path("partial").asBoolean()).isTrue();
        assertThat(summary.path("seconds").asInt()).isEqualTo(4);
    }

    /**
     * US-07, D8: worker two reports 5 s, is lost, and its replacement reports from the 10th second. The
     * lost worker's seconds count; the 5 s gap with one worker is left out of the summary, so its requests
     * per second are the full load.
     */
    @Test
    void aReassignedRunKeepsTheLostWorkersSecondsAndLeavesTheGapOutOfItsSummary() throws Exception {
        setWarmup(0);
        FakeWorker one = worker();
        FakeWorker two = worker();
        FakeWorker spare = worker();
        long runId = start(2, 20);
        long segmentOne = RunApiTests.startK6(one);
        long segmentTwo = RunApiTests.startK6(two);
        long s0 = startedAt(runId).getEpochSecond();
        for (long s = s0; s < s0 + 20; s++) {
            one.metrics(segmentOne, 1, List.of(second(s, latencies(10, 1), 0, 5))).andExpect(status().isNoContent());
        }
        for (long s = s0; s < s0 + 5; s++) {
            two.metrics(segmentTwo, 1, List.of(second(s, latencies(10, 1), 0, 5))).andExpect(status().isNoContent());
        }

        jdbc.update("update workers set last_heartbeat_at = ? where id = ?", Timestamp.from(Instant.now().minusSeconds(16)), two.id);
        heartbeatMonitor.markLost(Instant.now());
        watchdog.check(Instant.now());
        assertThat(spare.takeAssignment().path("attempt").asInt()).isEqualTo(2);
        assertThat(spare.busy(segmentTwo)).isEmpty();
        for (long s = s0 + 10; s < s0 + 20; s++) {
            spare.metrics(segmentTwo, 2, List.of(second(s, latencies(10, 1), 0, 5))).andExpect(status().isNoContent());
        }
        spare.finish(segmentTwo, 2, 0, null).andExpect(status().isNoContent());
        one.finish(segmentOne, 1, 0, null).andExpect(status().isNoContent());
        aggregate(runId, Instant.now());

        List<Long> withOneWorker = seconds(runId).valueStream()
                .filter(second -> second.path("workers").asInt() == 1)
                .map(second -> Instant.parse(second.path("second").asString()).getEpochSecond())
                .toList();
        assertThat(withOneWorker).containsExactly(s0 + 5, s0 + 6, s0 + 7, s0 + 8, s0 + 9);
        JsonNode summary = details(runId).path("summary");
        assertThat(details(runId).path("run").path("status").asString()).isEqualTo("COMPLETED");
        assertThat(summary.path("done").asBoolean()).isTrue();
        assertThat(summary.path("partial").asBoolean()).isFalse();
        assertThat(summary.path("gapSeconds").asInt()).isEqualTo(5);
        assertThat(summary.path("rps").asDouble()).as("two workers, 10 requests/s each").isEqualTo(20.0);
        assertThat(summary.path("requests").asLong()).isEqualTo(20L * summary.path("seconds").asInt());
    }

    @Test
    void aRunThatEndedDuringItsWarmUpIsSummedUpWhole() throws Exception {
        FakeWorker one = worker();
        long runId = start(1, 30);
        long segment = RunApiTests.startK6(one);
        long first = startedAt(runId).getEpochSecond();
        for (long s = first; s < first + 3; s++) {
            one.metrics(segment, 1, List.of(second(s, latencies(50, 1), 0, 5))).andExpect(status().isNoContent());
        }

        one.finish(segment, 1, 107, null).andExpect(status().isNoContent());
        aggregate(runId, Instant.now());

        JsonNode summary = details(runId).path("summary");
        assertThat(summary.path("warmupLeftOut").asBoolean()).isFalse();
        assertThat(summary.path("seconds").asInt()).isEqualTo(3);
        assertThat(summary.path("requests").asLong()).isEqualTo(150);
    }

    @Test
    void secondsArrivingAfterTheSummaryRecomputeIt() throws Exception {
        setWarmup(0);
        FakeWorker one = worker();
        long runId = start(1, 30);
        long segment = RunApiTests.startK6(one);
        long first = startedAt(runId).getEpochSecond() + 1;
        one.metrics(segment, 1, List.of(second(first, latencies(50, 1), 0, 5))).andExpect(status().isNoContent());
        one.finish(segment, 1, 0, null).andExpect(status().isNoContent());
        aggregate(runId, Instant.now());
        assertThat(details(runId).path("summary").path("requests").asLong()).isEqualTo(50);

        // The last second of the segment, delivered within the minute after its end
        one.metrics(segment, 1, List.of(second(first + 1, latencies(70, 1), 0, 5))).andExpect(status().isNoContent());
        aggregate(runId, Instant.now());

        assertThat(details(runId).path("summary").path("requests").asLong()).isEqualTo(120);
        assertThat(details(runId).path("summary").path("seconds").asInt()).isEqualTo(2);
    }

    @Test
    void withoutSecondsThereIsNoSummaryAndEveryRoleReadsTheSeconds() throws Exception {
        worker();
        long runId = start(1, 30);

        assertThat(details(runId).path("summary").isNull()).isTrue();
        mvc.perform(get("/api/v1/runs/" + runId + "/metrics").session(signInAs(Role.VIEWER)))
                .andExpect(status().isOk())
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.content().json("[]"));
        mvc.perform(get("/api/v1/runs/999999999/metrics").session(developer)).andExpect(status().isNotFound());
        mvc.perform(get("/api/v1/runs/" + runId + "/metrics")).andExpect(status().isUnauthorized());
    }

    @Test
    void theRunKeepsTheWarmUpItStartedWith() throws Exception {
        setWarmup(25);
        worker();
        long runId = start(1, 30);
        setWarmup(5);

        assertThat(details(runId).path("run").path("warmupSec").asInt()).isEqualTo(25);
    }

    // --- Helpers --------------------------------------------------------------------------------------

    /**
     * One aggregator pass for the run at {@code now}. In production a run's new status is committed before
     * the aggregator's own transaction reads it; here everything is one transaction, so flush first.
     */
    void aggregate(long runId, Instant now) {
        entityManager.flush();
        cluster.aggregate(runId, now);
    }

    /** Log-normal around 40 ms with a 2 % slow tail, times {@code slower}. */
    double[] latencies(int count, double slower) {
        double[] values = new double[count];
        for (int i = 0; i < count; i++) {
            double median = random.nextDouble() < 0.02 ? 300 : 40;
            values[i] = median * Math.exp(0.45 * random.nextGaussian()) * slower;
        }
        return values;
    }

    static Map<String, Object> second(long epochSecond, double[] durations, long failed, int vus) {
        TDigest digest = DigestCodec.newDigest();
        for (double value : durations) {
            digest.add(value);
        }
        return Map.of("epochSecond", epochSecond, "digest", DigestCodec.toBase64(digest), "reqs", (long) durations.length,
                "failed", failed, "vus", vus);
    }

    static double exactQuantile(double[] values, double q) {
        double[] sorted = values.clone();
        Arrays.sort(sorted);
        double pos = q * (sorted.length - 1);
        int lower = (int) Math.floor(pos);
        int upper = Math.min(lower + 1, sorted.length - 1);
        return sorted[lower] + (pos - lower) * (sorted[upper] - sorted[lower]);
    }

    /** When every worker had started k6; read through the API, which sees what JPA has not flushed yet. */
    /** When the first worker started k6: the earliest segment start. */
    Instant firstSegmentStart(long runId) throws Exception {
        return details(runId).path("segments").valueStream()
                .map(segment -> Instant.parse(segment.path("startedAt").asString()))
                .min(Instant::compareTo)
                .orElseThrow();
    }

    /** When the first worker row of the second arrived (the Control Service's clock). */
    Instant firstReport(long runId, long epochSecond) {
        return jdbc.queryForObject("select min(received_at) from metric_points where run_id = ? and second = ?",
                        java.sql.Timestamp.class, runId, java.sql.Timestamp.from(Instant.ofEpochSecond(epochSecond)))
                .toInstant();
    }

    Instant startedAt(long runId) throws Exception {
        return Instant.parse(details(runId).path("run").path("startedAt").asString());
    }

    void setWarmup(int warmupSec) throws Exception {
        MockHttpSession admin = login(mvc, IntegrationTest.ADMIN_LOGIN, IntegrationTest.ADMIN_PASSWORD);
        mvc.perform(put("/api/v1/settings/limits")
                        .session(admin)
                        .with(browserCsrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"maxRps\": 1000, \"maxDurationSec\": 1800, \"k6Cpus\": 1, \"k6MemoryMb\": 512, \"warmupSec\": "
                                + warmupSec + "}"))
                .andExpect(status().isOk());
    }

    FakeWorker worker() throws Exception {
        return FakeWorker.register(mvc, json, workerProperties.registrationToken(), "it-cluster-worker-" + System.nanoTime());
    }

    MockHttpSession signInAs(Role role) throws Exception {
        String login = TEST_LOGIN_PREFIX + role.name().toLowerCase() + "-" + System.nanoTime();
        userService.create(login, null, PASSWORD, role);
        return login(mvc, login, PASSWORD);
    }

    long start(int workers, int durationSec) throws Exception {
        long adminId = users.findActiveByLogin(IntegrationTest.ADMIN_LOGIN).orElseThrow().getId();
        long scenarioId = scenarioService.create("it-cluster-scenario-" + System.nanoTime(), null, RunApiTests.SCRIPT, adminId).id();
        Map<String, Object> body = RunApiTests.body(scenarioId, workers);
        body.put("durationSec", durationSec);
        String response = mvc.perform(post("/api/v1/runs")
                        .session(developer)
                        .with(browserCsrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(body)))
                .andExpect(status().isAccepted())
                .andReturn()
                .getResponse()
                .getContentAsString();
        return json.readTree(response).path("runId").asLong();
    }

    JsonNode details(long runId) throws Exception {
        return json.readTree(mvc.perform(get("/api/v1/runs/" + runId).session(developer))
                .andExpect(status().isOk())
                .andReturn()
                .getResponse()
                .getContentAsString());
    }

    JsonNode seconds(long runId) throws Exception {
        return json.readTree(mvc.perform(get("/api/v1/runs/" + runId + "/metrics").session(developer))
                .andExpect(status().isOk())
                .andReturn()
                .getResponse()
                .getContentAsString());
    }
}
