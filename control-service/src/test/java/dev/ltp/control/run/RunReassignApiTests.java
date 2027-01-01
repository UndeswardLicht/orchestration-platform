package dev.ltp.control.run;

import static dev.ltp.control.BrowserCsrf.browserCsrf;
import static dev.ltp.control.auth.AuthTestSupport.PASSWORD;
import static dev.ltp.control.auth.AuthTestSupport.TEST_LOGIN_PREFIX;
import static dev.ltp.control.auth.AuthTestSupport.login;
import static dev.ltp.control.run.RunApiTests.body;
import static dev.ltp.control.run.RunApiTests.startK6;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import dev.ltp.control.IntegrationTest;
import dev.ltp.control.auth.Role;
import dev.ltp.control.auth.UserRepository;
import dev.ltp.control.auth.UserService;
import dev.ltp.control.scenario.ScenarioService;
import dev.ltp.control.worker.HeartbeatMonitor;
import dev.ltp.control.worker.WorkerProperties;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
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
 * US-07: the work of a lost worker is reissued to another worker. A worker goes silent, the heartbeat
 * monitor marks it LOST, and the watchdog moves its segment to a free worker as the next attempt, which
 * runs until the run's planned end. Without a free worker the run waits 30 s, then fails (D6); with less
 * than 10 s left the segment ends LOST and the run completes without it (D6b). Workers are played through
 * the real worker protocol ({@link FakeWorker}); the real {@code docker kill} is in the US-07 overview.
 *
 * <p>Transactional like {@link RunApiTests}: only the test's own workers are free, a worker is lost by
 * moving its last heartbeat back, and the watchdog is called with a chosen time.
 */
@IntegrationTest
@Transactional
class RunReassignApiTests {

    private static final Pattern DURATION = Pattern.compile("duration: '(\\d+)s'");

    @Autowired
    MockMvc mvc;

    @Autowired
    JsonMapper json;

    @Autowired
    JdbcTemplate jdbc;

    @Autowired
    jakarta.persistence.EntityManager entityManager;

    @Autowired
    UserService userService;

    @Autowired
    UserRepository users;

    @Autowired
    ScenarioService scenarioService;

    @Autowired
    WorkerProperties workerProperties;

    @Autowired
    HeartbeatMonitor heartbeatMonitor;

    @Autowired
    RunWatchdog watchdog;

    MockHttpSession developer;

    @BeforeEach
    void onlyTheTestsOwnWorkersAreFree() throws Exception {
        jdbc.update("update workers set status = 'OFFLINE'");
        String login = TEST_LOGIN_PREFIX + "developer-" + System.nanoTime();
        userService.create(login, null, PASSWORD, Role.DEVELOPER);
        developer = login(mvc, login, PASSWORD);
    }

    // --- Acceptance criterion ------------------------------------------------------------------------

    @Test
    void theSegmentOfALostWorkerIsReissuedToAFreeWorkerWithTheTimeLeftAndTheRunCompletes() throws Exception {
        FakeWorker one = worker();
        FakeWorker two = worker();
        FakeWorker spare = worker();
        long runId = start(2, 120);
        long first = startK6(one);
        long second = startK6(two);
        Instant plannedEnd = startedAt(runId).plusSeconds(120);
        long s0 = startedAt(runId).getEpochSecond();
        two.metrics(second, 1, List.of(FakeWorker.second(s0, 10, 0, 5, 12.0))).andExpect(status().isNoContent());

        lose(two);
        assertThat(spare.idle()).as("nothing to do until the watchdog has run").isEmpty();
        watchdog.check(Instant.now());

        // The free worker gets the same execution segment as attempt 2, for the time left
        JsonNode assign = spare.takeAssignment();
        int left = (int) Duration.between(Instant.now(), plannedEnd).toSeconds();
        assertThat(assign.path("segmentId").asLong()).isEqualTo(second);
        assertThat(assign.path("attempt").asInt()).isEqualTo(2);
        assertThat(assign.path("segment").asString()).isEqualTo("1/2:1");
        assertThat(durationOf(assign)).as("k6 runs until the run's planned end").isBetween(left, left + 2);
        assertThat(assign.path("stopAfterSec").asInt()).as("hard stop: planned end + 60 s").isBetween(left + 60, left + 62);

        JsonNode details = details(runId);
        assertThat(details.path("run").path("status").asString()).isEqualTo("RUNNING");
        assertThat(details.path("run").path("reassigned").asBoolean()).isTrue();
        JsonNode moved = details.path("segments").get(1);
        assertThat(moved.path("workerName").asString()).isEqualTo(spare.name);
        assertThat(moved.path("attempt").asInt()).isEqualTo(2);
        assertThat(moved.path("status").asString()).isEqualTo("ASSIGNED");
        assertThat(moved.path("startedAt").isNull()).isTrue();
        assertThat(moved.path("metrics").path("requests").asLong()).as("the lost worker's seconds are kept").isEqualTo(10);
        assertThat(moved.path("previousAttempts")).singleElement().satisfies(attempt -> {
            assertThat(attempt.path("attempt").asInt()).isEqualTo(1);
            assertThat(attempt.path("workerName").asString()).isEqualTo(two.name);
            assertThat(attempt.path("startedAt").isNull()).isFalse();
            assertThat(attempt.path("endedBecause").asString()).isEqualTo("LOST");
        });
        assertThat(details.path("segments").get(0).path("previousAttempts")).isEmpty();
        assertThat(audit("run.reassigned", runId)).singleElement().satisfies(entry -> {
            assertThat(entry.path("segment").asInt()).isEqualTo(2);
            assertThat(entry.path("from").asString()).isEqualTo(two.name);
            assertThat(entry.path("to").asString()).isEqualTo(spare.name);
            assertThat(entry.path("attempt").asInt()).isEqualTo(2);
            assertThat(entry.path("because").asString()).isEqualTo("LOST");
        });

        // The replacement starts, reports and finishes; the run completes
        assertThat(spare.busy(second)).isEmpty();
        assertThat(details(runId).path("segments").get(1).path("status").asString()).isEqualTo("RUNNING");
        spare.metrics(second, 2, List.of(FakeWorker.second(s0 + 30, 20, 0, 5, 11.0))).andExpect(status().isNoContent());
        spare.finish(second, 2, 0, null).andExpect(status().isNoContent());
        one.finish(first, 1, 0, null).andExpect(status().isNoContent());

        JsonNode done = details(runId);
        assertThat(done.path("run").path("status").asString()).isEqualTo("COMPLETED");
        assertThat(done.path("run").path("reassigned").asBoolean()).isTrue();
        assertThat(done.path("segments").get(1).path("metrics").path("requests").asLong())
                .as("both attempts' requests")
                .isEqualTo(30);
        assertThat(runListed(runId).path("reassigned").asBoolean()).as("the run list shows it too").isTrue();
    }

    @Test
    void withoutAFreeWorkerTheSegmentWaits30SecondsThenTheRunFailsWithTheReason() throws Exception {
        FakeWorker one = worker();
        FakeWorker two = worker();
        long runId = start(2, 120);
        long first = startK6(one);
        startK6(two);

        Instant lostAt = lose(two);
        watchdog.check(lostAt.plusSeconds(29));
        JsonNode waiting = details(runId);
        assertThat(waiting.path("run").path("status").asString()).isEqualTo("RUNNING");
        assertThat(waiting.path("segments").get(1).path("workerName").asString()).isEqualTo(two.name);
        assertThat(waiting.path("segments").get(1).path("attempt").asInt()).isEqualTo(1);

        watchdog.check(lostAt.plusSeconds(30));

        JsonNode run = details(runId).path("run");
        assertThat(run.path("status").asString()).isEqualTo("FAILED");
        assertThat(run.path("failureReason").asString())
                .isEqualTo("Worker '" + two.name + "' was lost (no heartbeat) while running segment 2 of 2, and no free "
                        + "worker took it over within 30 s");
        assertThat(audit("run.failed", runId)).singleElement()
                .satisfies(entry -> assertThat(entry.path("reason").asString()).isEqualTo(run.path("failureReason").asString()));
        assertThat(one.busy(first)).as("the other worker stops").extracting(c -> c.path("type").asString()).containsExactly("CANCEL");
        assertThat(details(runId).path("segments").get(1).path("status").asString()).isEqualTo("FAILED");
    }

    @Test
    void aWorkerThatBecomesFreeWithinThe30SecondsTakesTheSegmentOver() throws Exception {
        FakeWorker one = worker();
        FakeWorker two = worker();
        long runId = start(2, 120);
        startK6(one);
        long second = startK6(two);

        Instant lostAt = lose(two);
        watchdog.check(lostAt.plusSeconds(10));
        FakeWorker late = worker();
        watchdog.check(lostAt.plusSeconds(20));

        JsonNode assign = late.takeAssignment();
        assertThat(assign.path("segmentId").asLong()).isEqualTo(second);
        assertThat(assign.path("attempt").asInt()).isEqualTo(2);
        assertThat(details(runId).path("run").path("status").asString()).isEqualTo("RUNNING");
    }

    // --- Stale attempts ------------------------------------------------------------------------------

    @Test
    void theLostWorkerThatComesBackIsToldToStopAndItsLateReportsAreOutdated() throws Exception {
        FakeWorker one = worker();
        FakeWorker two = worker();
        FakeWorker spare = worker();
        FakeWorker stranger = worker();
        long runId = start(2, 120);
        startK6(one);
        long second = startK6(two);
        lose(two);
        watchdog.check(Instant.now());
        spare.takeAssignment();
        assertThat(stranger.idle()).isEmpty();

        // It still runs k6 for attempt 1 and reports it: CANCEL, so the target is not loaded twice
        assertThat(two.busy(second)).singleElement().satisfies(command -> {
            assertThat(command.path("type").asString()).isEqualTo("CANCEL");
            assertThat(command.path("segmentId").asLong()).isEqualTo(second);
        });
        long s0 = startedAt(runId).getEpochSecond();
        two.metrics(second, 1, List.of(FakeWorker.second(s0 + 20, 10, 0, 5, 12.0))).andExpect(status().isConflict());
        two.finish(second, 1, 105, null).andExpect(status().isConflict());
        // A worker that never had the segment is still refused as before
        stranger.finish(second, 1, 0, null).andExpect(status().isForbidden());
        stranger.metrics(second, 2, List.of(FakeWorker.second(s0 + 20, 10, 0, 5, 12.0))).andExpect(status().isForbidden());

        JsonNode details = details(runId);
        assertThat(details.path("run").path("status").asString()).isEqualTo("RUNNING");
        assertThat(details.path("segments").get(1).path("workerName").asString()).isEqualTo(spare.name);
        assertThat(details.path("segments").get(1).path("metrics").path("requests").asLong()).isZero();
    }

    // --- Too little time left (D6b) ------------------------------------------------------------------

    @Test
    void withLessThan10SecondsLeftTheSegmentEndsLostAndTheRunCompletesWithoutIt() throws Exception {
        FakeWorker one = worker();
        FakeWorker two = worker();
        FakeWorker spare = worker();
        long runId = start(2, 30);
        long first = startK6(one);
        long second = startK6(two);
        Instant startedAt = startedAt(runId);

        lose(two);
        watchdog.check(startedAt.plusSeconds(21));

        assertThat(spare.idle()).as("not reissued, although a worker is free").isEmpty();
        JsonNode details = details(runId);
        assertThat(details.path("run").path("status").asString()).isEqualTo("RUNNING");
        assertThat(details.path("run").path("reassigned").asBoolean()).isTrue();
        JsonNode lost = details.path("segments").get(1);
        assertThat(lost.path("status").asString()).isEqualTo("LOST");
        assertThat(lost.path("workerName").asString()).isEqualTo(two.name);
        assertThat(lost.path("finishedAt").isNull()).isFalse();
        assertThat(lost.path("previousAttempts")).isEmpty();
        assertThat(audit("run.reassigned", runId)).singleElement().satisfies(entry -> {
            assertThat(entry.path("outcome").asString()).isEqualTo("LOST");
            assertThat(entry.path("secondsLeft").asInt()).isEqualTo(9);
        });

        // It comes back: stop. The other worker finishes: the run completes, flagged
        assertThat(two.busy(second)).extracting(command -> command.path("type").asString()).containsExactly("CANCEL");
        one.finish(first, 1, 0, null).andExpect(status().isNoContent());
        JsonNode run = details(runId).path("run");
        assertThat(run.path("status").asString()).isEqualTo("COMPLETED");
        assertThat(run.path("reassigned").asBoolean()).isTrue();
        assertThat(run.path("failureReason").isNull()).isTrue();
    }

    @Test
    void with10SecondsLeftTheSegmentIsStillReissued() throws Exception {
        FakeWorker one = worker();
        FakeWorker two = worker();
        FakeWorker spare = worker();
        long runId = start(2, 30);
        startK6(one);
        long second = startK6(two);

        lose(two);
        watchdog.check(startedAt(runId).plusSeconds(20));

        assertThat(spare.takeAssignment().path("segmentId").asLong()).isEqualTo(second);
    }

    // --- Limits --------------------------------------------------------------------------------------

    @Test
    void aSegmentIsReissuedAtMostTwiceThenTheRunFails() throws Exception {
        FakeWorker one = worker();
        long runId = start(1, 120);
        long segment = startK6(one);
        FakeWorker a = worker();
        FakeWorker b = worker();
        FakeWorker c = worker();

        lose(one);
        watchdog.check(Instant.now());
        assertThat(a.takeAssignment().path("attempt").asInt()).isEqualTo(2);
        assertThat(a.busy(segment)).isEmpty();

        lose(a);
        watchdog.check(Instant.now());
        assertThat(b.takeAssignment().path("attempt").asInt()).isEqualTo(3);
        assertThat(b.busy(segment)).isEmpty();

        lose(b);
        watchdog.check(Instant.now());

        assertThat(c.idle()).as("a worker is free, but the limit is reached").isEmpty();
        JsonNode details = details(runId);
        assertThat(details.path("run").path("status").asString()).isEqualTo("FAILED");
        assertThat(details.path("run").path("failureReason").asString())
                .isEqualTo("Worker '" + b.name + "' was lost (no heartbeat) while running segment 1 of 1; it was already "
                        + "reissued 2 times, so it is not reissued again");
        assertThat(details.path("segments").get(0).path("previousAttempts"))
                .extracting(attempt -> attempt.path("workerName").asString())
                .containsExactly(one.name, a.name);
        assertThat(audit("run.reassigned", runId)).hasSize(2);
    }

    @Test
    void aQueuedRunWhoseWorkerIsLostBeforeEveryWorkerStartedFails() throws Exception {
        FakeWorker one = worker();
        FakeWorker two = worker();
        worker();
        long runId = start(2, 120);
        startK6(one);
        two.takeAssignment();

        lose(two);
        watchdog.check(Instant.now());

        JsonNode run = details(runId).path("run");
        assertThat(run.path("status").asString()).isEqualTo("FAILED");
        assertThat(run.path("failureReason").asString())
                .isEqualTo("Worker '" + two.name + "' was lost (no heartbeat) while running segment 2 of 2, before every "
                        + "worker had started k6");
        assertThat(run.path("reassigned").asBoolean()).isFalse();
        assertThat(audit("run.failed", runId)).hasSize(1);
    }

    // --- Other ways to lose a worker -----------------------------------------------------------------

    @Test
    void aWorkerThatShutsDownHasItsSegmentReissuedAtOnce() throws Exception {
        FakeWorker one = worker();
        FakeWorker two = worker();
        FakeWorker spare = worker();
        long runId = start(2, 120);
        startK6(one);
        long second = startK6(two);

        two.deregister();
        watchdog.check(Instant.now());

        assertThat(spare.takeAssignment().path("segmentId").asLong()).isEqualTo(second);
        assertThat(details(runId).path("segments").get(1).path("previousAttempts").get(0).path("endedBecause").asString())
                .isEqualTo("OFFLINE");
    }

    @Test
    void aRestartedWorkerThatIsIdleAgainTakesItsOwnSegmentBack() throws Exception {
        FakeWorker one = worker();
        long runId = start(1, 120);
        long segment = startK6(one);
        Instant plannedEnd = startedAt(runId).plusSeconds(120);

        // Restarted: idle, without having reported the end
        List<JsonNode> commands = one.idle();

        assertThat(commands).singleElement().satisfies(command -> {
            assertThat(command.path("type").asString()).isEqualTo("ASSIGN");
            assertThat(command.path("segmentId").asLong()).isEqualTo(segment);
            assertThat(command.path("attempt").asInt()).isEqualTo(2);
            assertThat(durationOf(command)).isLessThanOrEqualTo((int) Duration.between(Instant.now(), plannedEnd).toSeconds() + 1);
        });
        JsonNode details = details(runId);
        assertThat(details.path("run").path("status").asString()).isEqualTo("RUNNING");
        assertThat(details.path("segments").get(0).path("previousAttempts").get(0).path("endedBecause").asString())
                .isEqualTo("RESTARTED");

        assertThat(one.busy(segment)).isEmpty();
        one.finish(segment, 2, 0, null).andExpect(status().isNoContent());
        assertThat(details(runId).path("run").path("status").asString()).isEqualTo("COMPLETED");
    }

    /**
     * DEF-17: the Control Service was away at the run's end and for so long that the worker gave up reporting. Its first
     * heartbeat must not complete the run as if a worker had been lost in the last seconds: results are missing.
     */
    @Test
    void anIdleWorkerLongAfterThePlannedEndFailsTheRunInsteadOfCompletingIt() throws Exception {
        FakeWorker one = worker();
        long runId = start(1, 30);
        startK6(one);
        entityManager.flush();
        jdbc.update("update runs set started_at = started_at - interval '3 minutes' where id = ?", runId);
        entityManager.clear();

        assertThat(one.idle()).isEmpty();

        JsonNode run = details(runId).path("run");
        assertThat(run.path("status").asString()).isEqualTo("FAILED");
        assertThat(run.path("reassigned").asBoolean()).isFalse();
        assertThat(run.path("failureReason").asString()).contains("did not end within 120 s").contains("'" + one.name + "'");
    }

    // --- Both load profiles --------------------------------------------------------------------------

    @Test
    void anArrivalRateSegmentKeepsItsShareOfTheRateAndRunsTheTimeLeft() throws Exception {
        FakeWorker one = worker();
        FakeWorker two = worker();
        FakeWorker spare = worker();
        Map<String, Object> body = body(scenario(), 2);
        body.put("durationSec", 90);
        body.put("profile", Map.of("type", "constant-arrival-rate", "rate", 40, "preAllocatedVus", 10, "maxVus", 20));
        long runId = start(body);
        startK6(one);
        JsonNode original = two.takeAssignment();
        long second = original.path("segmentId").asLong();
        assertThat(two.busy(second)).isEmpty();
        Instant plannedEnd = startedAt(runId).plusSeconds(90);

        lose(two);
        watchdog.check(Instant.now());
        JsonNode reissued = spare.takeAssignment();

        int left = (int) Duration.between(Instant.now(), plannedEnd).toSeconds();
        assertThat(durationOf(original)).isEqualTo(90);
        assertThat(durationOf(reissued)).isBetween(left, left + 2);
        // The same scenario but shorter: the rate is the whole run's, split by the same execution segment
        assertThat(reissued.path("entryScript").asString())
                .isEqualTo(original.path("entryScript").asString().replace("'90s'", "'" + durationOf(reissued) + "s'"));
        assertThat(reissued.path("segment").asString()).isEqualTo(original.path("segment").asString());
        assertThat(reissued.path("sequence").asString()).isEqualTo(original.path("sequence").asString());
        assertThat(reissued.path("k6Args")).as("the same share of the request cap").isEqualTo(original.path("k6Args"));
    }

    // --- helpers -------------------------------------------------------------------------------------

    FakeWorker worker() throws Exception {
        return FakeWorker.register(mvc, json, workerProperties.registrationToken(), "it-reassign-worker-" + System.nanoTime());
    }

    /**
     * The worker's last heartbeat was 16 s ago, so the monitor marks it LOST; returns when it counts as
     * lost (last heartbeat + the 13 s timeout).
     */
    Instant lose(FakeWorker worker) {
        // In whole microseconds like the database, so "exactly 30 s later" is not off by a rounding
        Instant lastHeartbeat = Instant.now().truncatedTo(ChronoUnit.MICROS).minusSeconds(16);
        jdbc.update("update workers set last_heartbeat_at = ? where id = ?", Timestamp.from(lastHeartbeat), worker.id);
        heartbeatMonitor.markLost(Instant.now());
        return lastHeartbeat.plus(workerProperties.heartbeatTimeout());
    }

    long scenario;

    long scenario() {
        if (scenario == 0) {
            long adminId = users.findActiveByLogin(IntegrationTest.ADMIN_LOGIN).orElseThrow().getId();
            scenario = scenarioService.create("it-reassign-scenario-" + System.nanoTime(), null, RunApiTests.SCRIPT, adminId).id();
        }
        return scenario;
    }

    long start(int workers, int durationSec) throws Exception {
        Map<String, Object> body = body(scenario(), workers);
        body.put("durationSec", durationSec);
        return start(body);
    }

    long start(Map<String, Object> body) throws Exception {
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

    JsonNode runListed(long runId) throws Exception {
        String body = mvc.perform(get("/api/v1/runs").param("size", "100").session(developer))
                .andExpect(status().isOk())
                .andReturn()
                .getResponse()
                .getContentAsString();
        return json.readTree(body).path("items").valueStream()
                .filter(item -> item.path("id").asLong() == runId)
                .findFirst()
                .orElseThrow();
    }

    Instant startedAt(long runId) throws Exception {
        return Instant.parse(details(runId).path("run").path("startedAt").asString());
    }

    /** {@code --duration} of the scenario in the entry module of an ASSIGN, in seconds. */
    static int durationOf(JsonNode assign) {
        Matcher matcher = DURATION.matcher(assign.path("entryScript").asString());
        assertThat(matcher.find()).as("duration in " + assign.path("entryScript").asString()).isTrue();
        return Integer.parseInt(matcher.group(1));
    }

    /** The details of the run's audit entries with this action, oldest first. */
    List<JsonNode> audit(String action, long runId) {
        return jdbc.queryForList(
                        "select details::text from audit_log where action = ? and details->>'run' = ? order by id",
                        String.class, action, Long.toString(runId))
                .stream()
                .map(json::readTree)
                .toList();
    }
}
