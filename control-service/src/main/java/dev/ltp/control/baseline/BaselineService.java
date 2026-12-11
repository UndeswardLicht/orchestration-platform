package dev.ltp.control.baseline;

import dev.ltp.control.audit.Audit;
import dev.ltp.control.auth.AuthenticatedUser;
import dev.ltp.control.config.ApiException;
import dev.ltp.control.live.LiveBus;
import dev.ltp.control.live.LiveSignal;
import dev.ltp.control.regression.RuleService;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Sets and reads the baselines of scenarios (US-11). A scenario has at most one active baseline (the
 * database enforces it with a partial unique index); setting another run replaces it, and the replaced one
 * stays as history. Only a COMPLETED run with a complete summary qualifies (decision of 11 Dec; the database
 * checks it too). There is no way back to "no baseline": a wrong baseline is fixed by setting a better run.
 *
 * <p>The run list and the run page show the baseline (RT-1): {@link #activeRunIds} and {@link #active}. Runs of
 * the scenario that are still going are announced on the live bus, so their pages draw the new baseline line
 * at once.
 *
 * <p>A scenario that gets a baseline while it has no threshold rules also gets the default rules (US-12, decision
 * D-1 of 11 Dec), in the same transaction: a quality gate never passes without a check.
 */
@Service
public class BaselineService {

    /** Audit action of a new baseline. */
    public static final String BASELINE_SET = "baseline.set";

    private static final Logger log = LoggerFactory.getLogger(BaselineService.class);

    private static final String VIEW = """
            select b.id, b.scenario_id, b.run_id, v.version, b.active, u.login as set_by, b.set_at, b.replaced_at,
                   s.p95, s.p99, coalesce(s.rps, 0) as rps, coalesce(s.error_rate, 0) as error_rate
            from baselines b
            join runs r on r.id = b.run_id
            join scenario_versions v on v.id = r.scenario_version_id
            join users u on u.id = b.set_by
            left join run_summary s on s.run_id = b.run_id
            """;

    private final JdbcTemplate jdbc;
    private final Audit audit;
    private final LiveBus bus;
    private final Clock clock;
    private final RuleService rules;

    BaselineService(JdbcTemplate jdbc, Audit audit, LiveBus bus, Clock clock, RuleService rules) {
        this.jdbc = jdbc;
        this.audit = audit;
        this.bus = bus;
        this.clock = clock;
        this.rules = rules;
    }

    private record Candidate(long runId, long scenarioId, int version, String status, Boolean partial) {}

    /**
     * Makes the run the active baseline of its scenario, replacing the current one. Setting the current
     * baseline again changes nothing (and is not audited).
     *
     * @throws ApiException 404 for an unknown run; 409 for a run that is not COMPLETED or whose results are
     *     missing or partial
     */
    @Transactional
    public BaselineView set(long runId, AuthenticatedUser user) {
        Candidate run = jdbc.query("""
                        select r.id, v.scenario_id, v.version, r.status, s.partial
                        from runs r
                        join scenario_versions v on v.id = r.scenario_version_id
                        left join run_summary s on s.run_id = r.id
                        where r.id = ?""",
                        (rs, n) -> new Candidate(rs.getLong("id"), rs.getLong("scenario_id"), rs.getInt("version"),
                                rs.getString("status"), (Boolean) rs.getObject("partial")),
                        runId)
                .stream()
                .findFirst()
                .orElseThrow(() -> ApiException.notFound("No run with id " + runId));
        // Two people setting baselines of one scenario at once: the second waits, then replaces the first
        jdbc.queryForObject("select id from scenarios where id = ? for update", Long.class, run.scenarioId());
        Optional<BaselineView> current = active(run.scenarioId());
        if (current.isPresent() && current.get().runId() == runId) {
            return current.get();
        }
        refuseUnlessComparable(run);

        Instant now = clock.instant();
        current.ifPresent(previous -> jdbc.update("update baselines set active = false, replaced_at = ? where id = ?",
                Timestamp.from(now), previous.id()));
        jdbc.update("insert into baselines (scenario_id, run_id, set_by, set_at) values (?, ?, ?, ?)",
                run.scenarioId(), runId, user.id(), Timestamp.from(now));

        Map<String, Object> details = new LinkedHashMap<>();
        details.put("run", runId);
        details.put("scenario", run.scenarioId());
        details.put("version", run.version());
        details.put("previous", current.map(BaselineView::runId).orElse(null));
        audit.record(BASELINE_SET, user.login(), details);
        log.info("Run {} is the baseline of scenario {} (was {})", runId, run.scenarioId(),
                current.map(previous -> "run " + previous.runId()).orElse("none"));
        // D-1: the scenario row is locked above, so no rule can be deleted or added in between
        rules.addDefaultsIfNone(run.scenarioId(), user, now);

        // RT-1: pages of the scenario's runs that are still going redraw their baseline line (after commit)
        jdbc.queryForList("""
                        select r.id from runs r join scenario_versions v on v.id = r.scenario_version_id
                        where v.scenario_id = ? and r.status in ('QUEUED', 'RUNNING', 'CANCELLING')""",
                        Long.class, run.scenarioId())
                .forEach(id -> bus.send(LiveSignal.run(id)));
        return active(run.scenarioId()).orElseThrow();
    }

    /** The scenario's active baseline, if it has one. */
    @Transactional(readOnly = true)
    public Optional<BaselineView> active(long scenarioId) {
        return jdbc.query(VIEW + " where b.scenario_id = ? and b.active", BaselineService::view, scenarioId).stream()
                .findFirst();
    }

    /** Every baseline the scenario had, the active one first, then newest first. */
    @Transactional(readOnly = true)
    public List<BaselineView> history(long scenarioId) {
        Integer found = jdbc.queryForObject("select count(*) from scenarios where id = ?", Integer.class, scenarioId);
        if (found == null || found == 0) {
            throw ApiException.notFound("No scenario with id " + scenarioId);
        }
        return jdbc.query(VIEW + " where b.scenario_id = ? order by b.active desc, b.set_at desc, b.id desc",
                BaselineService::view, scenarioId);
    }

    /** Which of these runs are the active baseline of their scenario (for the run list). */
    @Transactional(readOnly = true)
    public Set<Long> activeRunIds(Collection<Long> runIds) {
        if (runIds.isEmpty()) {
            return Set.of();
        }
        String marks = runIds.stream().map(id -> "?").collect(Collectors.joining(", "));
        return Set.copyOf(jdbc.queryForList("select run_id from baselines where active and run_id in (" + marks + ")",
                Long.class, runIds.toArray()));
    }

    private static void refuseUnlessComparable(Candidate run) {
        if (!"COMPLETED".equals(run.status())) {
            throw ApiException.conflict("Run " + run.runId() + " is " + run.status()
                    + "; only a COMPLETED run can be the baseline.");
        }
        if (run.partial() == null) {
            throw ApiException.conflict("Run " + run.runId() + " has no final results yet (they are stored a few "
                    + "seconds after the run ends, and a run that measured nothing has none), so it cannot be the baseline.");
        }
        if (run.partial()) {
            throw ApiException.conflict("Run " + run.runId() + " has partial results, so it cannot be the baseline. "
                    + "Choose a run whose results are complete.");
        }
    }

    private static BaselineView view(ResultSet rs, int n) throws SQLException {
        Timestamp replaced = rs.getTimestamp("replaced_at");
        return new BaselineView(
                rs.getLong("id"),
                rs.getLong("scenario_id"),
                rs.getLong("run_id"),
                rs.getInt("version"),
                rs.getBoolean("active"),
                rs.getString("set_by"),
                rs.getTimestamp("set_at").toInstant(),
                replaced == null ? null : replaced.toInstant(),
                (Double) rs.getObject("p95"),
                (Double) rs.getObject("p99"),
                rs.getDouble("rps"),
                rs.getDouble("error_rate"));
    }
}
