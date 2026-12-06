package dev.ltp.control.live;

import dev.ltp.control.run.RunResults;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/**
 * What the live view reads after a signal: one cluster second with its per-segment shares, the seconds a
 * reconnecting client missed, worker counts, and the state to start from. Reads only; written by the
 * aggregation ({@code ClusterService}).
 */
@Component
class LiveQueries {

    /** A stored cluster second and when its first worker row arrived ({@code firstReport}). */
    record SecondRow(long runId, RunResults.Second metrics, byte[] digest, Instant firstReport, Instant closedAt) {}

    private final JdbcTemplate jdbc;

    LiveQueries(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Transactional(readOnly = true)
    public Optional<SecondRow> second(long runId, long epochSecond) {
        return query("r.run_id = ? and r.second = ?", runId, Timestamp.from(Instant.ofEpochSecond(epochSecond))).stream()
                .findFirst();
    }

    /** The run's seconds after {@code afterEpochSecond}, oldest first (replay after {@code Last-Event-ID}). */
    @Transactional(readOnly = true)
    public List<SecondRow> secondsAfter(long runId, long afterEpochSecond) {
        return query("r.run_id = ? and r.second > ?", runId, Timestamp.from(Instant.ofEpochSecond(afterEpochSecond)));
    }

    /** Every run's seconds since {@code since}, for the overview after a start. */
    @Transactional(readOnly = true)
    public List<SecondRow> secondsSince(Instant since) {
        return query("r.second >= ?", Timestamp.from(since));
    }

    /** What each segment's workers reported per second, in {@code [from, to]} (epoch seconds). */
    @Transactional(readOnly = true)
    public Map<Long, List<LiveSecond.SegmentShare>> shares(long runId, long from, long to) {
        Map<Long, List<LiveSecond.SegmentShare>> result = new HashMap<>();
        jdbc.query("""
                        select m.second, s.idx, sum(m.reqs) as reqs, sum(m.failed) as failed
                        from metric_points m join run_segments s on s.id = m.run_segment_id
                        where m.run_id = ? and m.second between ? and ?
                        group by m.second, s.idx
                        order by m.second, s.idx""",
                rs -> {
                    result.computeIfAbsent(rs.getTimestamp("second").toInstant().getEpochSecond(), k -> new ArrayList<>())
                            .add(new LiveSecond.SegmentShare(rs.getInt("idx"), rs.getLong("reqs"), rs.getLong("failed")));
                },
                runId, Timestamp.from(Instant.ofEpochSecond(from)), Timestamp.from(Instant.ofEpochSecond(to)));
        return result;
    }

    @Transactional(readOnly = true)
    public LiveOverview.WorkerCounts workerCounts() {
        Map<String, Integer> counts = new HashMap<>();
        jdbc.query("select status, count(*) as n from workers group by status",
                rs -> {
                    counts.put(rs.getString("status"), rs.getInt("n"));
                });
        return new LiveOverview.WorkerCounts(
                counts.getOrDefault("ONLINE", 0), counts.getOrDefault("BUSY", 0), counts.getOrDefault("LOST", 0),
                counts.getOrDefault("OFFLINE", 0));
    }

    @Transactional(readOnly = true)
    public List<Long> activeRunIds() {
        return jdbc.queryForList(
                "select id from runs where status in ('QUEUED', 'RUNNING', 'CANCELLING') order by id", Long.class);
    }

    private List<SecondRow> query(String condition, Object... args) {
        return jdbc.query("""
                        select r.run_id, r.second, r.workers, r.reqs, r.failed, r.vus, r.p50, r.p95, r.p99, r.mean, r.digest,
                               r.updated_at,
                               (select min(m.received_at) from metric_points m
                                where m.run_id = r.run_id and m.second = r.second) as first_report
                        from run_metrics r
                        where\s""" + condition + " order by r.run_id, r.second",
                (rs, n) -> new SecondRow(
                        rs.getLong("run_id"),
                        new RunResults.Second(
                                rs.getTimestamp("second").toInstant(),
                                rs.getInt("workers"),
                                rs.getLong("reqs"),
                                rs.getLong("failed"),
                                rs.getInt("vus"),
                                number(rs, "p50"),
                                number(rs, "p95"),
                                number(rs, "p99"),
                                number(rs, "mean")),
                        rs.getBytes("digest"),
                        instant(rs, "first_report"),
                        rs.getTimestamp("updated_at").toInstant()),
                args);
    }

    private static Double number(ResultSet rs, String column) throws SQLException {
        double value = rs.getDouble(column);
        return rs.wasNull() ? null : value;
    }

    private static Instant instant(ResultSet rs, String column) throws SQLException {
        Timestamp value = rs.getTimestamp(column);
        return value == null ? null : value.toInstant();
    }
}
