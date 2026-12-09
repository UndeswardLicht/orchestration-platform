package dev.ltp.worker.tailer;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Instant;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class K6JsonTailerTest {

    // Real k6 v2.4.0 lines (SPIKE-1), tags trimmed by --system-tags status,expected_response
    private static final String METRIC_DECLARATION =
            "{\"type\":\"Metric\",\"data\":{\"name\":\"http_reqs\",\"type\":\"counter\",\"contains\":\"default\","
                    + "\"thresholds\":[],\"submetrics\":null},\"metric\":\"http_reqs\"}\n";
    private static final String DURATION =
            "{\"metric\":\"http_req_duration\",\"type\":\"Point\",\"data\":{\"time\":\"2026-11-22T19:06:11.150421608Z\","
                    + "\"value\":0.724694,\"tags\":{\"expected_response\":\"true\",\"status\":\"200\"}}}\n";
    private static final String BLOCKED =
            "{\"metric\":\"http_req_blocked\",\"type\":\"Point\",\"data\":{\"time\":\"2026-11-22T19:06:11.150421608Z\","
                    + "\"value\":0.01,\"tags\":{\"status\":\"200\"}}}\n";
    private static final String VUS =
            "{\"metric\":\"vus\",\"type\":\"Point\",\"data\":{\"time\":\"2026-11-22T19:06:12.000000001Z\",\"value\":2,\"tags\":{}}}\n";

    @TempDir
    Path dir;

    @Test
    void returnsNothingBeforeK6CreatesTheFile() throws IOException {
        assertThat(new K6JsonTailer(dir.resolve("out.json")).poll()).isEmpty();
    }

    @Test
    void anInterruptStopsTheReadingWithoutLosingLines() throws IOException {
        Path file = dir.resolve("out.json");
        Files.writeString(file, DURATION + VUS);
        K6JsonTailer tailer = new K6JsonTailer(file);

        Thread.currentThread().interrupt();
        try {
            assertThat(tailer.poll()).as("the interrupted read consumed nothing").isEmpty();
            assertThat(Thread.currentThread().isInterrupted()).as("the caller still sees the interrupt").isTrue();
        } finally {
            Thread.interrupted();
        }

        assertThat(tailer.poll()).as("the next read starts where the interrupted one stopped").hasSize(2);
    }

    @Test
    void readsOnlyPointsOfUsedMetrics() throws IOException {
        Path file = dir.resolve("out.json");
        Files.writeString(file, METRIC_DECLARATION + DURATION + BLOCKED + VUS);

        K6JsonTailer tailer = new K6JsonTailer(file);

        assertThat(tailer.poll())
                .containsExactly(
                        new K6Sample("http_req_duration", Instant.parse("2026-11-22T19:06:11.150421608Z"), 0.724694),
                        new K6Sample("vus", Instant.parse("2026-11-22T19:06:12.000000001Z"), 2));
        assertThat(tailer.lines()).isEqualTo(4);
    }

    @Test
    void followsTheFileAndWaitsForTheEndOfALine() throws IOException {
        Path file = dir.resolve("out.json");
        K6JsonTailer tailer = new K6JsonTailer(file);
        int half = DURATION.length() / 2;

        append(file, DURATION.substring(0, half));
        assertThat(tailer.poll()).isEmpty();

        append(file, DURATION.substring(half) + VUS.substring(0, 10));
        assertThat(tailer.poll()).extracting(K6Sample::metric).containsExactly("http_req_duration");

        append(file, VUS.substring(10));
        assertThat(tailer.poll()).extracting(K6Sample::metric).containsExactly("vus");
        assertThat(tailer.poll()).isEmpty();
    }

    @Test
    void skipsMalformedLines() throws IOException {
        Path file = dir.resolve("out.json");
        Files.writeString(file, "not json\n" + DURATION);

        K6JsonTailer tailer = new K6JsonTailer(file);

        assertThat(tailer.poll()).hasSize(1);
        assertThat(tailer.malformedLines()).isEqualTo(1);
    }

    // --- T-06 egress check: real k6 v2.4.0 lines with --system-tags status,expected_response,url ----------

    private static final String REQ_TO_TARGET =
            "{\"metric\":\"http_reqs\",\"type\":\"Point\",\"data\":{\"time\":\"2026-12-09T17:41:19.224588703Z\","
                    + "\"value\":1,\"tags\":{\"expected_response\":\"true\",\"status\":\"200\","
                    + "\"url\":\"http://demo-target:8090/cart\"}}}\n";
    private static final String REQ_TO_OTHER =
            "{\"metric\":\"http_reqs\",\"type\":\"Point\",\"data\":{\"time\":\"2026-12-09T17:41:19.251015532Z\","
                    + "\"value\":1,\"tags\":{\"expected_response\":\"false\",\"status\":\"0\","
                    + "\"url\":\"http://other.invalid/b\"}}}\n";
    private static final String WS_TO_THIRD =
            "{\"metric\":\"ws_sessions\",\"type\":\"Point\",\"data\":{\"time\":\"2026-12-09T17:53:44.211114212Z\","
                    + "\"value\":1,\"tags\":{\"status\":\"404\",\"url\":\"ws://third/ws\"}}}\n";

    @Test
    void remembersTheFirstRequestToAnotherHostAndStillReadsTheMetrics() throws IOException {
        Path file = dir.resolve("out.json");
        Files.writeString(file, REQ_TO_TARGET + DURATION + REQ_TO_OTHER + WS_TO_THIRD + REQ_TO_OTHER);

        K6JsonTailer tailer = new K6JsonTailer(file, new EgressCheck("demo-target"));

        assertThat(tailer.poll()).as("ws_sessions is only checked, not used")
                .extracting(K6Sample::metric).containsExactly("http_reqs", "http_req_duration", "http_reqs", "http_reqs");
        assertThat(tailer.foreignHost()).isEqualTo("other.invalid");
        assertThat(tailer.foreignRequests()).isEqualTo(3);
    }

    @Test
    void requestsToTheVerifiedHostAreNoViolation() throws IOException {
        Path file = dir.resolve("out.json");
        Files.writeString(file, REQ_TO_TARGET + REQ_TO_TARGET);

        K6JsonTailer tailer = new K6JsonTailer(file, new EgressCheck("demo-target"));
        tailer.poll();

        assertThat(tailer.foreignHost()).isNull();
        assertThat(tailer.foreignRequests()).isZero();
    }

    @Test
    void withoutACheckNoHostIsLookedAt() throws IOException {
        Path file = dir.resolve("out.json");
        Files.writeString(file, REQ_TO_OTHER + WS_TO_THIRD);

        K6JsonTailer tailer = new K6JsonTailer(file);

        assertThat(tailer.poll()).extracting(K6Sample::metric).containsExactly("http_reqs");
        assertThat(tailer.foreignHost()).isNull();
    }

    private static void append(Path file, String text) throws IOException {
        Files.writeString(
                file, text, StandardCharsets.UTF_8, StandardOpenOption.CREATE, StandardOpenOption.APPEND);
    }
}
