package dev.ltp.control.metrics;

import dev.ltp.common.digest.DigestCodec;
import dev.ltp.control.live.LiveBus;
import dev.ltp.control.live.LiveSignal;
import dev.ltp.control.metrics.ClusterMath.ClusterSecond;
import dev.ltp.control.metrics.ClusterMath.Summary;
import dev.ltp.control.metrics.ClusterMath.Window;
import dev.ltp.control.metrics.ClusterMath.WorkerSecond;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Cluster values per second and the run summary (US-10), from the workers' seconds in {@code
 * metric_points} (T-05). Digests are merged, never percentiles averaged (NFR-03).
 *
 * <ul>
 *   <li><b>Cluster second</b> ({@code run_metrics}): written as soon as every segment of the run has
 *       reported that second or a later one, or has ended (checked on every worker batch, US-09), or
 *       {@link #GRACE} after the first worker's report of it, or at the latest {@link #CLOSE_AFTER} after the
 *       second's end. If a worker's row for it arrives later, the second is merged again (rows are only ever added,
 *       so a stored second whose worker count or requests no longer match is out of date). The seconds of
 *       every attempt of a segment count (US-07): a lost worker's seconds are kept, and its replacement
 *       continues after them.
 *   <li><b>Summary</b> ({@code run_summary}): once the run has ended, over its steady seconds
 *       ({@link ClusterMath#steadyWindow}); {@code partial} if it did not COMPLETE. Recomputed if more
 *       worker-seconds arrive afterwards. While the run is going, {@link #summary} computes it from the
 *       seconds written so far, without storing it.
 * </ul>
 *
 * <p>Every written second and every stored summary is announced on the live bus ({@link LiveBus}, US-09)
 * inside the same transaction, so the announcement goes out exactly when the data is committed. One run is
 * aggregated by one caller at a time (a transaction-scoped advisory lock): the 250 ms pass and the
 * aggregation after each worker batch may meet, and so may several Control Service instances.
 */
@Service
public class ClusterService {

    /**
     * A cluster second is written this long after the first worker's report of it, even if another worker has
     * not reported it yet (US-09, NFR-01: live values within 2 s of a worker's report). Workers send every
     * second, so a second usually closes on the last worker's batch, well within this.
     */
    static final Duration GRACE = Duration.ofSeconds(1);

    /** A cluster second is written this long after its end even if a worker has not reported it. */
    static final Duration CLOSE_AFTER = Duration.ofSeconds(5);

    /**
     * First key of the advisory lock that serialises the aggregation of one run ("LT"); the second is the run id.
     * Public for the tests that delete a run they made while the passes go on.
     */
    public static final int LOCK_SPACE = 0x4C54;

    /** Runs that ended this long ago are still looked at, for the last seconds of stopped segments. */
    static final Duration AFTER_END = Duration.ofMinutes(5);

    private static final Logger log = LoggerFactory.getLogger(ClusterService.class);

    /**
     * Facts of a run the aggregation needs; {@code firstSegmentStart} is when the first of its workers
     * started k6 ({@code startedAt}: the last), earlier attempts of reissued segments included (US-07).
     */
    public record RunFacts(
            long id,
            String status,
            Instant startedAt,
            Instant firstSegmentStart,
            Instant finishedAt,
            int durationSec,
            Integer warmupSec,
            int workerCount,
            boolean reassigned) {

        boolean active() {
            // A CANCELLING run's workers still send their last seconds (US-04)
            return status.equals("QUEUED") || status.equals("RUNNING") || status.equals("CANCELLING");
        }

        /** The steady seconds; null if the run never had every worker started. */
        Window window() {
            if (startedAt == null) {
                return null;
            }
            Instant first = firstSegmentStart == null ? startedAt : firstSegmentStart;
            return ClusterMath.steadyWindow(startedAt, first, warmupSec == null ? 0 : warmupSec, durationSec);
        }

        /**
         * Seconds with fewer workers are left out of the summary: only for a run that lost a worker
         * (US-07, D8), where they are the gap until the replacement reported.
         */
        int fullWorkers() {
            return reassigned ? workerCount : 0;
        }
    }

    /** One cluster second as the API shows it. */
    public record SecondView(
            Instant second, int workers, long reqs, long failed, int vus, Double p50, Double p95, Double p99, Double mean) {}

    /** The run summary as the API shows it; {@code stored} = computed after the end and kept. */
    public record SummaryView(Summary summary, Integer warmupSec, boolean partial, boolean stored) {}

    private record Segment(long id, int attempt, boolean active, Instant lastSecond) {}

    private record Outdated(Instant second, Instant firstReport) {}

    private final JdbcTemplate jdbc;
    private final LiveBus bus;

    ClusterService(JdbcTemplate jdbc, LiveBus bus) {
        this.jdbc = jdbc;
        this.bus = bus;
    }

    /** Runs that may have seconds to write: going, or ended in the last minutes. */
    @Transactional(readOnly = true)
    public List<Long> runsToAggregate(Instant now) {
        return jdbc.queryForList(
                "select id from runs where status in ('QUEUED', 'RUNNING', 'CANCELLING') or finished_at > ? order by id",
                Long.class, Timestamp.from(now.minus(AFTER_END)));
    }

    /** Writes the run's cluster seconds that can be closed, and its summary once it has ended. */
    @Transactional
    public void aggregate(long runId, Instant now) {
        RunFacts run = facts(runId).orElse(null);
        if (run == null) {
            return;
        }
        jdbc.query("select pg_advisory_xact_lock(?, ?)", rs -> {}, LOCK_SPACE, (int) runId);
        List<Segment> segments = segments(runId);
        List<Instant> written = new ArrayList<>();
        for (Outdated outdated : outdatedSeconds(runId)) {
            if (closable(outdated, segments, now)) {
                boolean added = write(runId, outdated.second(), now);
                bus.send(added ? LiveSignal.second(runId, outdated.second()) : LiveSignal.secondUpdated(runId, outdated.second()));
                written.add(outdated.second());
            }
        }
        if (!written.isEmpty()) {
            log.debug("Run {}: {} cluster second(s) written, up to {}", runId, written.size(), written.getLast());
        }
        if (!run.active()) {
            summarizeIfOutdated(run, now);
        }
    }

    /** The run's cluster seconds, oldest first. */
    @Transactional(readOnly = true)
    public List<SecondView> seconds(long runId) {
        return jdbc.query("""
                        select second, workers, reqs, failed, vus, p50, p95, p99, mean
                        from run_metrics where run_id = ? order by second""",
                (rs, n) -> new SecondView(
                        rs.getTimestamp("second").toInstant(), rs.getInt("workers"), rs.getLong("reqs"), rs.getLong("failed"),
                        rs.getInt("vus"), number(rs, "p50"), number(rs, "p95"), number(rs, "p99"), number(rs, "mean")),
                runId);
    }

    /**
     * The summary: the stored one of an ended run, or one computed now from the seconds written so far.
     * Empty while no second is written.
     */
    @Transactional(readOnly = true)
    public Optional<SummaryView> summary(long runId) {
        RunFacts run = facts(runId).orElse(null);
        if (run == null) {
            return Optional.empty();
        }
        // partial: ended without completing; a run that is still going is not partial, just not done
        boolean partial = !run.active() && !run.status().equals("COMPLETED");
        if (!run.active()) {
            List<SummaryView> stored = jdbc.query("select * from run_summary where run_id = ?",
                    (rs, n) -> new SummaryView(storedSummary(rs), run.warmupSec(), rs.getBoolean("partial"), true), runId);
            if (!stored.isEmpty()) {
                return Optional.of(stored.getFirst());
            }
        }
        Summary summary = ClusterMath.summarize(clusterSeconds(runId), run.window(), run.fullWorkers());
        return Optional.ofNullable(summary).map(s -> new SummaryView(s, run.warmupSec(), partial, false));
    }

    // --- Internals ------------------------------------------------------------------------------------

    private Optional<RunFacts> facts(long runId) {
        return jdbc.query("""
                        select r.id, r.status, r.started_at, r.finished_at, r.duration_sec, r.warmup_sec, r.worker_count,
                               r.reassigned,
                               least((select min(s.started_at) from run_segments s where s.run_id = r.id),
                                     (select min(a.started_at) from run_segment_attempts a
                                      join run_segments s on s.id = a.run_segment_id where s.run_id = r.id))
                                   as first_segment_start
                        from runs r where r.id = ?""",
                (rs, n) -> new RunFacts(
                        rs.getLong("id"),
                        rs.getString("status"),
                        instant(rs, "started_at"),
                        instant(rs, "first_segment_start"),
                        instant(rs, "finished_at"),
                        rs.getInt("duration_sec"),
                        (Integer) rs.getObject("warmup_sec"),
                        rs.getInt("worker_count"),
                        rs.getBoolean("reassigned")),
                runId).stream().findFirst();
    }

    private List<Segment> segments(long runId) {
        return jdbc.query("""
                        select s.id, s.attempt, s.status in ('ASSIGNED', 'RUNNING') as active,
                               (select max(m.second) from metric_points m
                                where m.run_segment_id = s.id and m.attempt = s.attempt) as last_second
                        from run_segments s where s.run_id = ?""",
                (rs, n) -> new Segment(rs.getLong("id"), rs.getInt("attempt"), rs.getBoolean("active"), instant(rs, "last_second")),
                runId);
    }

    /**
     * Seconds with worker rows that are not written yet, or written from fewer rows than there are now, with
     * the time the first of those rows arrived.
     */
    private List<Outdated> outdatedSeconds(long runId) {
        return jdbc.query("""
                        select m.second, min(m.received_at) as first_report
                        from metric_points m
                        left join run_metrics r on r.run_id = m.run_id and r.second = m.second
                        where m.run_id = ?
                        group by m.second, r.workers, r.reqs
                        having r.workers is null or r.workers <> count(*) or r.reqs <> sum(m.reqs)
                        order by m.second""",
                (rs, n) -> new Outdated(rs.getTimestamp("second").toInstant(), rs.getTimestamp("first_report").toInstant()),
                runId);
    }

    /**
     * Every segment is past this second (or ended), or its first report came {@link #GRACE} ago, or the
     * second ended long enough ago.
     */
    private static boolean closable(Outdated outdated, List<Segment> segments, Instant now) {
        Instant second = outdated.second();
        if (!now.isBefore(outdated.firstReport().plus(GRACE)) || !now.isBefore(second.plusSeconds(1).plus(CLOSE_AFTER))) {
            return true;
        }
        return segments.stream().allMatch(s -> !s.active() || (s.lastSecond() != null && !s.lastSecond().isBefore(second)));
    }

    /** Writes (or rewrites) the cluster second; true if it was not written before. */
    private boolean write(long runId, Instant second, Instant now) {
        List<WorkerSecond> rows = jdbc.query("""
                        select m.digest, m.reqs, m.failed, m.vus
                        from metric_points m
                        where m.run_id = ? and m.second = ?""",
                (rs, n) -> new WorkerSecond(rs.getBytes("digest"), rs.getLong("reqs"), rs.getLong("failed"), rs.getInt("vus")),
                runId, Timestamp.from(second));
        ClusterSecond cluster = ClusterMath.second(second.getEpochSecond(), rows);
        // xmax = 0 only for a row this statement inserted, not for one it updated
        return Boolean.TRUE.equals(jdbc.queryForObject("""
                        insert into run_metrics (run_id, second, workers, reqs, failed, vus, p50, p95, p99, mean, digest, updated_at)
                        values (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                        on conflict (run_id, second) do update set
                            workers = excluded.workers, reqs = excluded.reqs, failed = excluded.failed, vus = excluded.vus,
                            p50 = excluded.p50, p95 = excluded.p95, p99 = excluded.p99, mean = excluded.mean,
                            digest = excluded.digest, updated_at = excluded.updated_at
                        returning (xmax = 0) as inserted""",
                Boolean.class,
                runId, Timestamp.from(second), cluster.workers(), cluster.reqs(), cluster.failed(), cluster.vus(),
                cluster.quantile(0.50), cluster.quantile(0.95), cluster.quantile(0.99), cluster.mean(),
                DigestCodec.toBytes(cluster.digest()), Timestamp.from(now)));
    }

    /** The stored cluster seconds with their digests, oldest first. */
    private List<ClusterSecond> clusterSeconds(long runId) {
        return jdbc.query("select second, digest, reqs, failed, vus, workers from run_metrics where run_id = ? order by second",
                (rs, n) -> new ClusterSecond(
                        rs.getTimestamp("second").toInstant().getEpochSecond(),
                        DigestCodec.fromBytes(rs.getBytes("digest")),
                        rs.getLong("reqs"),
                        rs.getLong("failed"),
                        rs.getInt("vus"),
                        rs.getInt("workers")),
                runId);
    }

    private void summarizeIfOutdated(RunFacts run, Instant now) {
        Integer points = jdbc.queryForObject("""
                        select count(*) from metric_points m where m.run_id = ?""",
                Integer.class, run.id());
        List<Integer> stored = jdbc.queryForList("select points from run_summary where run_id = ?", Integer.class, run.id());
        if (points == null || points == 0 || (!stored.isEmpty() && stored.getFirst().equals(points))) {
            return;
        }
        Summary summary = ClusterMath.summarize(clusterSeconds(run.id()), run.window(), run.fullWorkers());
        if (summary == null) {
            return;
        }
        boolean partial = !run.status().equals("COMPLETED");
        jdbc.update("""
                        insert into run_summary (run_id, window_from, window_to, seconds, warmup_left_out, gap_seconds, reqs, failed,
                                                 rps, error_rate, p50, p95, p99, mean, max, digest, partial, points, computed_at)
                        values (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                        on conflict (run_id) do update set
                            window_from = excluded.window_from, window_to = excluded.window_to, seconds = excluded.seconds,
                            warmup_left_out = excluded.warmup_left_out, gap_seconds = excluded.gap_seconds, reqs = excluded.reqs, failed = excluded.failed,
                            rps = excluded.rps, error_rate = excluded.error_rate, p50 = excluded.p50, p95 = excluded.p95,
                            p99 = excluded.p99, mean = excluded.mean, max = excluded.max, digest = excluded.digest,
                            partial = excluded.partial, points = excluded.points, computed_at = excluded.computed_at""",
                run.id(),
                Timestamp.from(Instant.ofEpochSecond(summary.window().from())),
                Timestamp.from(Instant.ofEpochSecond(summary.window().to())),
                summary.seconds(), summary.warmupLeftOut(), summary.gapSeconds(), summary.reqs(), summary.failed(), summary.rps(), summary.errorRate(),
                summary.p50(), summary.p95(), summary.p99(), summary.mean(), summary.max(),
                DigestCodec.toBytes(summary.digest()), partial, points, Timestamp.from(now));
        bus.send(LiveSignal.summary(run.id()));
        if (!stored.isEmpty()) {
            // Decision D-2 of 11 Dec: a verdict (US-13) already computed from the earlier summary stays as it is
            log.info("Run {} summary recomputed from {} worker-second(s) (was {}) after a late report; a verdict already "
                    + "computed stays as it is", run.id(), points, stored.getFirst());
        }
        log.info("Run {} summary ({} s from {}{}{}): p95 {} ms, p99 {} ms, {} requests/s, error rate {}",
                run.id(), summary.seconds(), Instant.ofEpochSecond(summary.window().from()),
                summary.warmupLeftOut() ? "" : ", warm-up not left out",
                summary.gapSeconds() == 0 ? "" : ", " + summary.gapSeconds() + " s with a missing worker left out", round(summary.p95()), round(summary.p99()),
                round(summary.rps()), round(summary.errorRate()));
    }

    private static Summary storedSummary(ResultSet rs) throws SQLException {
        return new Summary(
                new Window(rs.getTimestamp("window_from").toInstant().getEpochSecond(),
                        rs.getTimestamp("window_to").toInstant().getEpochSecond()),
                rs.getInt("seconds"),
                rs.getBoolean("warmup_left_out"),
                rs.getInt("gap_seconds"),
                rs.getLong("reqs"),
                rs.getLong("failed"),
                rs.getDouble("rps"),
                rs.getDouble("error_rate"),
                number(rs, "p50"),
                number(rs, "p95"),
                number(rs, "p99"),
                number(rs, "mean"),
                number(rs, "max"),
                DigestCodec.fromBytes(rs.getBytes("digest")));
    }

    private static Double number(ResultSet rs, String column) throws SQLException {
        double value = rs.getDouble(column);
        return rs.wasNull() ? null : value;
    }

    private static Instant instant(ResultSet rs, String column) throws SQLException {
        Timestamp value = rs.getTimestamp(column);
        return value == null ? null : value.toInstant();
    }

    private static String round(Double value) {
        return value == null ? "-" : String.format(java.util.Locale.ROOT, "%.3f", value);
    }
}
