package dev.ltp.control.history;

import dev.ltp.control.config.ApiException;
import dev.ltp.control.regression.Verdict;
import dev.ltp.control.run.LoadProfile;
import dev.ltp.control.run.RunStatus;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.List;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Reads the last runs of a scenario with their stored p95 (US-20), of every version. An ended run with results is a
 * point whether it COMPLETED or not (author decision of 25 Dec 2026); the point says when its results are partial.
 * One query for the points, whatever their number; it goes through {@code runs (scenario_version_id, created_at DESC)}.
 */
@Service
class TrendService {

    static final int MAX_RUNS = 100;

    private static final String MEASURED = """
            select r.id, r.created_at, v.version, r.status, r.verdict, s.p95, s.partial, r.profile_type, r.vus, r.rate,
                   r.pre_allocated_vus, r.max_vus, r.duration_sec, r.worker_count, r.target_url
            from runs r
            join scenario_versions v on v.id = r.scenario_version_id
            join run_summary s on s.run_id = r.id
            """;

    private final JdbcTemplate jdbc;

    TrendService(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /**
     * The scenario's {@code last} runs that have a p95, and its baseline.
     *
     * @throws ApiException 400 for {@code last} outside 1 to {@value #MAX_RUNS}; 404 for an unknown scenario
     */
    @Transactional(readOnly = true)
    public Trend trend(long scenarioId, int last) {
        if (last < 1 || last > MAX_RUNS) {
            throw ApiException.badRequest("last", "must be between 1 and " + MAX_RUNS);
        }
        if (jdbc.queryForList("select id from scenarios where id = ?", Long.class, scenarioId).isEmpty()) {
            throw ApiException.notFound("No scenario with id " + scenarioId);
        }
        List<Trend.Measured> newestFirst = jdbc.query(MEASURED + """
                where v.scenario_id = ? and r.status in ('COMPLETED', 'FAILED', 'CANCELLED') and s.p95 is not null
                order by r.created_at desc, r.id desc
                limit ?""", TrendService::measured, scenarioId, last);
        Trend.Measured baseline = jdbc.query(MEASURED + """
                join baselines b on b.run_id = r.id
                where b.scenario_id = ? and b.active""", TrendService::measured, scenarioId).stream().findFirst().orElse(null);
        return Trend.of(scenarioId, newestFirst.reversed(), baseline);
    }

    private static Trend.Measured measured(ResultSet rs, int n) throws SQLException {
        String verdict = rs.getString("verdict");
        return new Trend.Measured(
                rs.getLong("id"),
                rs.getTimestamp("created_at").toInstant(),
                rs.getInt("version"),
                RunStatus.valueOf(rs.getString("status")),
                verdict == null ? null : Verdict.valueOf(verdict),
                (Double) rs.getObject("p95"),
                rs.getBoolean("partial"),
                profile(rs),
                rs.getInt("duration_sec"),
                rs.getInt("worker_count"),
                rs.getString("target_url"));
    }

    private static LoadProfile profile(ResultSet rs) throws SQLException {
        String type = rs.getString("profile_type");
        return switch (type) {
            case LoadProfile.CONSTANT_VUS -> new LoadProfile.ConstantVus(rs.getInt("vus"));
            case LoadProfile.CONSTANT_ARRIVAL_RATE -> new LoadProfile.ConstantArrivalRate(
                    rs.getInt("rate"), rs.getInt("pre_allocated_vus"), (Integer) rs.getObject("max_vus"));
            default -> throw new IllegalStateException("Unknown profile type " + type);
        };
    }
}
