package dev.ltp.worker.runner;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.zip.GZIPInputStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Experiment mode (T-09, KPI-2): the k6 output of a segment is kept gzipped before its folder is deleted. */
class RawOutputArchiveTest {

    @TempDir
    Path io;

    @TempDir
    Path archive;

    @Test
    void keepsTheOutputGzippedUnderRunSegmentAndAttempt() throws IOException {
        Path dir = Files.createDirectories(io.resolve("run-7/seg-12-a2"));
        String json = "{\"type\":\"Point\",\"metric\":\"http_req_duration\",\"data\":{\"value\":1.5}}\n";
        Files.writeString(dir.resolve("out.json"), json);
        K6Segment segment = new K6Segment(7, 12, 2, "container", dir, dir.resolve("out.json"));

        K6ContainerRunner.archiveRawOutput(segment, archive.resolve("raw"));

        Path kept = archive.resolve("raw/run-7-seg-12-a2.json.gz");
        try (InputStream in = new GZIPInputStream(Files.newInputStream(kept))) {
            assertThat(new String(in.readAllBytes(), StandardCharsets.UTF_8)).isEqualTo(json);
        }
    }

    @Test
    void keepsNothingWhenK6WroteNoOutput() throws IOException {
        Path dir = Files.createDirectories(io.resolve("run-7/seg-13-a1"));
        K6Segment segment = new K6Segment(7, 13, 1, "container", dir, dir.resolve("out.json"));

        K6ContainerRunner.archiveRawOutput(segment, archive);

        try (var files = Files.list(archive)) {
            assertThat(files).isEmpty();
        }
    }
}
