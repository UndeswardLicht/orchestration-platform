package dev.ltp.worker.runner;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.content;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withNoContent;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

import com.github.dockerjava.api.DockerClient;
import com.github.dockerjava.api.async.ResultCallback;
import com.github.dockerjava.api.command.InspectContainerResponse;
import com.github.dockerjava.api.exception.NotFoundException;
import com.github.dockerjava.api.model.Capability;
import com.github.dockerjava.api.model.Container;
import com.github.dockerjava.api.model.Frame;
import com.github.dockerjava.api.model.HostConfig;
import com.tdunning.math.stats.TDigest;
import dev.ltp.common.digest.DigestCodec;
import dev.ltp.common.protocol.WorkerProtocol.Assign;
import dev.ltp.common.protocol.WorkerProtocol.SecondMetrics;
import dev.ltp.worker.config.DockerConfig;
import dev.ltp.worker.heartbeat.SegmentWork;
import dev.ltp.worker.registration.ControlClient;
import dev.ltp.worker.registration.Registration;
import dev.ltp.worker.tailer.K6JsonTailer;
import dev.ltp.worker.tailer.K6Sample;
import dev.ltp.worker.tailer.SecondAggregator;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

/**
 * SPIKE-1 / US-08: k6 v2 in a limited container on segment {@code 0:1/2}, JSON output on the shared
 * mount, per-second t-digests built while k6 runs; the limits of the assignment, removal after the run,
 * and the sweeps of leftover containers. Needs Docker (ADR-0004).
 */
class K6ContainerRunnerTest {

    /** The pinned image from the parent POM ({@code k6.image}, risk R8), passed in by Surefire. */
    static final String K6_IMAGE =
            Objects.requireNonNull(System.getProperty("ltp.k6.image"), "run through Maven: -Dltp.k6.image is set by Surefire");
    static final String TARGET_IMAGE = "caddy:2.11.9-alpine";
    static final Duration GRACE = Duration.ofSeconds(1);

    static DockerClient docker;
    static String network;
    static String targetName;
    static String targetId;

    @TempDir
    Path io;

    @BeforeAll
    static void startTarget() throws Exception {
        docker = DockerConfig.createClient();
        String suffix = UUID.randomUUID().toString().substring(0, 8);
        network = docker.createNetworkCmd().withName("ltp-test-" + suffix).withDriver("bridge").exec().getId();
        targetName = "ltp-test-target-" + suffix;
        pullIfMissing(TARGET_IMAGE);
        targetId =
                docker.createContainerCmd(TARGET_IMAGE)
                        .withName(targetName)
                        .withCmd("caddy", "respond", "--listen", ":8080", "ok")
                        .withHostConfig(HostConfig.newHostConfig().withNetworkMode(network))
                        .exec()
                        .getId();
        docker.startContainerCmd(targetId).exec();
        await().atMost(Duration.ofSeconds(30)).until(K6ContainerRunnerTest::targetAnswers);
    }

    @AfterAll
    static void stopTarget() throws IOException {
        if (targetId != null) {
            docker.removeContainerCmd(targetId).withForce(true).exec();
        }
        if (network != null) {
            docker.removeNetworkCmd(network).exec();
        }
        docker.close();
    }

    @Test
    void runsSegmentInLimitedContainerAndBuildsPerSecondDigests() throws Exception {
        K6ContainerRunner runner = runner();
        // The script asks for 10 VUs for 1 min; Control's CLI flags must win (k6 v2 override check)
        String script =
                """
                import http from 'k6/http';
                export const options = { vus: 10, duration: '1m' };
                export default function () { http.get(`${__ENV.BASE_URL}/`); }
                """;
        Assign assign =
                new Assign(
                        1, 1, 1, "v1", "0:1/2", "0,1/2,1", // 400 RPS: a realistic per-worker rate (NFR-06 allows 1 000 for the whole cluster)
                        List.of("--vus", "4", "--duration", "6s", "--rps", "400"),
                        Map.of("BASE_URL", "http://" + targetName + ":8080"), null, 0, 0, 0);

        Instant runStart = Instant.now();
        K6Segment segment = runner.start(assign, script);
        try {
            assertIsolated(docker.inspectContainerCmd(segment.containerId()).exec(), segment);

            K6JsonTailer tailer = new K6JsonTailer(segment.outputFile());
            SecondAggregator aggregator = new SecondAggregator();
            List<SecondMetrics> seconds = new ArrayList<>();
            List<Long> lagMillis = new ArrayList<>();
            List<Instant> emittedAt = new ArrayList<>();
            while (runner.isRunning(segment)) {
                collect(tailer, aggregator, lagMillis);
                List<SecondMetrics> done = aggregator.drainCompleted(GRACE);
                done.forEach(s -> emittedAt.add(Instant.now()));
                seconds.addAll(done);
                TimeUnit.MILLISECONDS.sleep(200);
            }
            int exitCode = runner.awaitExit(segment, Duration.ofSeconds(30)).orElseThrow();
            collect(tailer, aggregator, lagMillis);
            seconds.addAll(aggregator.drainAll());

            assertThat(exitCode).isZero();
            assertThat(tailer.malformedLines()).isZero();
            assertThat(aggregator.lateSamples()).isZero();
            // Segment 0:1/2 of --vus 4 → 2 VUs (US-05); --duration 6s overrides the script's 1m
            assertThat(seconds.stream().mapToInt(SecondMetrics::vus).max().orElse(0)).isEqualTo(2);
            assertThat(seconds).hasSizeBetween(6, 9);
            assertThat(seconds.getFirst().epochSecond()).as("UTC seconds from k6's timestamps").isGreaterThanOrEqualTo(runStart.getEpochSecond() - 1);

            RawSeconds raw = RawSeconds.read(segment.outputFile(), runStart);
            assertThat(seconds.stream().mapToLong(SecondMetrics::reqs).sum()).isEqualTo(raw.requests());
            assertThat(seconds.stream().mapToLong(SecondMetrics::failed).sum()).isZero();

            int compared = 0;
            List<TDigest> digests = new ArrayList<>();
            List<double[]> reported = new ArrayList<>();
            for (SecondMetrics second : seconds) {
                double[] values = raw.durations(second.epochSecond());
                TDigest digest = DigestCodec.fromBase64(second.digest());
                assertThat(digest.size()).isEqualTo(values.length);
                digests.add(digest);
                reported.add(values);
                if (values.length >= 200) {
                    assertThat(digest.quantile(0.95))
                            .as("p95 of second %d (%d samples)", second.epochSecond(), values.length)
                            .isBetween(exactQuantile(values, 0.94) * 0.95, exactQuantile(values, 0.96) * 1.05);
                    compared++;
                }
            }
            assertThat(compared).as("seconds with enough samples to compare").isGreaterThanOrEqualTo(3);

            // NFR-03: the run's p95 from the merged per-second digests (never averaged) is within 5 % of the
            // exact p95 of all raw samples. Deterministic version with synthetic data: ClusterMathTest.
            double[] all = reported.stream().flatMapToDouble(Arrays::stream).toArray();
            TDigest run = DigestCodec.merge(digests);
            assertThat(run.size()).isEqualTo(all.length);
            assertThat(run.quantile(0.95))
                    .as("p95 of the whole run (%d samples)", all.length)
                    .isCloseTo(exactQuantile(all, 0.95), org.assertj.core.data.Percentage.withPercentage(5));

            assertThat(aggregator.maxDisorder()).as("k6 writes samples roughly in time order").isLessThan(GRACE);
            report(seconds, lagMillis, raw, segment, aggregator, emittedAt, runStart);
        } finally {
            runner.remove(segment);
        }

        assertThatThrownBy(() -> docker.inspectContainerCmd(segment.containerId()).exec())
                .isInstanceOf(NotFoundException.class);
        assertThat(segment.dir()).doesNotExist();
        assertThat(segment.dir().getParent()).as("the run directory, once empty").doesNotExist();
    }

    @Test
    void stopEndsALongRunWithinTenSeconds() throws Exception {
        K6ContainerRunner runner = runner();
        String script =
                """
                import http from 'k6/http';
                export default function () { http.get(`${__ENV.BASE_URL}/`); }
                """;
        Assign assign =
                new Assign(
                        2, 5, 1, "v1", "0:1", "0,1", List.of("--vus", "1", "--duration", "5m"),
                        Map.of("BASE_URL", "http://" + targetName + ":8080"), null, 0, 0, 0);
        K6Segment segment = runner.start(assign, script);
        try {
            await().atMost(Duration.ofSeconds(30)).until(() -> Files.exists(segment.outputFile()) && Files.size(segment.outputFile()) > 0);

            Instant stopAt = Instant.now();
            runner.stop(segment, Duration.ofSeconds(3));
            int exitCode = runner.awaitExit(segment, Duration.ofSeconds(10)).orElseThrow();
            Duration took = Duration.between(stopAt, Instant.now());

            // US-04: all containers stop within 10 s
            assertThat(took).isLessThan(Duration.ofSeconds(10));
            System.out.printf("[SPIKE-1] stop: k6 exited with code %d after %d ms%n", exitCode, took.toMillis());
        } finally {
            runner.remove(segment);
        }
    }

    /**
     * DEF-12 (ES-02, probe E10): a script that imports a {@code k6/x/...} extension. Without the fix, k6 asked
     * Grafana's build service for a custom binary and failed only on the read-only root file system. Now k6
     * stops at once with "unknown modules" and never starts extension resolution, so it makes no network call.
     */
    @Test
    void aScriptImportingAnExtensionStopsWithUnknownModulesAndK6ResolvesNothingOnline() throws Exception {
        K6ContainerRunner runner = runner();
        String script =
                """
                import redis from 'k6/x/redis';
                export default function () {}
                """;
        Assign assign = new Assign(3, 9, 1, "v1", "0:1", "0,1", List.of("--vus", "1", "--duration", "5s"), Map.of(), null, 0, 0, 0);
        K6Segment segment = runner.start(assign, script);
        try {
            int exitCode = runner.awaitExit(segment, Duration.ofSeconds(30)).orElseThrow();
            String log = containerLog(segment.containerId());

            assertThat(exitCode).isNotZero();
            assertThat(log).contains("unknown modules").contains("k6/x/redis");
            assertThat(log).doesNotContain("Automatic extension resolution is enabled", "provision", "Artifact resolved");
        } finally {
            runner.remove(segment);
        }
    }

    /**
     * T-15 (R-2): the line and message of a script error, read from the real k6: an error while the script loads
     * (exit code 107), and one in every iteration, after which k6 still ends normally.
     */
    @Test
    void theErrorLinesNameTheScriptLineAndMessage() throws Exception {
        assertThat(errorsOf(20, "const url = settings.url;\nexport default function () {}", 107))
                .contains("ReferenceError: settings is not defined").contains("script.js:1:")
                .doesNotContain("k6-io", "level=");
        assertThat(errorsOf(21, "export default function () {\n  console.error('s3cret');\n  throw new Error('no stock');\n}", 0))
                .contains("Error: no stock").contains("script.js:3:")
                .doesNotContain("s3cret", "k6-io")
                .containsOnlyOnce("no stock");
        assertThat(errorsOf(22, "export default function () { console.log('fine') }", 0)).isNull();
    }

    private String errorsOf(long segmentId, String script, int expectedExitCode) throws Exception {
        K6ContainerRunner runner = runner();
        Assign assign = new Assign(4, segmentId, 1, "v1", "0:1", "0,1", List.of("--vus", "1", "--iterations", "3"),
                Map.of(), null, 0, 0, 0);
        K6Segment segment = runner.start(assign, script);
        try {
            assertThat(runner.awaitExit(segment, Duration.ofSeconds(30))).hasValue(expectedExitCode);
            return runner.errorLines(segment);
        } finally {
            runner.remove(segment);
            assertThat(runner.errorLines(segment)).as("a removed container has no log, which is no failure").isNull();
        }
    }

    /**
     * US-08 AC: given a segment is assigned to a worker, when the worker starts k6, then the container has
     * the configured CPU/RAM limits and is removed after the run. The limits come with the assignment
     * (the administrator's setting), not from the worker's own defaults (1 CPU, 512 MB).
     */
    @Test
    void anAssignedSegmentRunsWithTheLimitsOfTheAssignmentAndItsContainerIsRemovedAfterTheRun() throws Exception {
        RestClient.Builder builder = RestClient.builder().baseUrl("http://control:8080");
        MockRestServiceServer control = MockRestServiceServer.bindTo(builder).ignoreExpectOrder(true).build();
        control.expect(requestTo("http://control:8080/internal/v1/scenario-versions/31/script"))
                .andRespond(withSuccess(SLEEPY_SCRIPT, MediaType.TEXT_PLAIN));
        // T-05: the per-second metrics, not looked at here
        control.expect(org.springframework.test.web.client.ExpectedCount.manyTimes(),
                        requestTo("http://control:8080/internal/v1/segments/7/metrics"))
                .andRespond(withNoContent());
        control.expect(requestTo("http://control:8080/internal/v1/segments/7/finish"))
                .andExpect(content().json("{\"attempt\": 1, \"exitCode\": 0, \"error\": null}"))
                .andRespond(withNoContent());
        K6ContainerRunner runner = runner("worker-ac");
        SegmentExecutor executor = new SegmentExecutor(new ControlClient(builder.build()), runner);
        Assign assign = new Assign(
                41, 7, 1, "31", "0:1", "0,1", List.of("--vus", "1", "--duration", "3s"),
                Map.of("BASE_URL", "http://" + targetName + ":8080"), null, 60, 0.5, 256);

        long before = Instant.now().getEpochSecond();
        executor.handle(List.of(assign), new Registration(3, "secret-3"));
        Container running = await().atMost(Duration.ofSeconds(30)).until(() -> containerOf(41, 7), java.util.Optional::isPresent).orElseThrow();

        InspectContainerResponse inspected = docker.inspectContainerCmd(running.getId()).exec();
        HostConfig host = inspected.getHostConfig();
        assertThat(host.getNanoCPUs()).isEqualTo(500_000_000L);
        assertThat(host.getMemory()).isEqualTo(256L * 1024 * 1024);
        assertThat(host.getMemorySwap()).as("no swap on top of the memory").isEqualTo(256L * 1024 * 1024);
        assertThat(host.getPrivileged()).isFalse();
        assertThat(host.getReadonlyRootfs()).isTrue();
        assertThat(host.getNetworkMode()).isEqualTo(network);
        assertThat(inspected.getConfig().getLabels())
                .containsEntry(K6ContainerRunner.LABEL_WORKER, "worker-ac")
                .containsKey(K6ContainerRunner.LABEL_DEADLINE);
        long deadline = Long.parseLong(inspected.getConfig().getLabels().get(K6ContainerRunner.LABEL_DEADLINE));
        assertThat(deadline).as("start + stopAfterSec").isBetween(before + 60, Instant.now().getEpochSecond() + 60);

        // After the run: finish reported, container and its files gone
        await().atMost(Duration.ofSeconds(60)).until(() -> executor.state().equals(SegmentWork.State.IDLE));
        control.verify();
        assertThat(containerOf(41, 7)).isEmpty();
        assertThat(io.resolve("run-41")).as("files of the segment and the empty run directory").doesNotExist();
    }

    /**
     * US-05, measured (moved to T-05): one worker's quarter of a 400-VU run reports 100 VUs from k6's own
     * {@code vus} metric. Real k6 and the real reporter; only the Control Service is a mock that keeps
     * what it receives.
     */
    @Test
    void theQuarterSegmentOf400VusReports100VusPerSecond() throws Exception {
        RestClient.Builder builder = RestClient.builder().baseUrl("http://control:8080");
        MockRestServiceServer control = MockRestServiceServer.bindTo(builder).ignoreExpectOrder(true).build();
        List<String> batches = new java.util.concurrent.CopyOnWriteArrayList<>();
        control.expect(requestTo("http://control:8080/internal/v1/scenario-versions/31/script"))
                .andRespond(withSuccess(ONE_REQUEST_PER_SECOND, MediaType.TEXT_PLAIN));
        control.expect(org.springframework.test.web.client.ExpectedCount.manyTimes(),
                        requestTo("http://control:8080/internal/v1/segments/8/metrics"))
                .andRespond(request -> {
                    batches.add(((org.springframework.mock.http.client.MockClientHttpRequest) request).getBodyAsString());
                    return withNoContent().createResponse(request);
                });
        control.expect(requestTo("http://control:8080/internal/v1/segments/8/finish")).andRespond(withNoContent());
        SegmentExecutor executor = new SegmentExecutor(new ControlClient(builder.build()), runner("worker-us05"));
        // What Control sends worker 2 of 4 for 400 VUs (US-05): its segment, the sequence, the whole run's VUs
        Assign assign = new Assign(
                42, 8, 1, "31", "1/4:2/4", "0,1/4,2/4,3/4,1", List.of("--vus", "400", "--duration", "6s"),
                Map.of("BASE_URL", "http://" + targetName + ":8080"), null, 60, 1.0, 512);

        executor.handle(List.of(assign), new Registration(3, "secret-3"));
        await().atMost(Duration.ofSeconds(30)).until(() -> executor.state().activeSegment() != null);
        await().atMost(Duration.ofSeconds(60)).until(() -> executor.state().equals(SegmentWork.State.IDLE));

        List<SecondMetrics> seconds = new ArrayList<>();
        for (String batch : batches) {
            seconds.addAll(json.readValue(batch, dev.ltp.common.protocol.WorkerProtocol.MetricsBatch.class).seconds());
        }
        assertThat(seconds).as("seconds of a 6 s run").hasSizeGreaterThanOrEqualTo(5);
        assertThat(seconds).extracting(SecondMetrics::epochSecond).doesNotHaveDuplicates().isSorted();
        assertThat(seconds.stream().mapToInt(SecondMetrics::vus).max().orElse(0)).as("100 VUs (±1) of 400").isBetween(99, 101);
        assertThat(seconds.stream().mapToLong(SecondMetrics::reqs).sum()).isPositive();
        assertThat(seconds.stream().mapToLong(SecondMetrics::failed).sum()).isZero();
        control.verify();
    }

    static final String ONE_REQUEST_PER_SECOND = """
            import http from 'k6/http';
            import { sleep } from 'k6';
            export default function () { http.get(`${__ENV.BASE_URL}/`); sleep(1); }
            """;

    static final tools.jackson.databind.json.JsonMapper json = tools.jackson.databind.json.JsonMapper.builder().build();

    /**
     * Several workers may share one Docker host (the Compose demo). At start a worker removes only its own
     * leftovers; the regular sweep removes only containers that are clearly abandoned, of any worker.
     */
    @Test
    void sweepsRemoveOwnLeftoversAndAbandonedContainersButNothingElse() throws Exception {
        K6ContainerRunner mine = runner("worker-a");
        K6ContainerRunner other = runner("worker-b");
        String foreign = docker.createContainerCmd(K6_IMAGE).withCmd("version").exec().getId();
        K6Segment myLeftover = mine.start(longRunning(61, 600), SLEEPY_SCRIPT);
        K6Segment othersRunning = other.start(longRunning(62, 600), SLEEPY_SCRIPT);
        K6Segment othersOverdue = other.start(longRunning(63, 1), SLEEPY_SCRIPT);
        K6Segment othersEnded = other.start(new Assign(
                9, 64, 1, "v1", "0:1", "0,1", List.of("--vus", "1", "--duration", "1s"),
                Map.of("BASE_URL", "http://" + targetName + ":8080"), null, 600, 0, 0), SLEEPY_SCRIPT);
        try {
            assertThat(other.awaitExit(othersEnded, Duration.ofSeconds(60))).isPresent();

            // At start of worker-a: only its own container goes, running or not
            assertThat(mine.removeOwnLeftovers()).isEqualTo(1);
            assertGone(myLeftover);
            assertThat(myLeftover.dir()).doesNotExist();
            assertExists(othersRunning.containerId(), othersOverdue.containerId(), othersEnded.containerId(), foreign);

            // An ended container is left to its worker until it has been ended for endedFor
            assertThat(mine.removeStale(Instant.now(), Duration.ofHours(1), Duration.ofHours(1))).isEmpty();
            assertThat(mine.removeStale(Instant.now().plusSeconds(1), Duration.ZERO, Duration.ofHours(1)))
                    .containsExactly(othersEnded.containerId());
            assertThat(othersEnded.dir()).doesNotExist();
            assertThat(othersEnded.dir().getParent()).as("other segments of run 9 are still there").exists();

            // A running container goes only once it is overdue: past its deadline plus overdueBy
            assertThat(mine.removeStale(Instant.now().plusSeconds(5), Duration.ofHours(1), Duration.ZERO))
                    .containsExactly(othersOverdue.containerId());
            assertThat(othersOverdue.dir()).doesNotExist();

            assertExists(othersRunning.containerId(), foreign);
        } finally {
            for (K6Segment segment : List.of(myLeftover, othersRunning, othersOverdue, othersEnded)) {
                other.remove(segment);
            }
            docker.removeContainerCmd(foreign).withForce(true).exec();
        }
    }

    static final String SLEEPY_SCRIPT = """
            import http from 'k6/http';
            import { sleep } from 'k6';
            export default function () { http.get(`${__ENV.BASE_URL}/`); sleep(0.5); }
            """;

    private Assign longRunning(long segmentId, int stopAfterSec) {
        return new Assign(9, segmentId, 1, "v1", "0:1", "0,1", List.of("--vus", "1", "--duration", "5m"),
                Map.of("BASE_URL", "http://" + targetName + ":8080"), null, stopAfterSec, 0, 0);
    }

    private static java.util.Optional<Container> containerOf(long runId, long segmentId) {
        return docker.listContainersCmd().withShowAll(true)
                .withLabelFilter(Map.of(K6ContainerRunner.LABEL_RUN_ID, Long.toString(runId),
                        K6ContainerRunner.LABEL_SEGMENT_ID, Long.toString(segmentId)))
                .exec().stream().findFirst();
    }

    /** stdout and stderr of a container that still exists. */
    private static String containerLog(String containerId) throws InterruptedException {
        StringBuilder log = new StringBuilder();
        docker.logContainerCmd(containerId)
                .withStdOut(true)
                .withStdErr(true)
                .exec(new ResultCallback.Adapter<Frame>() {
                    @Override
                    public void onNext(Frame frame) {
                        log.append(new String(frame.getPayload(), StandardCharsets.UTF_8));
                    }
                })
                .awaitCompletion(10, TimeUnit.SECONDS);
        return log.toString();
    }

    private static void assertGone(K6Segment segment) {
        assertThatThrownBy(() -> docker.inspectContainerCmd(segment.containerId()).exec()).isInstanceOf(NotFoundException.class);
    }

    private static void assertExists(String... containerIds) {
        for (String id : containerIds) {
            assertThat(docker.inspectContainerCmd(id).exec().getId()).isEqualTo(id);
        }
    }

    private K6ContainerRunner runner() {
        return runner("test-worker");
    }

    private K6ContainerRunner runner(String workerName) {
        // Bind mount of a temp dir stands in for the named volume used in Compose
        return new K6ContainerRunner(docker, workerName, K6_IMAGE, io.toAbsolutePath().toString(), io, network, 1.0, 512);
    }

    private static void assertIsolated(InspectContainerResponse container, K6Segment segment) {
        HostConfig host = container.getHostConfig();
        // NFR-05: 1 CPU and 512 MB by default
        assertThat(host.getNanoCPUs()).isEqualTo(1_000_000_000L);
        assertThat(host.getMemory()).isEqualTo(512L * 1024 * 1024);
        assertThat(host.getMemorySwap()).isEqualTo(512L * 1024 * 1024);
        assertThat(host.getPidsLimit()).isEqualTo(K6ContainerRunner.PIDS_LIMIT);
        assertThat(host.getReadonlyRootfs()).isTrue();
        assertThat(host.getPrivileged()).isFalse();
        assertThat(host.getCapDrop()).containsExactly(Capability.ALL);
        assertThat(host.getSecurityOpts()).contains("no-new-privileges");
        assertThat(host.getNetworkMode()).isEqualTo(network).isNotEqualTo("host");
        // DEF-12: no extension binaries fetched from the internet
        assertThat(container.getConfig().getEnv()).contains("K6_AUTO_EXTENSION_RESOLUTION=false");
        assertThat(container.getConfig().getLabels())
                .containsEntry(K6ContainerRunner.LABEL_MANAGED, "true")
                .containsEntry(K6ContainerRunner.LABEL_RUN_ID, Long.toString(segment.runId()))
                .containsEntry(K6ContainerRunner.LABEL_SEGMENT_ID, Long.toString(segment.segmentId()));
        assertThat(container.getConfig().getImage()).isEqualTo(K6_IMAGE);
    }

    private static void collect(K6JsonTailer tailer, SecondAggregator aggregator, List<Long> lagMillis) throws IOException {
        List<K6Sample> samples = tailer.poll();
        Instant now = Instant.now();
        for (K6Sample sample : samples) {
            if (K6Sample.HTTP_REQ_DURATION.equals(sample.metric())) {
                lagMillis.add(Duration.between(sample.time(), now).toMillis());
            }
        }
        aggregator.acceptAll(samples);
    }

    /** numpy's default ("linear") percentile definition, used for KPI-2 references. */
    static double exactQuantile(double[] values, double q) {
        double[] sorted = values.clone();
        Arrays.sort(sorted);
        double pos = q * (sorted.length - 1);
        int lower = (int) Math.floor(pos);
        int upper = Math.min(lower + 1, sorted.length - 1);
        return sorted[lower] + (pos - lower) * (sorted[upper] - sorted[lower]);
    }

    private static void report(
            List<SecondMetrics> seconds, List<Long> lagMillis, RawSeconds raw, K6Segment segment,
            SecondAggregator aggregator, List<Instant> emittedAt, Instant runStart) throws IOException {
        long[] lags = lagMillis.stream().mapToLong(Long::longValue).sorted().toArray();
        long bytes = Files.size(segment.outputFile());
        System.out.printf(
                "[SPIKE-1] %d requests, %d JSON bytes (%d per request), read lag p50=%d ms p95=%d ms max=%d ms%n",
                raw.requests(), bytes, bytes / Math.max(1, raw.requests()), lags[lags.length / 2], lags[(int) (lags.length * 0.95)], lags[lags.length - 1]);
        System.out.printf("[SPIKE-1] max sample disorder %d ms%n", aggregator.maxDisorder().toMillis());
        for (int i = 0; i < emittedAt.size(); i++) {
            long secondEnd = (seconds.get(i).epochSecond() + 1) * 1000;
            System.out.printf("[SPIKE-1] second %d emitted %d ms after its end%n", seconds.get(i).epochSecond(), emittedAt.get(i).toEpochMilli() - secondEnd);
        }
        long start = System.nanoTime();
        K6JsonTailer again = new K6JsonTailer(segment.outputFile());
        again.poll();
        double secs = (System.nanoTime() - start) / 1e9;
        System.out.printf("[SPIKE-1] tailer re-read %d lines in %.0f ms = %.0f lines/s%n", again.lines(), secs * 1000, again.lines() / secs);
        for (SecondMetrics s : seconds) {
            TDigest d = DigestCodec.fromBase64(s.digest());
            System.out.printf(
                    "[SPIKE-1] t=%d reqs=%d vus=%d p95=%.3f ms exact=%.3f ms%n",
                    s.epochSecond(), s.reqs(), s.vus(), d.size() == 0 ? Double.NaN : d.quantile(0.95),
                    raw.durations(s.epochSecond()).length == 0 ? Double.NaN : exactQuantile(raw.durations(s.epochSecond()), 0.95));
        }
    }

    private static boolean targetAnswers() {
        try {
            String exec =
                    docker.execCreateCmd(targetId).withCmd("wget", "-q", "-O", "-", "http://localhost:8080/").exec().getId();
            docker.execStartCmd(exec).start().awaitCompletion(5, TimeUnit.SECONDS);
            Long code = docker.inspectExecCmd(exec).exec().getExitCodeLong();
            return code != null && code == 0;
        } catch (Exception e) {
            return false;
        }
    }

    private static void pullIfMissing(String image) throws InterruptedException {
        try {
            docker.inspectImageCmd(image).exec();
        } catch (NotFoundException e) {
            int colon = image.lastIndexOf(':');
            docker.pullImageCmd(image.substring(0, colon)).withTag(image.substring(colon + 1)).start().awaitCompletion(5, TimeUnit.MINUTES);
        }
    }

    /** Raw k6 points re-read from the output file: the exact reference for each second. */
    record RawSeconds(Map<Long, double[]> durationsBySecond, long requests) {

        static RawSeconds read(Path file, Instant runStart) throws IOException {
            List<K6Sample> samples = new K6JsonTailer(file).poll();
            Map<Long, List<Double>> bySecond = new TreeMap<>();
            long requests = 0;
            for (K6Sample s : samples) {
                if (K6Sample.HTTP_REQ_DURATION.equals(s.metric())) {
                    long t = Math.floorDiv(s.time().toEpochMilli(), 1000);
                    bySecond.computeIfAbsent(t, k -> new ArrayList<>()).add(s.value());
                } else if (K6Sample.HTTP_REQS.equals(s.metric())) {
                    requests += (long) s.value();
                }
            }
            Map<Long, double[]> arrays = new TreeMap<>();
            bySecond.forEach((t, v) -> arrays.put(t, v.stream().mapToDouble(Double::doubleValue).toArray()));
            return new RawSeconds(arrays, requests);
        }

        double[] durations(long t) {
            return durationsBySecond.getOrDefault(t, new double[0]);
        }
    }
}
