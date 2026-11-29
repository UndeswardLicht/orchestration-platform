package dev.ltp.control.run;

import static dev.ltp.control.BrowserCsrf.browserCsrf;
import static dev.ltp.control.auth.AuthTestSupport.PASSWORD;
import static dev.ltp.control.auth.AuthTestSupport.TEST_LOGIN_PREFIX;
import static dev.ltp.control.auth.AuthTestSupport.login;
import static dev.ltp.control.run.FakeWorker.second;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import dev.ltp.common.digest.DigestCodec;
import dev.ltp.control.IntegrationTest;
import dev.ltp.control.auth.Role;
import dev.ltp.control.auth.UserRepository;
import dev.ltp.control.auth.UserService;
import dev.ltp.control.scenario.ScenarioService;
import dev.ltp.control.worker.WorkerProperties;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashMap;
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
 * T-05: workers send per-second metrics of their segment; the Control Service keeps them per segment
 * attempt and UTC second ({@code metric_points}) and the run shows what each worker reported. Rolled back
 * like {@link RunApiTests}.
 */
@IntegrationTest
@Transactional
class RunMetricsApiTests {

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

    MockHttpSession developer;

    /** A recent whole UTC second, inside every segment's time window. */
    final long now = Instant.now().truncatedTo(ChronoUnit.SECONDS).getEpochSecond();

    @BeforeEach
    void onlyTheTestsOwnWorkersAreFree() throws Exception {
        jdbc.update("update workers set status = 'OFFLINE'");
        String login = TEST_LOGIN_PREFIX + "developer-" + System.nanoTime();
        userService.create(login, null, PASSWORD, Role.DEVELOPER);
        developer = login(mvc, login, PASSWORD);
    }

    @Test
    void eachWorkersSecondsAreStoredAsSentAndTheRunShowsWhatEachReported() throws Exception {
        FakeWorker one = worker();
        FakeWorker two = worker();
        long runId = start(2);
        long first = startK6(one);
        long second = startK6(two);

        one.metrics(first, 1, List.of(
                        second(now - 2, 40, 0, 5, 12.5, 18.0), second(now - 1, 50, 1, 5, 20.0), second(now, 45, 0, 4, 31.0)))
                .andExpect(status().isNoContent());
        two.metrics(second, 1, List.of(second(now - 1, 60, 2, 5, 15.0))).andExpect(status().isNoContent());

        // One row per segment attempt and second, with the digest's bytes and the run
        assertThat(jdbc.queryForObject("select count(*) from metric_points where run_id = ?", Integer.class, runId)).isEqualTo(4);
        Map<String, Object> row = jdbc.queryForMap(
                "select attempt, second, reqs, failed, vus, digest from metric_points where run_segment_id = ? and second = ?",
                first, Timestamp.from(Instant.ofEpochSecond(now - 2)));
        assertThat(row).containsEntry("attempt", 1).containsEntry("reqs", 40L).containsEntry("failed", 0L).containsEntry("vus", 5);
        var digest = DigestCodec.fromBytes((byte[]) row.get("digest"));
        assertThat(digest.size()).isEqualTo(2);
        assertThat(digest.getMax()).isEqualTo(18.0);

        JsonNode segments = details(runId).path("segments");
        JsonNode reportedByOne = segmentOf(segments, one).path("metrics");
        assertThat(reportedByOne.path("seconds").asInt()).isEqualTo(3);
        assertThat(reportedByOne.path("requests").asLong()).isEqualTo(135);
        assertThat(reportedByOne.path("failed").asLong()).isEqualTo(1);
        assertThat(reportedByOne.path("peakVus").asInt()).isEqualTo(5);
        assertThat(Instant.parse(reportedByOne.path("lastSecond").asString())).isEqualTo(Instant.ofEpochSecond(now));
        assertThat(segmentOf(segments, two).path("metrics").path("requests").asLong()).isEqualTo(60);
    }

    @Test
    void aSegmentWithoutMetricsShowsZeros() throws Exception {
        FakeWorker one = worker();
        long runId = start(1);

        JsonNode metrics = details(runId).path("segments").get(0).path("metrics");

        assertThat(metrics.path("seconds").asInt()).isZero();
        assertThat(metrics.path("peakVus").asInt()).isZero();
        assertThat(metrics.path("lastSecond").isNull()).isTrue();
        assertThat(one.name).isNotBlank();
    }

    @Test
    void aResentSecondIsKeptAsItWasFirstStored() throws Exception {
        FakeWorker one = worker();
        long runId = start(1);
        long segment = startK6(one);

        one.metrics(segment, 1, List.of(second(now - 1, 40, 0, 5, 12.5))).andExpect(status().isNoContent());
        // The worker did not get the answer and sends the second again, with the next one
        one.metrics(segment, 1, List.of(second(now - 1, 99, 9, 9, 99.0), second(now, 30, 0, 5, 14.0)))
                .andExpect(status().isNoContent());
        // A second twice in one batch counts once
        one.metrics(segment, 1, List.of(second(now, 31, 0, 5, 1.0), second(now, 32, 0, 5, 1.0))).andExpect(status().isNoContent());

        assertThat(jdbc.queryForList("select reqs from metric_points where run_id = ? order by second", Long.class, runId))
                .containsExactly(40L, 30L);
    }

    @Test
    void onlyTheSegmentsWorkerWithItsCurrentAttemptMaySend() throws Exception {
        FakeWorker one = worker();
        FakeWorker other = worker();
        long runId = start(1);
        long ownerId = jdbc.queryForObject("select worker_id from run_segments where run_id = ?", Long.class, runId);
        FakeWorker owner = ownerId == one.id ? one : other;
        FakeWorker stranger = owner == one ? other : one;
        long segment = startK6(owner);

        stranger.metrics(segment, 1, List.of(second(now, 1, 0, 1, 10.0)))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.detail").value("Segment " + segment + " belongs to another worker"));
        owner.metrics(segment, 2, List.of(second(now, 1, 0, 1, 10.0)))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.detail").value("Attempt 2 of segment " + segment + " is outdated; the current attempt is 1"));
        owner.metrics(999_999_999L, 1, List.of(second(now, 1, 0, 1, 10.0))).andExpect(status().isNotFound());
        mvc.perform(post("/internal/v1/segments/" + segment + "/metrics")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"attempt\": 1, \"seconds\": []}"))
                .andExpect(status().isUnauthorized());
        assertThat(jdbc.queryForObject("select count(*) from metric_points where run_segment_id = ?", Integer.class, segment)).isZero();
    }

    @Test
    void theLastSecondsOfAnEndedSegmentArriveForAMinuteThenNoMore() throws Exception {
        FakeWorker one = worker();
        start(1);
        long segment = startK6(one);
        one.finish(segment, 1, 0, null).andExpect(status().isNoContent());

        one.metrics(segment, 1, List.of(second(now, 10, 0, 1, 10.0))).andExpect(status().isNoContent());

        jdbc.update("update run_segments set finished_at = now() - interval '61 seconds' where id = ?", segment);
        one.metrics(segment, 1, List.of(second(now - 1, 10, 0, 1, 10.0)))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.detail").value(org.hamcrest.Matchers.containsString("its metrics are no longer accepted")));
    }

    @Test
    void invalidSecondsAreRefusedNamingTheFieldAndNothingIsStored() throws Exception {
        FakeWorker one = worker();
        long runId = start(1);
        long segment = startK6(one);
        Map<String, Object> wrongDigest = new HashMap<>(second(now, 1, 0, 1, 10.0));
        wrongDigest.put("digest", Base64.getEncoder().encodeToString("not a digest".getBytes()));
        Map<String, Object> negative = new HashMap<>(second(now, 1, 0, 1, 10.0));
        negative.put("reqs", -1);

        one.metrics(segment, 1, List.of(second(now, 1, 0, 1, 10.0), second(now - 3600, 1, 0, 1, 10.0)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errors[0].field").value("seconds[1].epochSecond"))
                .andExpect(jsonPath("$.errors[0].message").value(org.hamcrest.Matchers.containsString("is the worker's clock off?")));
        one.metrics(segment, 1, List.of(second(now + 3600, 1, 0, 1, 10.0)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errors[0].field").value("seconds[0].epochSecond"));
        one.metrics(segment, 1, List.of(wrongDigest))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errors[0].field").value("seconds[0].digest"));
        one.metrics(segment, 1, List.of(negative))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errors[0].field").value("seconds[0].reqs"));
        List<Map<String, Object>> tooMany = new ArrayList<>();
        for (int i = 0; i < 601; i++) {
            tooMany.add(second(now - i, 1, 0, 1, 10.0));
        }
        one.metrics(segment, 1, tooMany).andExpect(status().isBadRequest()).andExpect(jsonPath("$.errors[0].field").value("seconds"));

        assertThat(jdbc.queryForObject("select count(*) from metric_points where run_id = ?", Integer.class, runId)).isZero();
    }

    @Test
    void aBatchCountsAsAHeartbeat() throws Exception {
        FakeWorker one = worker();
        start(1);
        long segment = startK6(one);
        jdbc.update("update workers set last_heartbeat_at = now() - interval '10 seconds' where id = ?", one.id);

        one.metrics(segment, 1, List.of(second(now, 1, 0, 1, 10.0))).andExpect(status().isNoContent());

        Instant seen = jdbc.queryForObject("select last_heartbeat_at from workers where id = ?", Timestamp.class, one.id).toInstant();
        assertThat(seen).isAfter(Instant.now().minusSeconds(5));
    }

    // --- Helpers --------------------------------------------------------------------------------------

    FakeWorker worker() throws Exception {
        return FakeWorker.register(mvc, json, workerProperties.registrationToken(), "it-metrics-worker-" + System.nanoTime());
    }

    long start(int workers) throws Exception {
        long adminId = users.findActiveByLogin(IntegrationTest.ADMIN_LOGIN).orElseThrow().getId();
        long scenarioId = scenarioService.create("it-metrics-scenario-" + System.nanoTime(), null, RunApiTests.SCRIPT, adminId).id();
        Map<String, Object> body = RunApiTests.body(scenarioId, workers);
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

    static long startK6(FakeWorker worker) throws Exception {
        return RunApiTests.startK6(worker);
    }

    JsonNode details(long runId) throws Exception {
        return json.readTree(mvc.perform(get("/api/v1/runs/" + runId).session(developer))
                .andExpect(status().isOk())
                .andReturn()
                .getResponse()
                .getContentAsString());
    }

    static JsonNode segmentOf(JsonNode segments, FakeWorker worker) {
        return segments.valueStream()
                .filter(segment -> segment.path("workerId").asLong() == worker.id)
                .findFirst()
                .orElseThrow(() -> new AssertionError("no segment of worker " + worker.name));
    }
}
