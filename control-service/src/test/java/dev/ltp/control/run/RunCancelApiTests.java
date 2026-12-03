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
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import dev.ltp.control.IntegrationTest;
import dev.ltp.control.auth.Role;
import dev.ltp.control.auth.UserRepository;
import dev.ltp.control.auth.UserService;
import dev.ltp.control.scenario.ScenarioService;
import dev.ltp.control.worker.HeartbeatMonitor;
import dev.ltp.control.worker.WorkerProperties;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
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
 * US-04: cancel a run. The run is CANCELLING at once; its workers get CANCEL with their next heartbeat,
 * stop k6 and confirm by reporting the end (or by being idle again); then the run is CANCELLED. Workers
 * that do not confirm within 10 s are named on the run. Workers are played through the real worker
 * protocol ({@link FakeWorker}); the real container stop is {@code K6ContainerRunnerTest} on the worker
 * side.
 *
 * <p>Transactional like {@link RunApiTests}: only the test's own workers are free, and the watchdog is
 * called with a chosen time.
 */
@IntegrationTest
@Transactional
class RunCancelApiTests {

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
    HeartbeatMonitor heartbeatMonitor;

    @Autowired
    RunWatchdog watchdog;

    MockHttpSession developer;
    String developerLogin;

    @BeforeEach
    void onlyTheTestsOwnWorkersAreFree() throws Exception {
        jdbc.update("update workers set status = 'OFFLINE'");
        developerLogin = newUser(Role.DEVELOPER);
        developer = login(mvc, developerLogin, PASSWORD);
    }

    // --- Acceptance criterion ------------------------------------------------------------------------

    @Test
    void aRunningRunIsCancellingAtOnceAndCancelledWhenEveryWorkerHasStoppedK6() throws Exception {
        FakeWorker one = worker();
        FakeWorker two = worker();
        long runId = start(2);
        long first = startK6(one);
        long second = startK6(two);

        cancel(developer, runId)
                .andExpect(status().isAccepted())
                .andExpect(jsonPath("$.id").value(runId))
                .andExpect(jsonPath("$.status").value("CANCELLING"))
                .andExpect(jsonPath("$.cancelledBy").value(developerLogin))
                .andExpect(jsonPath("$.cancelRequestedAt").isNotEmpty())
                .andExpect(jsonPath("$.finishedAt").isEmpty());

        // The next heartbeat of each worker carries CANCEL for its segment
        assertThat(one.busy(first)).singleElement().satisfies(command -> {
            assertThat(command.path("type").asString()).isEqualTo("CANCEL");
            assertThat(command.path("segmentId").asLong()).isEqualTo(first);
        });
        // The last seconds are still accepted while the worker stops k6
        one.metrics(first, 1, List.of(FakeWorker.second(Instant.now().getEpochSecond() - 1, 10, 0, 5, 12.5)))
                .andExpect(status().isNoContent());
        // k6 stopped from outside exits 105, which would fail a run; a cancelled one is just CANCELLED
        one.finish(first, 1, 105, null).andExpect(status().isNoContent());
        assertThat(run(runId).path("status").asString()).as("worker two has not confirmed yet").isEqualTo("CANCELLING");

        assertThat(two.busy(second)).extracting(command -> command.path("type").asString()).containsExactly("CANCEL");
        two.finish(second, 1, 105, null).andExpect(status().isNoContent());

        JsonNode details = details(runId);
        JsonNode run = details.path("run");
        assertThat(run.path("status").asString()).isEqualTo("CANCELLED");
        assertThat(run.path("finishedAt").isNull()).isFalse();
        assertThat(run.path("failureReason").isNull()).as("every worker confirmed").isTrue();
        assertThat(details.path("segments").valueStream().map(segment -> segment.path("status").asString()))
                .containsOnly("CANCELLED");
        assertThat(details.path("segments").valueStream().map(segment -> segment.path("exitCode").asInt()))
                .containsOnly(105);

        // Both workers are free again: no more commands, and a new run can use them
        assertThat(one.idle()).isEmpty();
        assertThat(two.idle()).isEmpty();
        start(2);
    }

    @Test
    void theWorkersOfACancellingRunStayBusyUntilTheyConfirm() throws Exception {
        FakeWorker one = worker();
        long runId = start(1);
        long segment = startK6(one);

        cancel(developer, runId).andExpect(status().isAccepted());

        startRaw(1).andExpect(status().isConflict());
        one.finish(segment, 1, 105, null).andExpect(status().isNoContent());
        assertThat(one.idle()).isEmpty();
        startRaw(1).andExpect(status().isAccepted());
    }

    // --- Before k6 runs ------------------------------------------------------------------------------

    @Test
    void aQueuedRunWhoseWorkerHasNotTakenItsSegmentIsCancelledWithItsNextIdleHeartbeat() throws Exception {
        FakeWorker one = worker();
        FakeWorker two = worker();
        long runId = start(2);
        long first = startK6(one);

        cancel(developer, runId).andExpect(status().isAccepted()).andExpect(jsonPath("$.status").value("CANCELLING"));

        assertThat(two.idle()).as("no ASSIGN for a cancelled run").isEmpty();
        assertThat(one.busy(first)).extracting(command -> command.path("type").asString()).containsExactly("CANCEL");
        one.finish(first, 1, 105, null).andExpect(status().isNoContent());

        JsonNode run = run(runId);
        assertThat(run.path("status").asString()).isEqualTo("CANCELLED");
        assertThat(run.path("startedAt").isNull()).as("never had every worker running").isTrue();
    }

    @Test
    void aWorkerThatIsStillLoadingTheScriptGetsCancelAndConfirmsWithoutStartingK6() throws Exception {
        FakeWorker one = worker();
        long runId = start(1);
        long segment = one.takeAssignment().path("segmentId").asLong();

        cancel(developer, runId).andExpect(status().isAccepted());

        // Busy, but k6 does not run yet
        assertThat(one.busy(null)).singleElement().satisfies(command -> {
            assertThat(command.path("type").asString()).isEqualTo("CANCEL");
            assertThat(command.path("segmentId").asLong()).isEqualTo(segment);
        });
        one.finish(segment, 1, RunSegment.NOT_STARTED, null).andExpect(status().isNoContent());

        assertThat(run(runId).path("status").asString()).isEqualTo("CANCELLED");
    }

    @Test
    void aWorkerThatIsIdleAgainHasStoppedK6EvenIfItsReportWasLost() throws Exception {
        FakeWorker one = worker();
        long runId = start(1);
        startK6(one);
        cancel(developer, runId).andExpect(status().isAccepted());

        assertThat(one.idle()).isEmpty();

        JsonNode run = run(runId);
        assertThat(run.path("status").asString()).as("cancelled, not failed").isEqualTo("CANCELLED");
        assertThat(run.path("failureReason").isNull()).isTrue();
    }

    // --- Workers that do not confirm -----------------------------------------------------------------

    @Test
    void workersThatDoNotConfirmWithin10SecondsAreNamedAndTheRunIsCancelledAnyway() throws Exception {
        FakeWorker one = worker();
        FakeWorker hung = worker();
        FakeWorker lost = worker();
        long runId = start(3);
        long first = startK6(one);
        long hungSegment = startK6(hung);
        startK6(lost);
        Instant cancelledAt = Instant.now();
        cancel(developer, runId).andExpect(status().isAccepted());
        one.finish(first, 1, 105, null).andExpect(status().isNoContent());

        // Only this worker went silent; the monitor marks it LOST
        jdbc.update("update workers set last_heartbeat_at = now() - interval '1 minute' where id = ?", lost.id);
        heartbeatMonitor.markLost(Instant.now());
        watchdog.check(cancelledAt.plusSeconds(9));
        assertThat(run(runId).path("status").asString())
                .as("a lost worker does not fail a CANCELLING run")
                .isEqualTo("CANCELLING");

        watchdog.check(cancelledAt.plusSeconds(11));

        JsonNode run = run(runId);
        assertThat(run.path("status").asString()).isEqualTo("CANCELLED");
        assertThat(run.path("failureReason").asString())
                .startsWith("Not confirmed within 10 s that k6 stopped on workers ")
                .contains("'" + hung.name + "', '" + lost.name + "' (lost).")
                .doesNotContain(one.name);

        // A worker that comes back is told to stop; its late report changes nothing
        assertThat(hung.busy(hungSegment)).extracting(command -> command.path("type").asString()).containsExactly("CANCEL");
        hung.finish(hungSegment, 1, 105, null).andExpect(status().isNoContent());
        assertThat(run(runId).path("status").asString()).isEqualTo("CANCELLED");
    }

    // --- Who and when --------------------------------------------------------------------------------

    @Test
    void anyDeveloperOrAdminMayCancelAnyRunAndTheAuditLogSaysWho() throws Exception {
        FakeWorker one = worker();
        FakeWorker two = worker();
        long first = start(1);
        startK6(one);
        long second = start(1);
        startK6(two);
        String colleague = newUser(Role.DEVELOPER);
        String admin = newUser(Role.ADMIN);

        cancel(login(mvc, colleague, PASSWORD), first)
                .andExpect(status().isAccepted())
                .andExpect(jsonPath("$.startedBy").value(developerLogin))
                .andExpect(jsonPath("$.cancelledBy").value(colleague));
        cancel(login(mvc, admin, PASSWORD), second)
                .andExpect(status().isAccepted())
                .andExpect(jsonPath("$.cancelledBy").value(admin));

        Map<String, Object> entry = jdbc.queryForMap(
                "select actor_kind, actor, details::text as details from audit_log"
                        + " where action = 'run.cancelled' and details->>'run' = ?",
                Long.toString(first));
        assertThat(entry.get("actor_kind")).isEqualTo("USER");
        assertThat(entry.get("actor")).isEqualTo(colleague);
        assertThat(json.readTree((String) entry.get("details")))
                .isEqualTo(json.readTree("{\"run\": " + first + ", \"status\": \"RUNNING\", \"host\": \"demo-target\"}"));
    }

    @Test
    void viewersCannotCancelAndNothingChanges() throws Exception {
        FakeWorker one = worker();
        long runId = start(1);
        long segment = startK6(one);
        MockHttpSession viewer = login(mvc, newUser(Role.VIEWER), PASSWORD);

        cancel(viewer, runId).andExpect(status().isForbidden());

        assertThat(run(runId).path("status").asString()).isEqualTo("RUNNING");
        assertThat(one.busy(segment)).as("no CANCEL").isEmpty();
        assertThat(auditEntries(runId)).isZero();
    }

    @Test
    void cancellingAgainChangesNothingAndAnEndedRunCannotBeCancelled() throws Exception {
        FakeWorker one = worker();
        long runId = start(1);
        long segment = startK6(one);

        String firstAt = json.readTree(cancel(developer, runId)
                        .andExpect(status().isAccepted())
                        .andReturn()
                        .getResponse()
                        .getContentAsString())
                .path("cancelRequestedAt")
                .asString();
        cancel(login(mvc, newUser(Role.ADMIN), PASSWORD), runId)
                .andExpect(status().isAccepted())
                .andExpect(jsonPath("$.status").value("CANCELLING"))
                .andExpect(jsonPath("$.cancelledBy").value(developerLogin))
                .andExpect(jsonPath("$.cancelRequestedAt").value(firstAt));
        assertThat(auditEntries(runId)).as("one cancel, one entry").isOne();

        one.finish(segment, 1, 105, null).andExpect(status().isNoContent());
        cancel(developer, runId)
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.detail").value(
                        "Run " + runId + " has already ended (CANCELLED); only a QUEUED or RUNNING run can be cancelled."));
    }

    @Test
    void aCompletedRunCannotBeCancelledAndAnUnknownRunIsNotFound() throws Exception {
        FakeWorker one = worker();
        long runId = start(1);
        long segment = startK6(one);
        one.finish(segment, 1, 0, null).andExpect(status().isNoContent());

        cancel(developer, runId)
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.detail").value(
                        "Run " + runId + " has already ended (COMPLETED); only a QUEUED or RUNNING run can be cancelled."));
        cancel(developer, Long.MAX_VALUE).andExpect(status().isNotFound());
        assertThat(run(runId).path("status").asString()).isEqualTo("COMPLETED");
    }

    @Test
    void theRunListCanBeFilteredByTheCancelStatuses() throws Exception {
        FakeWorker one = worker();
        FakeWorker two = worker();
        long cancelling = start(1);
        startK6(one);
        long cancelled = start(1);
        long segment = startK6(two);
        cancel(developer, cancelling).andExpect(status().isAccepted());
        cancel(developer, cancelled).andExpect(status().isAccepted());
        two.finish(segment, 1, 105, null).andExpect(status().isNoContent());

        assertThat(ids("CANCELLING")).contains(cancelling).doesNotContain(cancelled);
        assertThat(ids("CANCELLED")).contains(cancelled).doesNotContain(cancelling);
    }

    // --- helpers -------------------------------------------------------------------------------------

    String newUser(Role role) {
        String login = TEST_LOGIN_PREFIX + role.name().toLowerCase() + "-" + System.nanoTime();
        userService.create(login, null, PASSWORD, role);
        return login;
    }

    FakeWorker worker() throws Exception {
        return FakeWorker.register(mvc, json, workerProperties.registrationToken(), "it-cancel-worker-" + System.nanoTime());
    }

    long scenario;

    ResultActions startRaw(int workers) throws Exception {
        if (scenario == 0) {
            long adminId = users.findActiveByLogin(IntegrationTest.ADMIN_LOGIN).orElseThrow().getId();
            scenario = scenarioService.create("it-cancel-scenario-" + System.nanoTime(), null, RunApiTests.SCRIPT, adminId).id();
        }
        return mvc.perform(post("/api/v1/runs")
                .session(developer)
                .with(browserCsrf())
                .contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsString(body(scenario, workers))));
    }

    long start(int workers) throws Exception {
        String body = startRaw(workers).andExpect(status().isAccepted()).andReturn().getResponse().getContentAsString();
        return json.readTree(body).path("runId").asLong();
    }

    ResultActions cancel(MockHttpSession session, long runId) throws Exception {
        return mvc.perform(post("/api/v1/runs/" + runId + "/cancel").session(session).with(browserCsrf()));
    }

    JsonNode details(long runId) throws Exception {
        return json.readTree(mvc.perform(get("/api/v1/runs/" + runId).session(developer))
                .andExpect(status().isOk())
                .andReturn()
                .getResponse()
                .getContentAsString());
    }

    JsonNode run(long runId) throws Exception {
        return details(runId).path("run");
    }

    List<Long> ids(String status) throws Exception {
        String body = mvc.perform(get("/api/v1/runs").param("status", status).param("size", "100").session(developer))
                .andExpect(status().isOk())
                .andReturn()
                .getResponse()
                .getContentAsString();
        return json.readTree(body).path("items").valueStream().map(item -> item.path("id").asLong()).toList();
    }

    long auditEntries(long runId) {
        return jdbc.queryForObject(
                "select count(*) from audit_log where action = 'run.cancelled' and details->>'run' = ?",
                Long.class, Long.toString(runId));
    }
}
