package dev.ltp.worker.tailer;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.ClosedByInterruptException;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Follows the k6 JSON output file ({@code --out json=…}) while k6 is still writing it (T-05).
 *
 * <p>Each call to {@link #poll()} reads the bytes appended since the previous call and returns the
 * points of the metrics the platform uses. An incomplete last line is kept until its newline arrives.
 * The file may not exist yet when k6 is still starting.
 *
 * <p>An interrupt of the reading thread (the reporter stopping its loop) closes the channel; {@code poll()}
 * then returns the samples of the lines it has read so far and keeps the thread's interrupt status. Its
 * position covers exactly those lines, so the next call goes on where this one stopped: nothing is lost
 * or read twice.
 *
 * <p>Line format (k6 v2, same as v1): {@code {"metric":"http_req_duration","type":"Point",
 * "data":{"time":"2026-…Z","value":6.2,"tags":{…}}}}. {@code "type":"Metric"} lines only declare
 * metrics and are skipped.
 *
 * <p>With an {@link EgressCheck}, it also reads the {@code url} tag of every request point ({@link
 * EgressCheck#REQUEST_METRICS}) and remembers the first host other than the run's verified one (T-06).
 */
public final class K6JsonTailer {

    static final Set<String> METRICS =
            Set.of(K6Sample.HTTP_REQ_DURATION, K6Sample.HTTP_REQS, K6Sample.HTTP_REQ_FAILED, K6Sample.VUS);

    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final String POINT_PREFIX = "{\"metric\":\"";
    private static final int CHUNK = 64 * 1024;

    private final Path file;
    private final EgressCheck egress;
    private final ByteArrayOutputStream partialLine = new ByteArrayOutputStream();
    private long position;
    private long lines;
    private long malformedLines;
    private String foreignHost;
    private long foreignRequests;

    public K6JsonTailer(Path file) {
        this(file, null);
    }

    /** @param egress checks where each request went; {@code null} checks nothing */
    public K6JsonTailer(Path file, EgressCheck egress) {
        this.file = file;
        this.egress = egress;
    }

    /** Returns the samples of all complete lines appended since the previous call. */
    public List<K6Sample> poll() throws IOException {
        List<K6Sample> samples = new ArrayList<>();
        if (!Files.exists(file)) {
            return samples;
        }
        try (FileChannel channel = FileChannel.open(file, StandardOpenOption.READ)) {
            byte[] chunk = new byte[CHUNK];
            ByteBuffer buffer = ByteBuffer.wrap(chunk);
            channel.position(position);
            int read;
            while ((read = channel.read(buffer)) > 0) {
                position += read;
                int lineStart = 0;
                for (int i = 0; i < read; i++) {
                    if (chunk[i] == '\n') {
                        partialLine.write(chunk, lineStart, i - lineStart);
                        parseLine(partialLine.toString(StandardCharsets.UTF_8), samples);
                        partialLine.reset();
                        lineStart = i + 1;
                    }
                }
                partialLine.write(chunk, lineStart, read - lineStart);
                buffer.clear();
            }
        } catch (NoSuchFileException e) {
            // deleted between exists() and open(): nothing to read
        } catch (ClosedByInterruptException e) {
            // Interrupted between two reads: the read that was cut off consumed nothing, the earlier ones are
            // in samples. The interrupt status is still set, so the caller sees it.
        }
        return samples;
    }

    /** Complete lines read so far, of any metric. */
    public long lines() {
        return lines;
    }

    /** Lines that were not valid k6 JSON (skipped). */
    public long malformedLines() {
        return malformedLines;
    }

    /** The first host other than the verified one that k6 reported a request to, or {@code null}. */
    public String foreignHost() {
        return foreignHost;
    }

    /** Requests read so far that went to another host than the verified one. */
    public long foreignRequests() {
        return foreignRequests;
    }

    private boolean checks(String metric) {
        return egress != null && EgressCheck.REQUEST_METRICS.contains(metric);
    }

    private void parseLine(String line, List<K6Sample> samples) {
        if (line.isBlank()) {
            return;
        }
        lines++;
        // Fast path: k6 writes points as {"metric":"<name>",…}; skip unused metrics without parsing
        // (9 of the 13 lines per request). Other shapes fall through to the full parse.
        if (line.startsWith(POINT_PREFIX)) {
            int end = line.indexOf('"', POINT_PREFIX.length());
            String metric = end > 0 ? line.substring(POINT_PREFIX.length(), end) : null;
            if (metric != null && !METRICS.contains(metric) && !checks(metric)) {
                return;
            }
        }
        try {
            JsonNode node = JSON.readTree(line);
            if (!"Point".equals(node.path("type").asString())) {
                return;
            }
            String metric = node.path("metric").asString();
            boolean used = METRICS.contains(metric);
            if (!used && !checks(metric)) {
                return;
            }
            JsonNode data = node.path("data");
            if (checks(metric)) {
                JsonNode url = data.path("tags").path("url");
                egress.foreignHost(metric, url.isString() ? url.asString() : null).ifPresent(host -> {
                    foreignRequests++;
                    if (foreignHost == null) {
                        foreignHost = host;
                    }
                });
            }
            if (!used) {
                return;
            }
            samples.add(new K6Sample(metric, Instant.parse(data.path("time").asString()), data.path("value").asDouble()));
        } catch (JacksonException | DateTimeParseException e) {
            malformedLines++;
        }
    }
}
