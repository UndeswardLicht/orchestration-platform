package dev.ltp.worker.reporter;

import dev.ltp.common.logging.Correlation;
import dev.ltp.common.protocol.WorkerProtocol.MetricsBatch;
import dev.ltp.common.protocol.WorkerProtocol.SecondMetrics;
import dev.ltp.worker.tailer.EgressCheck;
import dev.ltp.worker.tailer.K6JsonTailer;
import dev.ltp.worker.tailer.SecondAggregator;
import java.io.IOException;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.Objects;
import java.util.function.Consumer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.RestClientException;

/**
 * Sends the per-second metrics of one segment attempt while k6 runs (T-05): follows k6's JSON output
 * ({@link K6JsonTailer}), closes seconds by the data ({@link SecondAggregator}, {@code grace} after a
 * second's end), and sends the closed seconds about once per second.
 *
 * <p>Outages: seconds whose batch could not be delivered stay in memory and go out with the next batch;
 * the Control Service keeps the first copy of each second, so resending is safe. At most {@link
 * #MAX_BUFFERED} seconds (10 min) are kept; older ones are dropped and counted. A refusal (4xx: the
 * segment ended, was given to another worker, or the batch is invalid) stops the sending for good.
 *
 * <p>{@link #finish()} reads what k6 wrote last, closes all seconds and delivers them with a few
 * retries; the worker calls it before it reports the end of the segment, so a finished segment has all
 * its seconds at the Control Service.
 *
 * <p>Egress (T-06): with an {@link EgressCheck}, the first request to a host other than the run's
 * verified one is handed to {@code onForeignHost} once, from the reporter's thread, within about one poll
 * interval of k6 writing it. {@link #foreignHost()} tells it after {@link #finish()} too, for a request in
 * k6's last lines.
 */
public final class MetricsReporter {

    /** Delivers one batch of a segment; throws {@link RestClientException} like {@code ControlClient}. */
    @FunctionalInterface
    public interface Sink {
        void send(MetricsBatch batch);
    }

    /** What the reporter did, for the log line at the end of the segment. */
    public record Stats(
            long sent, long dropped, long lateSamples, long malformedLines, boolean refused, long foreignRequests) {}

    static final Duration POLL_INTERVAL = Duration.ofMillis(250);
    static final Duration SEND_INTERVAL = Duration.ofSeconds(1);

    /** 10 minutes of seconds. */
    static final int MAX_BUFFERED = 600;

    /** Seconds per batch; a backlog after an outage goes out in several batches. */
    static final int MAX_PER_BATCH = 120;

    static final List<Duration> FLUSH_RETRIES = List.of(Duration.ofSeconds(1), Duration.ofSeconds(2), Duration.ofSeconds(4));

    private static final Logger log = LoggerFactory.getLogger(MetricsReporter.class);

    private final Sink sink;
    private final long segmentId;
    private final int attempt;
    private final Duration grace;
    private final List<Duration> flushRetries;
    private final K6JsonTailer tailer;
    private final Consumer<String> onForeignHost;
    private final SecondAggregator aggregator = new SecondAggregator();
    private final Deque<SecondMetrics> pending = new ArrayDeque<>();
    private volatile boolean running;
    private Thread thread;
    private long sent;
    private long dropped;
    private boolean refused;
    private boolean failing;
    private boolean foreignHostReported;

    public MetricsReporter(Sink sink, long segmentId, int attempt, Path outputFile, Duration grace) {
        this(sink, segmentId, attempt, outputFile, grace, null, host -> {}, FLUSH_RETRIES);
    }

    /**
     * @param egress checks where each request went; {@code null} checks nothing
     * @param onForeignHost gets the first host other than the verified one, once
     */
    public MetricsReporter(
            Sink sink,
            long segmentId,
            int attempt,
            Path outputFile,
            Duration grace,
            EgressCheck egress,
            Consumer<String> onForeignHost) {
        this(sink, segmentId, attempt, outputFile, grace, egress, onForeignHost, FLUSH_RETRIES);
    }

    MetricsReporter(Sink sink, long segmentId, int attempt, Path outputFile, Duration grace, List<Duration> flushRetries) {
        this(sink, segmentId, attempt, outputFile, grace, null, host -> {}, flushRetries);
    }

    MetricsReporter(
            Sink sink,
            long segmentId,
            int attempt,
            Path outputFile,
            Duration grace,
            EgressCheck egress,
            Consumer<String> onForeignHost,
            List<Duration> flushRetries) {
        this.sink = sink;
        this.segmentId = segmentId;
        this.attempt = attempt;
        this.grace = grace;
        this.flushRetries = flushRetries;
        this.tailer = new K6JsonTailer(outputFile, egress);
        this.onForeignHost = Objects.requireNonNull(onForeignHost);
    }

    /**
     * The first host other than the run's verified one that k6 reported a request to, or {@code null}.
     * Complete only after {@link #finish()}.
     */
    public String foreignHost() {
        return tailer.foreignHost();
    }

    /** Starts following k6's output on a virtual thread. */
    public synchronized MetricsReporter start() {
        running = true;
        // Same logging context as the segment that starts it: correlation ID, run and segment
        thread = Thread.ofVirtual().name("metrics-" + segmentId).start(Correlation.inheriting(this::loop));
        return this;
    }

    /**
     * Stops following, reads the rest of k6's output, and delivers every second that is left (with
     * retries). Call it once k6 has exited or was stopped, before its files are removed.
     */
    public Stats finish() {
        running = false;
        Thread loop;
        synchronized (this) {
            loop = thread;
        }
        if (loop != null) {
            loop.interrupt();
            try {
                loop.join(Duration.ofSeconds(5));
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }
        read();
        buffer(aggregator.drainAll());
        for (int retry = 0; !pending.isEmpty() && !refused; retry++) {
            sendPending();
            if (pending.isEmpty() || refused || retry >= flushRetries.size()) {
                break;
            }
            try {
                Thread.sleep(flushRetries.get(retry));
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                break;
            }
        }
        dropped += pending.size();
        if (!pending.isEmpty() && !refused) {
            log.error("Segment {}: {} second(s) of metrics could not be delivered and are lost", segmentId, pending.size());
        }
        pending.clear();
        Stats stats = new Stats(
                sent, dropped, aggregator.lateSamples(), tailer.malformedLines(), refused, tailer.foreignRequests());
        log.info("Segment {}: metrics of {} second(s) sent, {} dropped, {} late sample(s), {} malformed line(s),"
                        + " {} request(s) to another host",
                segmentId, stats.sent(), stats.dropped(), stats.lateSamples(), stats.malformedLines(),
                stats.foreignRequests());
        return stats;
    }

    private void loop() {
        long nextSend = System.nanoTime() + SEND_INTERVAL.toNanos();
        while (running) {
            read();
            reportForeignHost();
            if (System.nanoTime() >= nextSend) {
                buffer(aggregator.drainCompleted(grace));
                sendPending();
                nextSend = System.nanoTime() + SEND_INTERVAL.toNanos();
            }
            try {
                Thread.sleep(POLL_INTERVAL);
            } catch (InterruptedException e) {
                return;
            }
        }
    }

    private void read() {
        try {
            aggregator.acceptAll(tailer.poll());
        } catch (IOException e) {
            log.warn("Segment {}: cannot read the k6 output: {}", segmentId, e.toString());
        }
    }

    private void reportForeignHost() {
        String host = tailer.foreignHost();
        if (host == null || foreignHostReported) {
            return;
        }
        foreignHostReported = true;
        try {
            onForeignHost.accept(host);
        } catch (RuntimeException e) {
            log.error("Segment {}: could not act on the request to '{}'", segmentId, host, e);
        }
    }

    private void buffer(List<SecondMetrics> seconds) {
        if (refused) {
            return;
        }
        pending.addAll(seconds);
        while (pending.size() > MAX_BUFFERED) {
            pending.removeFirst();
            dropped++;
        }
    }

    /** Sends the buffered seconds in batches; keeps them if the Control Service cannot be reached. */
    private void sendPending() {
        while (!pending.isEmpty() && !refused) {
            List<SecondMetrics> batch = new ArrayList<>(Math.min(pending.size(), MAX_PER_BATCH));
            for (SecondMetrics second : pending) {
                if (batch.size() == MAX_PER_BATCH) {
                    break;
                }
                batch.add(second);
            }
            try {
                sink.send(new MetricsBatch(attempt, batch));
            } catch (HttpClientErrorException e) {
                refused = true;
                dropped += pending.size();
                pending.clear();
                log.warn("Segment {}: the Control Service refused its metrics ({}); sending stopped: {}",
                        segmentId, e.getStatusCode(), e.getResponseBodyAsString());
                return;
            } catch (RestClientException e) {
                if (!failing) {
                    log.warn("Segment {}: cannot send metrics ({}); keeping up to {} s and trying again",
                            segmentId, e.getMessage(), MAX_BUFFERED);
                }
                failing = true;
                return;
            }
            if (failing) {
                log.info("Segment {}: metrics are delivered again", segmentId);
                failing = false;
            }
            for (int i = 0; i < batch.size(); i++) {
                pending.removeFirst();
            }
            sent += batch.size();
        }
    }
}
