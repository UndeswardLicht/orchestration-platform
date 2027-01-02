package dev.ltp.worker.reporter;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import dev.ltp.common.digest.DigestCodec;
import dev.ltp.common.protocol.WorkerProtocol.MetricsBatch;
import dev.ltp.common.protocol.WorkerProtocol.SecondMetrics;
import dev.ltp.worker.registration.Patience;
import dev.ltp.worker.tailer.EgressCheck;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.ResourceAccessException;

/** T-05: what the worker sends of k6's output, and how it survives a Control Service it cannot reach. */
class MetricsReporterTest {

    static final Instant T0 = Instant.parse("2026-11-30T10:00:00Z");
    static final long S = T0.getEpochSecond();
    static final Duration GRACE = Duration.ofMillis(500);

    static final Patience QUICK = new Patience(Duration.ofSeconds(30), Duration.ofMillis(10));

    @TempDir
    Path dir;

    final List<MetricsBatch> sent = new CopyOnWriteArrayList<>();

    @Test
    void sendsClosedSecondsWhileK6RunsAndTheRestAtTheEnd() throws Exception {
        Path out = dir.resolve("out.json");
        request(out, T0.plusMillis(100), 12.5, false);
        request(out, T0.plusMillis(700), 30, true);
        vus(out, T0.plusMillis(800), 4);
        vus(out, T0.plusMillis(1600), 4); // closes second S (1 s + 500 ms grace)
        MetricsReporter reporter = new MetricsReporter(sent::add, 7, 2, out, GRACE).start();

        await().atMost(Duration.ofSeconds(5)).until(() -> !sent.isEmpty());
        assertThat(sent.getFirst().attempt()).isEqualTo(2);
        assertThat(sent.getFirst().seconds()).singleElement().satisfies(second -> {
            assertThat(second.epochSecond()).isEqualTo(S);
            assertThat(second.reqs()).isEqualTo(2);
            assertThat(second.failed()).isEqualTo(1);
            assertThat(second.vus()).isEqualTo(4);
            assertThat(DigestCodec.fromBase64(second.digest()).size()).isEqualTo(2);
        });

        request(out, T0.plusMillis(1800), 15, false); // second S + 1 is still open when k6 ends
        MetricsReporter.Stats stats = reporter.finish();

        assertThat(seconds()).extracting(SecondMetrics::epochSecond).containsExactly(S, S + 1);
        assertThat(seconds().get(1).reqs()).isEqualTo(1);
        assertThat(stats.sent()).isEqualTo(2);
        assertThat(stats.dropped()).isZero();
    }

    @Test
    void keepsSecondsWhileTheControlServiceIsUnreachableAndSendsThemOnceInOrder() throws Exception {
        Path out = dir.resolve("out.json");
        for (int i = 0; i < 5; i++) {
            request(out, T0.plusSeconds(i), 10 + i, false);
        }
        AtomicInteger failures = new AtomicInteger(3);
        MetricsReporter.Sink flaky = batch -> {
            if (failures.getAndDecrement() > 0) {
                throw new ResourceAccessException("Connection refused");
            }
            sent.add(batch);
        };
        MetricsReporter reporter =
                new MetricsReporter(flaky, 7, 1, out, GRACE, QUICK).start();

        await().atMost(Duration.ofSeconds(10)).until(() -> !sent.isEmpty());
        MetricsReporter.Stats stats = reporter.finish();

        assertThat(seconds()).extracting(SecondMetrics::epochSecond).containsExactly(S, S + 1, S + 2, S + 3, S + 4);
        assertThat(stats.dropped()).isZero();
    }

    /** DEF-17: a restart takes 10 to 20 s; the last seconds were given up after 7 s. */
    @Test
    void theLastSecondsWaitForARestartOfTheControlService() throws Exception {
        Path out = dir.resolve("out.json");
        request(out, T0, 10, false);
        AtomicInteger tries = new AtomicInteger();
        MetricsReporter.Sink away = batch -> {
            if (tries.incrementAndGet() <= 20) {
                throw new ResourceAccessException("Connection refused");
            }
            sent.add(batch);
        };

        MetricsReporter.Stats stats = new MetricsReporter(away, 7, 1, out, GRACE, QUICK).finish();

        assertThat(seconds()).extracting(SecondMetrics::epochSecond).containsExactly(S);
        assertThat(stats.sent()).isEqualTo(1);
        assertThat(stats.dropped()).isZero();
    }

    @Test
    void keepsAtMostTenMinutesAndCountsWhatItDrops() throws Exception {
        Path out = dir.resolve("out.json");
        StringBuilder lines = new StringBuilder();
        for (int i = 0; i < MetricsReporter.MAX_BUFFERED + 50; i++) {
            lines.append(line("http_reqs", T0.plusSeconds(i), 1));
        }
        Files.writeString(out, lines);
        MetricsReporter reporter = new MetricsReporter(
                batch -> { throw new ResourceAccessException("Connection refused"); }, 7, 1, out, GRACE, Patience.NONE);

        MetricsReporter.Stats stats = reporter.start().finish();

        assertThat(stats.sent()).isZero();
        assertThat(stats.dropped()).as("all of them: 50 for the limit, the rest at the end").isEqualTo(MetricsReporter.MAX_BUFFERED + 50);
    }

    @Test
    void finishingWhileTheLoopStillReadsLosesNoSecond() throws Exception {
        // Several 64 KB chunks of output, finished at once: finish() interrupts the loop while it is in the
        // middle of reading. The seconds of the chunks it already read must not be lost (CI failure of
        // keepsAtMostTenMinutesAndCountsWhatItDrops: 579 of 650 seconds vanished).
        Path out = dir.resolve("out.json");
        StringBuilder lines = new StringBuilder();
        for (int i = 0; i < 500; i++) {
            for (int request = 0; request < 10; request++) {
                lines.append(line("http_req_duration", T0.plusSeconds(i), 10 + request))
                        .append(line("http_reqs", T0.plusSeconds(i), 1));
            }
        }
        Files.writeString(out, lines);

        for (int round = 0; round < 20; round++) {
            sent.clear();
            MetricsReporter reporter = new MetricsReporter(sent::add, 7, 1, out, GRACE).start();
            Thread.sleep(round); // 0 to 19 ms: the interrupt lands at a different point of the reading each round
            MetricsReporter.Stats stats = reporter.finish();

            assertThat(seconds()).as("round %d", round).hasSize(500);
            assertThat(seconds()).as("round %d", round).allSatisfy(second -> assertThat(second.reqs()).isEqualTo(10));
            assertThat(stats.sent()).isEqualTo(500);
            assertThat(stats.dropped()).isZero();
        }
    }

    @Test
    void sendsABacklogInSeveralBatches() throws Exception {
        Path out = dir.resolve("out.json");
        StringBuilder lines = new StringBuilder();
        for (int i = 0; i < 300; i++) {
            lines.append(line("http_reqs", T0.plusSeconds(i), 1));
        }
        Files.writeString(out, lines);

        new MetricsReporter(sent::add, 7, 1, out, GRACE).start().finish();

        assertThat(sent).allSatisfy(batch -> assertThat(batch.seconds()).hasSizeLessThanOrEqualTo(MetricsReporter.MAX_PER_BATCH));
        assertThat(seconds()).hasSize(300);
    }

    @Test
    void stopsSendingOnceTheControlServiceRefusesTheSegment() throws Exception {
        Path out = dir.resolve("out.json");
        request(out, T0, 10, false);
        request(out, T0.plusSeconds(3), 10, false);
        AtomicInteger calls = new AtomicInteger();
        MetricsReporter reporter = new MetricsReporter(batch -> {
            calls.incrementAndGet();
            throw HttpClientErrorException.create(HttpStatus.CONFLICT, "Conflict", new HttpHeaders(), new byte[0], null);
        }, 7, 1, out, GRACE).start();

        await().atMost(Duration.ofSeconds(5)).until(() -> calls.get() == 1);
        request(out, T0.plusSeconds(6), 10, false);
        MetricsReporter.Stats stats = reporter.finish();

        assertThat(calls).hasValue(1);
        assertThat(stats.refused()).isTrue();
    }

    @Test
    void sendsNothingWhenK6WroteNothing() {
        MetricsReporter.Stats stats = new MetricsReporter(sent::add, 7, 1, dir.resolve("missing.json"), GRACE).start().finish();

        assertThat(sent).isEmpty();
        assertThat(stats.sent()).isZero();
    }

    // T-06: the first request to another host is handed over once, while k6 still runs
    @Test
    void handsTheFirstForeignHostOverOnceWhileK6Runs() throws Exception {
        Path out = dir.resolve("out.json");
        append(out, request("http_reqs", T0.plusMillis(100), "http://demo-target:8090/"));
        List<String> foreign = new CopyOnWriteArrayList<>();
        MetricsReporter reporter = new MetricsReporter(
                        sent::add, 7, 1, out, GRACE, new EgressCheck("demo-target"), foreign::add)
                .start();

        append(out, request("http_reqs", T0.plusMillis(300), "http://api.example.org/x")
                + request("http_reqs", T0.plusMillis(400), "http://second.example.org/x"));
        await().atMost(Duration.ofSeconds(5)).until(() -> !foreign.isEmpty());
        MetricsReporter.Stats stats = reporter.finish();

        assertThat(foreign).containsExactly("api.example.org");
        assertThat(reporter.foreignHost()).isEqualTo("api.example.org");
        assertThat(stats.foreignRequests()).isEqualTo(2);
        assertThat(seconds()).as("the metrics still go out").extracting(SecondMetrics::reqs).containsExactly(3L);
    }

    @Test
    void aForeignHostInK6sLastLinesIsKnownAfterTheEnd() throws Exception {
        Path out = dir.resolve("out.json");
        append(out, request("http_reqs", T0.plusMillis(100), "https://api.example.org/"));
        List<String> foreign = new CopyOnWriteArrayList<>();
        // Never started: finish() reads the lines k6 wrote last
        MetricsReporter reporter =
                new MetricsReporter(sent::add, 7, 1, out, GRACE, new EgressCheck("demo-target"), foreign::add);

        reporter.finish();

        assertThat(reporter.foreignHost()).isEqualTo("api.example.org");
        assertThat(foreign).as("no one to stop any more").isEmpty();
    }

    private static String request(String metric, Instant time, String url) {
        return "{\"metric\":\"" + metric + "\",\"type\":\"Point\",\"data\":{\"time\":\"" + time
                + "\",\"value\":1,\"tags\":{\"status\":\"200\",\"url\":\"" + url + "\"}}}\n";
    }

    private List<SecondMetrics> seconds() {
        return sent.stream().flatMap(batch -> batch.seconds().stream()).toList();
    }

    private static void request(Path out, Instant time, double durationMs, boolean failed) throws IOException {
        append(out, line("http_req_duration", time, durationMs) + line("http_reqs", time, 1)
                + line("http_req_failed", time, failed ? 1 : 0));
    }

    private static void vus(Path out, Instant time, int vus) throws IOException {
        append(out, line("vus", time, vus));
    }

    /** One k6 JSON output point (k6 v2, ADR-0007). */
    private static String line(String metric, Instant time, double value) {
        return "{\"metric\":\"" + metric + "\",\"type\":\"Point\",\"data\":{\"time\":\"" + time + "\",\"value\":" + value
                + ",\"tags\":{\"status\":\"200\"}}}\n";
    }

    private static void append(Path out, String text) throws IOException {
        Files.writeString(out, text, StandardCharsets.UTF_8, StandardOpenOption.CREATE, StandardOpenOption.APPEND);
    }
}
