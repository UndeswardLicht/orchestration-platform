package dev.ltp.worker.runner;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.springframework.test.web.client.ExpectedCount.once;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.content;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.header;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withNoContent;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

import dev.ltp.common.protocol.WorkerProtocol.Assign;
import dev.ltp.common.protocol.WorkerProtocol.Cancel;
import dev.ltp.common.protocol.WorkerProtocol.WorkerStatus;
import dev.ltp.worker.heartbeat.SegmentWork.State;
import dev.ltp.worker.registration.ControlClient;
import dev.ltp.worker.registration.Patience;
import dev.ltp.worker.registration.Registration;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.OptionalInt;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.mock.http.client.MockClientHttpRequest;
import org.springframework.test.web.client.ExpectedCount;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

/**
 * US-03 on the worker side: assigned segments run k6 one at a time, and their end is reported. US-22:
 * k6 that runs past the run's duration plus grace is stopped, and the run fails with the reason. US-04:
 * CANCEL stops k6, and the end is reported once the container is gone. T-06: a request to another host
 * than the run's verified one stops k6, and the end report names that host.
 */
class SegmentExecutorTest {

    static final String CONTROL = "http://control:8080";
    static final Registration REGISTRATION = new Registration(3, "secret-3");
    static final String SCRIPT = "export default function () {}\n";
    static final Assign ASSIGN = new Assign(
            41, 7, 1, "31", "0:1/2", "0,1/2,1", List.of(), Map.of("BASE_URL", "http://demo-target:8090"), "// entry\n", 180, 0, 0);

    MockRestServiceServer control;
    FakeRunner runner;
    SegmentExecutor executor;
    AtomicInteger stateChanges;

    @BeforeEach
    void setUp() {
        RestClient.Builder builder = RestClient.builder().baseUrl(CONTROL);
        control = MockRestServiceServer.bindTo(builder).build();
        runner = new FakeRunner();
        executor = new SegmentExecutor(new ControlClient(builder.build()), runner, Duration.ofSeconds(30),
                SegmentExecutor.METRICS_GRACE, new Patience(Duration.ofMillis(200), Duration.ofMillis(20)));
        stateChanges = new AtomicInteger();
        executor.onStateChange(stateChanges::incrementAndGet);
    }

    @Test
    void runsTheAssignedSegmentReportsBusyWithTheSegmentAndReportsItsEnd() throws Exception {
        expectScript().andRespond(withSuccess(SCRIPT, MediaType.TEXT_PLAIN));
        expectFinish("{\"attempt\": 1, \"exitCode\": 0, \"error\": null}").andRespond(withNoContent());
        assertThat(executor.state()).isEqualTo(State.IDLE);

        executor.handle(List.of(ASSIGN), REGISTRATION);

        await().atMost(Duration.ofSeconds(5)).until(() -> runner.started.size() == 1);
        assertThat(runner.started.getFirst().assign()).isEqualTo(ASSIGN);
        assertThat(runner.started.getFirst().script()).isEqualTo(SCRIPT);
        await().atMost(Duration.ofSeconds(5)).until(() -> executor.state().equals(new State(WorkerStatus.BUSY, 7L)));
        assertThat(stateChanges.get()).isPositive();

        runner.exit(0);

        await().atMost(Duration.ofSeconds(5)).until(() -> executor.state().equals(State.IDLE));
        assertThat(runner.removed).hasSize(1);
        // US-22: k6 may run for the run's duration plus grace, as the Control Service says
        assertThat(runner.waits).containsExactly(Duration.ofSeconds(180));
        control.verify();
    }

    // T-05: the per-second metrics k6 wrote reach the Control Service before the end is reported
    @Test
    void sendsTheMetricsOfK6BeforeReportingTheEnd(@TempDir Path dir) throws Exception {
        Path out = dir.resolve("out.json");
        java.nio.file.Files.writeString(out, """
                {"metric":"http_req_duration","type":"Point","data":{"time":"2026-11-30T10:00:00.100Z","value":12.5,"tags":{}}}
                {"metric":"http_reqs","type":"Point","data":{"time":"2026-11-30T10:00:00.100Z","value":1,"tags":{}}}
                {"metric":"vus","type":"Point","data":{"time":"2026-11-30T10:00:00.200Z","value":3,"tags":{}}}
                """);
        runner.outputFile = out;
        expectScript().andRespond(withSuccess(SCRIPT, MediaType.TEXT_PLAIN));
        long second = java.time.Instant.parse("2026-11-30T10:00:00Z").getEpochSecond();
        control.expect(once(), requestTo(CONTROL + "/internal/v1/segments/7/metrics"))
                .andExpect(method(HttpMethod.POST))
                .andExpect(header(HttpHeaders.AUTHORIZATION, "Bearer secret-3"))
                .andExpect(content().json("{\"attempt\": 1, \"seconds\": [{\"epochSecond\": " + second
                        + ", \"reqs\": 1, \"failed\": 0, \"vus\": 3}]}"))
                .andRespond(withNoContent());
        expectFinish("{\"attempt\": 1, \"exitCode\": 0, \"error\": null}").andRespond(withNoContent());

        executor.handle(List.of(ASSIGN), REGISTRATION);
        await().atMost(Duration.ofSeconds(5)).until(() -> runner.started.size() == 1);
        runner.exit(0);

        await().atMost(Duration.ofSeconds(10)).until(() -> executor.state().equals(State.IDLE));
        control.verify();
    }

    /** DEF-17: a run whose last seconds are missing must not complete and get a verdict from the rest. */
    @ParameterizedTest
    @CsvSource({"0, true", "99, true", "107, false"})
    void secondsThatNeverArriveFailASegmentThatEndedWell(int exitCode, boolean reported, @TempDir Path dir) throws Exception {
        Path out = dir.resolve("out.json");
        java.nio.file.Files.writeString(out, """
                {"metric":"http_reqs","type":"Point","data":{"time":"2026-11-30T10:00:00.100Z","value":1,"tags":{}}}
                {"metric":"http_reqs","type":"Point","data":{"time":"2026-11-30T10:00:01.100Z","value":1,"tags":{}}}
                """);
        runner.outputFile = out;
        expectScript().andRespond(withSuccess(SCRIPT, MediaType.TEXT_PLAIN));
        control.expect(ExpectedCount.manyTimes(), requestTo(CONTROL + "/internal/v1/segments/7/metrics"))
                .andRespond(withStatus(HttpStatus.BAD_GATEWAY));
        String reason = "k6 ran to its end, but 2 seconds of its results did not reach the Control Service";
        control.expect(once(), requestTo(CONTROL + "/internal/v1/segments/7/finish"))
                .andExpect(content().json("{\"attempt\": 1, \"exitCode\": " + exitCode + "}"))
                .andExpect(request -> assertThat(((MockClientHttpRequest) request).getBodyAsString().contains(reason))
                        .as("k6's own failure is the better reason").isEqualTo(reported))
                .andRespond(withNoContent());

        executor.handle(List.of(ASSIGN), REGISTRATION);
        await().atMost(Duration.ofSeconds(5)).until(() -> runner.started.size() == 1);
        runner.exit(exitCode);

        await().atMost(Duration.ofSeconds(10)).until(() -> executor.state().equals(State.IDLE));
        control.verify();
    }

    // US-22: hard stop at duration + grace
    @Test
    void k6ThatRunsPastStopAfterIsStoppedAndReportedWithItsExitCodeAndTheReason() throws Exception {
        expectScript().andRespond(withSuccess(SCRIPT, MediaType.TEXT_PLAIN));
        control.expect(once(), requestTo(CONTROL + "/internal/v1/segments/7/finish"))
                .andExpect(content().json("{\"attempt\": 1, \"exitCode\": 105}"))
                .andExpect(request -> assertThat(((MockClientHttpRequest) request).getBodyAsString())
                        .contains("k6 was still running 180 s after its start (the run's duration plus the grace period) and was stopped"))
                .andRespond(withNoContent());
        runner.overrun = true;
        runner.exitOnStop = 105;

        executor.handle(List.of(ASSIGN), REGISTRATION);

        await().atMost(Duration.ofSeconds(5)).untilAsserted(control::verify);
        await().atMost(Duration.ofSeconds(5)).until(() -> executor.state().equals(State.IDLE));
        assertThat(runner.stopped).hasSize(1);
        assertThat(runner.removed).hasSize(1);
        assertThat(runner.waits).containsExactly(Duration.ofSeconds(180), SegmentExecutor.EXIT_AFTER_STOP);
    }

    @Test
    void k6ThatDoesNotExitAfterTheStopIsReportedAsKilled() {
        expectScript().andRespond(withSuccess(SCRIPT, MediaType.TEXT_PLAIN));
        control.expect(once(), requestTo(CONTROL + "/internal/v1/segments/7/finish"))
                .andExpect(content().json("{\"attempt\": 1, \"exitCode\": 137}"))
                .andExpect(request -> assertThat(((MockClientHttpRequest) request).getBodyAsString()).contains("was stopped"))
                .andRespond(withNoContent());
        runner.overrun = true;

        executor.handle(List.of(ASSIGN), REGISTRATION);

        await().atMost(Duration.ofSeconds(5)).untilAsserted(control::verify);
        await().atMost(Duration.ofSeconds(5)).until(() -> executor.state().equals(State.IDLE));
        assertThat(runner.removed).hasSize(1);
    }

    @Test
    void withoutStopAfterTheWorkersOwnUpperBoundApplies() throws Exception {
        expectScript().andRespond(withSuccess(SCRIPT, MediaType.TEXT_PLAIN));
        expectFinish("{\"attempt\": 1, \"exitCode\": 0}").andRespond(withNoContent());
        Assign unlimited = new Assign(41, 7, 1, "31", "0:1/2", "0,1/2,1", List.of(), Map.of(), "// entry\n", 0, 0, 0);

        executor.handle(List.of(unlimited), REGISTRATION);
        await().atMost(Duration.ofSeconds(5)).until(() -> runner.started.size() == 1);
        runner.exit(0);

        await().atMost(Duration.ofSeconds(5)).until(() -> executor.state().equals(State.IDLE));
        assertThat(runner.waits).containsExactly(Duration.ofSeconds(30));
        control.verify();
    }

    @Test
    void theRepeatedAssignOfTheRunningSegmentIsIgnored() throws Exception {
        expectScript().andRespond(withSuccess(SCRIPT, MediaType.TEXT_PLAIN));
        expectFinish("{\"attempt\": 1, \"exitCode\": 0}").andRespond(withNoContent());

        executor.handle(List.of(ASSIGN), REGISTRATION);
        await().atMost(Duration.ofSeconds(5)).until(() -> runner.started.size() == 1);
        executor.handle(List.of(ASSIGN), REGISTRATION);
        executor.handle(List.of(ASSIGN), REGISTRATION);
        runner.exit(0);

        await().atMost(Duration.ofSeconds(5)).until(() -> executor.state().equals(State.IDLE));
        assertThat(runner.started).hasSize(1);
        control.verify();
    }

    @Test
    void anotherSegmentIsRefusedWhileBusy() throws Exception {
        expectScript().andRespond(withSuccess(SCRIPT, MediaType.TEXT_PLAIN));
        expectFinish("{\"attempt\": 1, \"exitCode\": 0}").andRespond(withNoContent());

        executor.handle(List.of(ASSIGN), REGISTRATION);
        await().atMost(Duration.ofSeconds(5)).until(() -> runner.started.size() == 1);
        Assign other = new Assign(42, 8, 1, "31", "0:1", "0,1", List.of(), Map.of(), null, 180, 0, 0);
        executor.handle(List.of(other), REGISTRATION);
        assertThat(executor.state().activeSegment()).isEqualTo(7L);
        runner.exit(0);

        await().atMost(Duration.ofSeconds(5)).until(() -> executor.state().equals(State.IDLE));
        assertThat(runner.started).extracting(start -> start.assign().segmentId()).containsExactly(7L);
        control.verify();
    }

    @Test
    void aFailingK6ExitCodeIsReportedAsIs() throws Exception {
        expectScript().andRespond(withSuccess(SCRIPT, MediaType.TEXT_PLAIN));
        expectFinish("{\"attempt\": 1, \"exitCode\": 107}").andRespond(withNoContent());

        executor.handle(List.of(ASSIGN), REGISTRATION);
        await().atMost(Duration.ofSeconds(5)).until(() -> runner.started.size() == 1);
        runner.exit(107);

        await().atMost(Duration.ofSeconds(5)).until(() -> executor.state().equals(State.IDLE));
        control.verify();
    }

    // T-15 (R-2): the errors k6 logged go with the end report, whatever the exit code
    @ParameterizedTest
    @ValueSource(ints = {0, 107})
    void theErrorsK6LoggedAreReadBeforeTheContainerIsRemovedAndReported(int exitCode) throws Exception {
        runner.k6Errors = "ReferenceError: settings is not defined";
        expectScript().andRespond(withSuccess(SCRIPT, MediaType.TEXT_PLAIN));
        expectFinish("{\"attempt\": 1, \"exitCode\": " + exitCode + ", \"error\": null, "
                + "\"k6Errors\": \"ReferenceError: settings is not defined\"}").andRespond(withNoContent());

        executor.handle(List.of(ASSIGN), REGISTRATION);
        await().atMost(Duration.ofSeconds(5)).until(() -> runner.started.size() == 1);
        runner.exit(exitCode);

        await().atMost(Duration.ofSeconds(5)).until(() -> executor.state().equals(State.IDLE));
        assertThat(runner.logReadAfterRemove).isFalse();
        control.verify();
    }

    @Test
    void aScriptThatCannotBeLoadedIsReportedAsNotStartedWithTheReason() {
        expectScript().andRespond(withStatus(HttpStatus.FORBIDDEN));
        control.expect(once(), requestTo(CONTROL + "/internal/v1/segments/7/finish"))
                .andExpect(content().json("{\"attempt\": 1, \"exitCode\": -1}"))
                .andExpect(request -> assertThat(((MockClientHttpRequest) request).getBodyAsString())
                        .contains("Cannot load the script: the Control Service refused it (HTTP 403)"))
                .andRespond(withNoContent());

        executor.handle(List.of(ASSIGN), REGISTRATION);

        await().atMost(Duration.ofSeconds(5)).untilAsserted(control::verify);
        assertThat(runner.started).isEmpty();
        await().atMost(Duration.ofSeconds(5)).until(() -> executor.state().equals(State.IDLE));
    }

    @Test
    void k6ThatCannotStartIsReportedAsNotStartedWithTheReason() {
        expectScript().andRespond(withSuccess(SCRIPT, MediaType.TEXT_PLAIN));
        runner.failStart = PlainReasonsTest.DOCKER_SILENT;
        control.expect(once(), requestTo(CONTROL + "/internal/v1/segments/7/finish"))
                .andExpect(content().json("{\"attempt\": 1, \"exitCode\": -1, \"error\": \"Cannot start k6: Docker did not answer this worker. "
                        + PlainReasons.TRY_AGAIN + "\"}"))
                .andRespond(withNoContent());

        executor.handle(List.of(ASSIGN), REGISTRATION);

        await().atMost(Duration.ofSeconds(5)).untilAsserted(control::verify);
        await().atMost(Duration.ofSeconds(5)).until(() -> executor.state().equals(State.IDLE));
    }

    // US-04: the report after CANCEL is the Control Service's confirmation that the container is gone
    @Test
    void cancelStopsTheContainerRemovesItAndThenReportsTheEnd() throws Exception {
        expectScript().andRespond(withSuccess(SCRIPT, MediaType.TEXT_PLAIN));
        expectFinish("{\"attempt\": 1, \"exitCode\": 105, \"error\": null}")
                .andExpect(request -> assertThat(runner.removed).as("removed before the report").hasSize(1))
                .andRespond(withNoContent());

        executor.handle(List.of(ASSIGN), REGISTRATION);
        await().atMost(Duration.ofSeconds(5)).until(() -> executor.state().activeSegment() != null);
        executor.handle(List.of(new Cancel(7)), REGISTRATION);

        await().atMost(Duration.ofSeconds(5)).until(() -> runner.stopped.size() == 1);
        assertThat(runner.graces).containsExactly(Duration.ofSeconds(3));
        // No longer names the segment, but stays busy until the container is gone
        assertThat(executor.state()).isEqualTo(new State(WorkerStatus.BUSY, null));
        runner.exit(105);
        await().atMost(Duration.ofSeconds(5)).until(() -> executor.state().equals(State.IDLE));
        control.verify();
    }

    @Test
    void cancelWhileTheScriptLoadsStartsNoK6AndReportsNotStarted() throws Exception {
        CountDownLatch loading = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        expectScript().andRespond(request -> {
            loading.countDown();
            try {
                release.await(5, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            return withSuccess(SCRIPT, MediaType.TEXT_PLAIN).createResponse(request);
        });
        expectFinish("{\"attempt\": 1, \"exitCode\": -1, \"error\": null}").andRespond(withNoContent());

        executor.handle(List.of(ASSIGN), REGISTRATION);
        assertThat(loading.await(5, TimeUnit.SECONDS)).isTrue();
        executor.handle(List.of(new Cancel(7)), REGISTRATION);
        release.countDown();

        await().atMost(Duration.ofSeconds(5)).until(() -> executor.state().equals(State.IDLE));
        assertThat(runner.started).isEmpty();
        control.verify();
    }

    @Test
    void cancelOfAnotherSegmentChangesNothing() throws Exception {
        expectScript().andRespond(withSuccess(SCRIPT, MediaType.TEXT_PLAIN));
        expectFinish("{\"attempt\": 1, \"exitCode\": 0}").andRespond(withNoContent());

        executor.handle(List.of(ASSIGN), REGISTRATION);
        await().atMost(Duration.ofSeconds(5)).until(() -> executor.state().activeSegment() != null);
        executor.handle(List.of(new Cancel(99)), REGISTRATION);
        runner.exit(0);

        await().atMost(Duration.ofSeconds(5)).until(() -> executor.state().equals(State.IDLE));
        assertThat(runner.stopped).isEmpty();
        control.verify();
    }

    // --- T-06 egress ---------------------------------------------------------------------------------

    static final Assign CHECKED = new Assign(41, 7, 1, "31", "0:1/2", "0,1/2,1", List.of(),
            Map.of("BASE_URL", "http://demo-target:8090"), "// entry\n", 180, 0, 0, "demo-target");

    /** A WebSocket session point: checked for its host, but gives no metrics (no batch to expect). */
    static String wsSession(String url) {
        return "{\"metric\":\"ws_sessions\",\"type\":\"Point\",\"data\":{\"time\":\"2026-12-09T10:00:00.100Z\","
                + "\"value\":1,\"tags\":{\"status\":\"101\",\"url\":\"" + url + "\"}}}\n";
    }

    @Test
    void aRequestToAnotherHostStopsK6AndTheEndReportNamesTheHost(@TempDir Path dir) throws Exception {
        Path out = dir.resolve("out.json");
        java.nio.file.Files.writeString(out, wsSession("ws://demo-target:8090/ws") + wsSession("wss://chat.example.org/ws"));
        runner.outputFile = out;
        runner.exitOnStop = 105;
        expectScript().andRespond(withSuccess(SCRIPT, MediaType.TEXT_PLAIN));
        expectFinish("{\"attempt\": 1, \"exitCode\": 105, \"foreignHost\": \"chat.example.org\", \"error\": \"k6 sent a "
                        + "request to 'chat.example.org', which is not the run's target host 'demo-target'\"}")
                .andRespond(withNoContent());

        executor.handle(List.of(CHECKED), REGISTRATION);

        await().atMost(Duration.ofSeconds(5)).untilAsserted(control::verify);
        await().atMost(Duration.ofSeconds(5)).until(() -> executor.state().equals(State.IDLE));
        assertThat(runner.stopped).as("stopped like on CANCEL").hasSize(1);
        assertThat(runner.graces).containsExactly(SegmentExecutor.STOP_GRACE);
        assertThat(runner.removed).hasSize(1);
    }

    @Test
    void requestsToTheVerifiedHostLetK6RunToItsEnd(@TempDir Path dir) throws Exception {
        Path out = dir.resolve("out.json");
        java.nio.file.Files.writeString(out, wsSession("ws://DEMO-TARGET:8090/ws"));
        runner.outputFile = out;
        expectScript().andRespond(withSuccess(SCRIPT, MediaType.TEXT_PLAIN));
        expectFinish("{\"attempt\": 1, \"exitCode\": 0, \"error\": null, \"foreignHost\": null}").andRespond(withNoContent());

        executor.handle(List.of(CHECKED), REGISTRATION);
        await().atMost(Duration.ofSeconds(5)).until(() -> runner.started.size() == 1);
        Thread.sleep(600); // a few polls of the output
        runner.exit(0);

        await().atMost(Duration.ofSeconds(5)).until(() -> executor.state().equals(State.IDLE));
        control.verify();
        assertThat(runner.stopped).isEmpty();
    }

    @Test
    void aRequestToAnotherHostInK6sLastLinesIsStillReported(@TempDir Path dir) throws Exception {
        Path out = dir.resolve("out.json");
        runner.outputFile = out;
        expectScript().andRespond(withSuccess(SCRIPT, MediaType.TEXT_PLAIN));
        expectFinish("{\"attempt\": 1, \"exitCode\": 0, \"foreignHost\": \"api.example.org\"}").andRespond(withNoContent());

        executor.handle(List.of(CHECKED), REGISTRATION);
        await().atMost(Duration.ofSeconds(5)).until(() -> runner.started.size() == 1);
        // k6 writes the request and exits right away (e.g. in teardown)
        java.nio.file.Files.writeString(out, wsSession("https://api.example.org/"));
        runner.exit(0);

        await().atMost(Duration.ofSeconds(5)).until(() -> executor.state().equals(State.IDLE));
        control.verify();
    }

    @Test
    void anAssignmentWithoutAnAllowedHostChecksNothing(@TempDir Path dir) throws Exception {
        Path out = dir.resolve("out.json");
        java.nio.file.Files.writeString(out, wsSession("ws://chat.example.org/ws"));
        runner.outputFile = out;
        expectScript().andRespond(withSuccess(SCRIPT, MediaType.TEXT_PLAIN));
        expectFinish("{\"attempt\": 1, \"exitCode\": 0, \"error\": null, \"foreignHost\": null}").andRespond(withNoContent());

        executor.handle(List.of(ASSIGN), REGISTRATION);
        await().atMost(Duration.ofSeconds(5)).until(() -> runner.started.size() == 1);
        Thread.sleep(600);
        runner.exit(0);

        await().atMost(Duration.ofSeconds(5)).until(() -> executor.state().equals(State.IDLE));
        control.verify();
        assertThat(runner.stopped).isEmpty();
    }

    private org.springframework.test.web.client.ResponseActions expectScript() {
        return control.expect(once(), requestTo(CONTROL + "/internal/v1/scenario-versions/31/script"))
                .andExpect(method(HttpMethod.GET))
                .andExpect(header(HttpHeaders.AUTHORIZATION, "Bearer secret-3"));
    }

    private org.springframework.test.web.client.ResponseActions expectFinish(String json) {
        return control.expect(once(), requestTo(CONTROL + "/internal/v1/segments/7/finish"))
                .andExpect(method(HttpMethod.POST))
                .andExpect(header(HttpHeaders.AUTHORIZATION, "Bearer secret-3"))
                .andExpect(content().json(json));
    }

    /** Records what the executor asks for; k6 "exits" when the test says so. */
    static class FakeRunner implements SegmentRunner {

        record Start(Assign assign, String script) {}

        final List<Start> started = new CopyOnWriteArrayList<>();
        final List<K6Segment> stopped = new CopyOnWriteArrayList<>();
        final List<Duration> graces = new CopyOnWriteArrayList<>();
        final List<K6Segment> removed = new CopyOnWriteArrayList<>();
        final List<Duration> waits = new CopyOnWriteArrayList<>();
        final CountDownLatch exited = new CountDownLatch(1);
        volatile int exitCode;
        volatile RuntimeException failStart;
        /** k6 is still running at every timeout, as if it hung; answers at once instead of waiting. */
        volatile boolean overrun;
        /** If set, stopping k6 makes it exit with this code. */
        volatile Integer exitOnStop;
        /** Where "k6" writes its JSON output; by default a file that never exists. */
        volatile Path outputFile = Path.of("run", "out.json");
        /** What "k6" logged as errors. */
        volatile String k6Errors;
        volatile boolean logReadAfterRemove;
        /** The logging context (correlation ID, run, segment, worker) the last start ran in. */
        volatile Map<String, String> contextAtStart;

        void exit(int code) {
            exitCode = code;
            exited.countDown();
        }

        @Override
        public void prepare() {}

        @Override
        public K6Segment start(Assign assign, String script) {
            if (failStart != null) {
                throw failStart;
            }
            contextAtStart = org.slf4j.MDC.getCopyOfContextMap();
            started.add(new Start(assign, script));
            return new K6Segment(assign.runId(), assign.segmentId(), assign.attempt(), "container-" + assign.segmentId(),
                    Path.of("run"), outputFile);
        }

        @Override
        public OptionalInt awaitExit(K6Segment segment, Duration timeout) throws InterruptedException {
            waits.add(timeout);
            if (overrun && exited.getCount() > 0) {
                return OptionalInt.empty();
            }
            if (!exited.await(timeout.toMillis(), TimeUnit.MILLISECONDS)) {
                return OptionalInt.empty();
            }
            return OptionalInt.of(exitCode);
        }

        @Override
        public void stop(K6Segment segment, Duration grace) {
            stopped.add(segment);
            graces.add(grace);
            if (exitOnStop != null) {
                exit(exitOnStop);
            }
        }

        @Override
        public String errorLines(K6Segment segment) {
            logReadAfterRemove = !removed.isEmpty();
            return k6Errors;
        }

        @Override
        public void remove(K6Segment segment) {
            removed.add(segment);
        }
    }
}
