package dev.ltp.control.baseline;

import com.tdunning.math.stats.TDigest;
import dev.ltp.common.digest.DigestCodec;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * Scenarios, versions and ended runs with or without a stored summary, written with plain SQL for the
 * baseline tests (US-11). A real run would need workers and k6; the baseline only cares about the run's
 * status and its summary.
 */
public final class BaselineFixture {

    /** What the run's {@code run_summary} row looks like. */
    public enum Results {
        NONE,
        COMPLETE,
        PARTIAL
    }

    private final JdbcTemplate jdbc;

    public BaselineFixture(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /** A new scenario with version 1, created by {@code userId}; returns the scenario id. */
    public long scenario(long userId) {
        long scenarioId = jdbc.queryForObject("insert into scenarios (name, created_by) values (?, ?) returning id", Long.class,
                "Baseline scenario " + System.nanoTime(), userId);
        version(scenarioId, 1, userId);
        return scenarioId;
    }

    /** Adds version {@code number} to the scenario; returns the version id. */
    public long version(long scenarioId, int number, long userId) {
        return jdbc.queryForObject("""
                        insert into scenario_versions (scenario_id, version, script, sha256, created_by)
                        values (?, ?, 'export default function () {}', ?, ?) returning id""",
                Long.class, scenarioId, number, String.format("%064d", number), userId);
    }

    /** A run of version {@code number} of the scenario; COMPLETE and PARTIAL store a summary with this p95. */
    public long run(long scenarioId, int number, long userId, String status, Results results, double p95) {
        long versionId = jdbc.queryForObject("select id from scenario_versions where scenario_id = ? and version = ?",
                Long.class, scenarioId, number);
        boolean ended = status.equals("COMPLETED") || status.equals("FAILED") || status.equals("CANCELLED");
        boolean cancelled = status.equals("CANCELLED");
        long runId = jdbc.queryForObject("""
                        insert into runs (scenario_version_id, target_url, target_host, profile_type, vus, duration_sec,
                                          worker_count, status, failure_reason, started_by, source, started_at, finished_at,
                                          cancelled_by, cancel_requested_at)
                        values (?, 'http://demo-target:8090', 'demo-target', 'constant-vus', 10, 30, 1, ?, ?, ?, 'UI',
                                now() - interval '40 seconds', %s, ?, %s) returning id""".formatted(
                        ended ? "now() - interval '5 seconds'" : "null", cancelled ? "now() - interval '10 seconds'" : "null"),
                Long.class, versionId, status, status.equals("FAILED") ? "k6 ended with exit code 107" : null, userId,
                cancelled ? userId : null);
        if (results != Results.NONE) {
            jdbc.update("""
                            insert into run_summary (run_id, window_from, window_to, seconds, warmup_left_out, reqs, failed, rps,
                                                     error_rate, p50, p95, p99, mean, max, digest, partial, points, computed_at)
                            values (?, now() - interval '30 seconds', now() - interval '6 seconds', 25, true, 1250, 5, 50,
                                    0.004, ?, ?, ?, ?, ?, ?, ?, 25, now())""",
                    runId, p95 / 2, p95, p95 * 3, p95 / 1.6, p95 * 10, digest(p95), results == Results.PARTIAL);
        }
        return runId;
    }

    /**
     * A run whose stored summary has exactly these values (US-13 tests): p95, p99, mean in ms, requests per
     * second, error rate as a share, requests in the window. {@code null} values stay null.
     */
    public long run(long scenarioId, long userId, String status, Double p95, Double p99, Double mean, double rps, double errorRate,
            long requests) {
        long runId = run(scenarioId, 1, userId, status, Results.NONE, 0);
        summary(runId, p95, p99, mean, rps, errorRate, requests, !status.equals("COMPLETED"));
        return runId;
    }

    /** Stores the summary of a run that has none yet, with exactly these values (see the method above). */
    public void summary(long runId, Double p95, Double p99, Double mean, double rps, double errorRate, long requests) {
        summary(runId, p95, p99, mean, rps, errorRate, requests, false);
    }

    private void summary(long runId, Double p95, Double p99, Double mean, double rps, double errorRate, long requests,
            boolean partial) {
        jdbc.update("""
                        insert into run_summary (run_id, window_from, window_to, seconds, warmup_left_out, reqs, failed, rps,
                                                 error_rate, p50, p95, p99, mean, max, digest, partial, points, computed_at)
                        values (?, now() - interval '30 seconds', now() - interval '6 seconds', 25, true, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?,
                                ?, 25, now())""",
                runId, requests, Math.round(requests * errorRate), rps, errorRate, p95 == null ? null : p95 / 2, p95, p99, mean,
                p99 == null ? null : p99 * 2, digest(p95 == null ? 1 : p95), partial);
    }

    /** Makes the run the active baseline of its scenario (replacing any other); returns the baseline id. */
    public long baseline(long scenarioId, long runId, long userId) {
        jdbc.update("update baselines set active = false, replaced_at = now() where scenario_id = ? and active", scenarioId);
        return jdbc.queryForObject("insert into baselines (scenario_id, run_id, set_by) values (?, ?, ?) returning id", Long.class,
                scenarioId, runId, userId);
    }

    /** Adds a threshold rule to the scenario; returns its id. */
    public long rule(long scenarioId, String metric, String operator, String toleranceType, double tolerance, long userId) {
        return jdbc.queryForObject("""
                        insert into rules (scenario_id, metric, operator, tolerance_type, tolerance, created_by)
                        values (?, ?, ?, ?, ?, ?) returning id""",
                Long.class, scenarioId, metric, operator, toleranceType, tolerance, userId);
    }

    /** A real t-digest (reading a run decodes it), with the median at half the p95. */
    private static byte[] digest(double p95) {
        TDigest digest = DigestCodec.newDigest();
        for (int i = 1; i <= 100; i++) {
            digest.add(p95 * i / 95.0);
        }
        return DigestCodec.toBytes(digest);
    }
}
