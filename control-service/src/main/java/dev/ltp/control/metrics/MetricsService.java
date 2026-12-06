package dev.ltp.control.metrics;

import dev.ltp.common.digest.DigestCodec;
import dev.ltp.common.protocol.WorkerProtocol.MetricsBatch;
import dev.ltp.common.protocol.WorkerProtocol.SecondMetrics;
import dev.ltp.control.config.ApiException;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Takes the per-second metrics of the workers (T-05) and keeps them per segment attempt and UTC second in
 * {@code metric_points}, as they came: one t-digest per worker and second. Merging them into cluster
 * values and run summaries is US-10; percentiles are never averaged.
 *
 * <p>Checks: the segment belongs to the sending worker (403) and the attempt is its current one (409; also
 * for a worker whose attempt was reissued to another worker, US-07); it
 * is still running, or ended less than {@link #AFTER_END} ago, so the last seconds of a stopped segment
 * still arrive (409 after that). Every second must lie between the segment's assignment and now, allowing
 * {@link #CLOCK_SKEW}, and carry a readable digest (400). A second that is already stored is kept as it
 * is, so a worker may resend a batch. A batch also counts as a heartbeat of the worker.
 *
 * <p>Writes are one batched JDBC statement per batch (NFR-02: 8 workers report every second). A batch with
 * new seconds publishes {@link MetricsAccepted}; once it is committed, {@link IngestAggregation} closes the
 * seconds that are complete now, without waiting for the next aggregator pass (US-09).
 */
@Service
public class MetricsService {

    /** Seconds in one batch: 10 minutes, the most a worker keeps during an outage. */
    public static final int MAX_SECONDS = 600;

    /** How long after the end of its segment a worker may still deliver seconds. */
    static final Duration AFTER_END = Duration.ofSeconds(60);

    /** How far a worker's clock may be off the Control Service's. */
    static final Duration CLOCK_SKEW = Duration.ofSeconds(60);

    private static final Logger log = LoggerFactory.getLogger(MetricsService.class);

    private static final String INSERT = """
            insert into metric_points (run_segment_id, attempt, second, run_id, digest, reqs, failed, vus, received_at)
            values (?, ?, ?, ?, ?, ?, ?, ?, ?)
            on conflict (run_segment_id, attempt, second) do nothing""";

    /**
     * What a segment's workers reported so far (the run page, T-05); counts of all its attempts, as the
     * seconds of a reissued attempt count too (US-07).
     */
    public record SegmentMetrics(int seconds, long requests, long failed, int peakVus, Instant lastSecond) {

        public static final SegmentMetrics NONE = new SegmentMetrics(0, 0, 0, 0, null);
    }

    /** New seconds of a run were stored by a worker batch (published inside the batch's transaction). */
    public record MetricsAccepted(long runId, int seconds) {}

    private record Target(long runId, long workerId, int attempt, boolean active, Instant assignedAt, Instant finishedAt) {}

    private final JdbcTemplate jdbc;
    private final Clock clock;
    private final ApplicationEventPublisher events;

    MetricsService(JdbcTemplate jdbc, Clock clock, ApplicationEventPublisher events) {
        this.jdbc = jdbc;
        this.clock = clock;
        this.events = events;
    }

    /** Stores the seconds of a batch it does not have yet; returns how many were new. */
    @Transactional
    public int accept(long workerId, long segmentId, MetricsBatch batch) {
        Instant now = clock.instant();
        Target target = target(segmentId);
        if (target.workerId() != workerId && !ranBefore(segmentId, batch.attempt(), workerId)) {
            throw ApiException.forbidden("Segment " + segmentId + " belongs to another worker");
        }
        if (batch.attempt() != target.attempt()) {
            throw ApiException.conflict("Attempt " + batch.attempt() + " of segment " + segmentId
                    + " is outdated; the current attempt is " + target.attempt());
        }
        if (!target.active() && target.finishedAt().plus(AFTER_END).isBefore(now)) {
            throw ApiException.conflict("Segment " + segmentId + " ended at " + target.finishedAt()
                    + "; its metrics are no longer accepted");
        }
        List<Object[]> rows = rows(segmentId, target, batch.seconds(), now);
        int stored = 0;
        for (int count : jdbc.batchUpdate(INSERT, rows)) {
            stored += Math.max(count, 0);
        }
        // Counts as a heartbeat; a LOST or OFFLINE worker comes back only through a real heartbeat
        jdbc.update("update workers set last_heartbeat_at = greatest(last_heartbeat_at, ?) where id = ? and status in ('ONLINE', 'BUSY')",
                Timestamp.from(now), workerId);
        if (stored < rows.size()) {
            log.debug("Segment {}: {} of {} second(s) were already stored", segmentId, rows.size() - stored, rows.size());
        }
        if (stored > 0) {
            events.publishEvent(new MetricsAccepted(target.runId(), stored));
        }
        return stored;
    }

    /** For each segment of the run, what its workers reported, over all its attempts. */
    @Transactional(readOnly = true)
    public Map<Long, SegmentMetrics> perSegment(long runId) {
        Map<Long, SegmentMetrics> result = new HashMap<>();
        jdbc.query("""
                        select m.run_segment_id, count(*) as seconds, sum(m.reqs) as reqs, sum(m.failed) as failed,
                               max(m.vus) as vus, max(m.second) as last
                        from metric_points m
                        where m.run_id = ?
                        group by m.run_segment_id""",
                rs -> {
                    result.put(rs.getLong("run_segment_id"), new SegmentMetrics(
                            rs.getInt("seconds"), rs.getLong("reqs"), rs.getLong("failed"), rs.getInt("vus"),
                            rs.getTimestamp("last").toInstant()));
                },
                runId);
        return result;
    }

    /** Whether the worker ran this attempt of the segment before it was reissued (US-07). */
    private boolean ranBefore(long segmentId, int attempt, long workerId) {
        return Boolean.TRUE.equals(jdbc.queryForObject(
                "select exists (select 1 from run_segment_attempts where run_segment_id = ? and attempt = ? and worker_id = ?)",
                Boolean.class, segmentId, attempt, workerId));
    }

    private Target target(long segmentId) {
        List<Target> found = jdbc.query("""
                        select run_id, worker_id, attempt, status in ('ASSIGNED', 'RUNNING') as active, assigned_at, finished_at
                        from run_segments where id = ?""",
                (rs, n) -> new Target(
                        rs.getLong("run_id"),
                        rs.getLong("worker_id"),
                        rs.getInt("attempt"),
                        rs.getBoolean("active"),
                        rs.getTimestamp("assigned_at").toInstant(),
                        rs.getTimestamp("finished_at") == null ? null : rs.getTimestamp("finished_at").toInstant()),
                segmentId);
        if (found.isEmpty()) {
            throw ApiException.notFound("No segment with id " + segmentId);
        }
        return found.getFirst();
    }

    /** One insert row per second, checked; a second that appears twice in the batch counts once. */
    private static List<Object[]> rows(long segmentId, Target target, List<SecondMetrics> seconds, Instant now) {
        if (seconds.size() > MAX_SECONDS) {
            throw ApiException.badRequest("seconds", "at most " + MAX_SECONDS + " seconds per batch, was " + seconds.size());
        }
        long earliest = target.assignedAt().minus(CLOCK_SKEW).truncatedTo(ChronoUnit.SECONDS).getEpochSecond();
        long latest = now.plus(CLOCK_SKEW).getEpochSecond();
        Map<Long, Object[]> rows = new LinkedHashMap<>();
        for (int i = 0; i < seconds.size(); i++) {
            SecondMetrics second = seconds.get(i);
            String field = "seconds[" + i + "]";
            if (second.epochSecond() < earliest || second.epochSecond() > latest) {
                throw ApiException.badRequest(field + ".epochSecond", "second " + Instant.ofEpochSecond(second.epochSecond())
                        + " lies outside the segment (assigned at " + target.assignedAt() + ", now " + now
                        + "); is the worker's clock off?");
            }
            if (second.reqs() < 0 || second.failed() < 0 || second.vus() < 0) {
                throw ApiException.badRequest(field, "reqs, failed and vus must not be negative");
            }
            rows.putIfAbsent(second.epochSecond(), new Object[] {
                segmentId,
                target.attempt(),
                Timestamp.from(Instant.ofEpochSecond(second.epochSecond())),
                target.runId(),
                digest(second.digest(), field + ".digest"),
                second.reqs(),
                second.failed(),
                second.vus(),
                // The Control Service's own time, so the closing rule (ClusterService.GRACE) and the live delay
                // (NFR-01) are measured on one clock
                Timestamp.from(now)
            });
        }
        return new ArrayList<>(rows.values());
    }

    /** The digest's bytes, after making sure they are a t-digest (US-10 merges them later). */
    private static byte[] digest(String base64, String field) {
        try {
            byte[] bytes = Base64.getDecoder().decode(base64 == null ? "" : base64);
            if (bytes.length == 0 || bytes.length > 65_536) {
                throw new IllegalArgumentException("size " + bytes.length);
            }
            DigestCodec.fromBytes(bytes);
            return bytes;
        } catch (RuntimeException e) {
            throw ApiException.badRequest(field, "must be a base64 t-digest (DigestCodec), 1 byte to 64 KB");
        }
    }
}
