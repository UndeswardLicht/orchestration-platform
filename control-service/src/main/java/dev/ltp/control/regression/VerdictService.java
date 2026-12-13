package dev.ltp.control.regression;

import dev.ltp.control.live.LiveBus;
import dev.ltp.control.live.LiveSignal;
import dev.ltp.control.regression.RegressionDetector.Check;
import dev.ltp.control.regression.RegressionDetector.Decision;
import dev.ltp.control.regression.RegressionDetector.Earlier;
import dev.ltp.control.regression.RegressionDetector.Ended;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Computes and stores the verdict of runs that ended (US-13), and reads it back. {@link VerdictWatch} asks
 * every half second for the ended runs that are still {@link Verdict#PENDING} (decision of 11 Dec: a short
 * check, not an event, so a restart or a second Control Service instance loses nothing).
 *
 * <p>A COMPLETED run waits for its summary, which the aggregator stores about a second after the end (US-10);
 * the verdict is computed once from that first stored summary and never changes (decision D-2 of 11 Dec), and
 * a later recompute of the summary (a late worker report, ADR-0026) is only logged. A COMPLETED run without
 * any summary {@link #SUMMARY_WAIT} after its end measured nothing, and gets ERROR. A FAILED or CANCELLED run
 * gets ERROR at once. Nothing of this is on the ingest path (RT-4).
 *
 * <p>The verdict, its rule results (a copy of each rule as it was checked) and {@code runs.verdict} are
 * written in one transaction, which also announces the run on the live bus, so the open run page gets the
 * verdict through the run's {@code status}/{@code summary} event (RT-1). Each verdict logs its KPI-4 time: from
 * the latest report of the run's workers to the verdict.
 */
@Service
public class VerdictService {

    /** How long a COMPLETED run's verdict waits for a summary before the run counts as having measured nothing. */
    static final Duration SUMMARY_WAIT = Duration.ofSeconds(10);

    /** At most this many runs per pass; the rest come in the next one. */
    static final int BATCH = 50;

    private static final Logger log = LoggerFactory.getLogger(VerdictService.class);

    private static final String MEASURED = "s.p95, s.p99, s.mean, s.rps, s.error_rate, s.reqs";

    private record PendingRun(Ended ended, Instant finishedAt, long scenarioId, boolean hasSummary) {}

    private record ActiveBaseline(long id, Measured measured) {}

    private record StoredRule(long id, Rule rule) {}

    private final JdbcTemplate jdbc;
    private final LiveBus bus;

    VerdictService(JdbcTemplate jdbc, LiveBus bus) {
        this.jdbc = jdbc;
        this.bus = bus;
    }

    /** Ended runs whose verdict is still PENDING, oldest first. */
    @Transactional(readOnly = true)
    public List<Long> pending() {
        return jdbc.queryForList("""
                        select id from runs
                        where verdict = 'PENDING' and status in ('COMPLETED', 'FAILED', 'CANCELLED')
                        order by id limit ?""",
                Long.class, BATCH);
    }

    /**
     * Computes and stores the run's verdict at {@code now}, if it is due: the run has ended, its verdict is still
     * PENDING, and a COMPLETED run has its summary (or waited {@link #SUMMARY_WAIT} for it). A run that another
     * transaction holds is left for the next pass.
     *
     * @return the verdict stored now; empty if none was due
     */
    @Transactional
    public Optional<Verdict> decide(long runId, Instant now) {
        PendingRun run = lockPending(runId).orElse(null);
        if (run == null) {
            return Optional.empty();
        }
        if (run.ended() == Ended.COMPLETED && !run.hasSummary() && now.isBefore(run.finishedAt().plus(SUMMARY_WAIT))) {
            return Optional.empty();
        }
        // The scenario's baseline and rules stay as read until the verdict is stored: setting a baseline and
        // changing a rule lock the scenario row for update (US-11, US-12)
        jdbc.query("select id from scenarios where id = ? for share", rs -> {}, run.scenarioId());
        ActiveBaseline baseline = baseline(run.scenarioId()).orElse(null);
        List<StoredRule> rules = rules(run.scenarioId());
        Measured measured = run.hasSummary() ? measured(runId) : Measured.NONE;
        List<List<Earlier>> earlier = baseline == null ? List.of() : earlier(runId, baseline.id(), rules);
        List<Integer> brokenBefore = rules.stream()
                .map(stored -> RegressionDetector.brokenInARow(stored.id(), stored.rule(), earlier))
                .toList();

        Decision decision = RegressionDetector.decide(run.ended(), measured, baseline == null ? null : baseline.measured(),
                rules.stream().map(StoredRule::rule).toList(), brokenBefore);
        Instant lastReport = lastReport(runId);
        Long baselineId = baseline != null && run.ended() == Ended.COMPLETED && decision.verdict() != Verdict.NO_BASELINE
                ? baseline.id() : null;
        store(runId, decision, baselineId, rules, lastReport, now);
        bus.send(LiveSignal.run(runId));

        String kpi4 = lastReport == null ? "no worker report" : Duration.between(lastReport, now).toMillis() + " ms after the last worker report";
        if (decision.verdict().compared()) {
            log.info("Run {} verdict {}: {} of {} rule(s) kept, against baseline {}; {} (KPI-4)",
                    runId, decision.verdict(), decision.checks().size() - decision.broken().size(), decision.checks().size(),
                    baselineId, kpi4);
            decision.broken().forEach(check -> log.info("Run {} broke \"{}\": baseline {}, actual {}, limit {}; {} of {} run(s) in a row",
                    runId, check.rule().condition(), check.baseline(), check.actual(), check.limit(), check.inARow(),
                    check.rule().confirmRuns()));
        } else {
            log.info("Run {} verdict {}: {}; {} (KPI-4)", runId, decision.verdict(), decision.reason(), kpi4);
        }
        return Optional.of(decision.verdict());
    }

    /** The run's stored verdict; empty while it is PENDING, and for runs that ended before verdicts existed. */
    @Transactional(readOnly = true)
    public Optional<VerdictView> view(long runId) {
        List<VerdictView.RuleResult> results = jdbc.query("""
                        select rule_id, metric, operator, tolerance_type, tolerance, baseline_value, actual_value,
                               limit_value, diff_pct, status, confirm_runs, in_a_row
                        from verdict_rule_results where run_id = ? order by id""",
                (rs, n) -> result(rs), runId);
        return jdbc.query("""
                        select v.verdict, v.reason, v.baseline_id, b.run_id as baseline_run_id, v.last_report_at, v.computed_at
                        from verdicts v left join baselines b on b.id = v.baseline_id
                        where v.run_id = ?""",
                (rs, n) -> new VerdictView(
                        Verdict.valueOf(rs.getString("verdict")),
                        rs.getString("reason"),
                        (Long) rs.getObject("baseline_id"),
                        (Long) rs.getObject("baseline_run_id"),
                        instant(rs, "last_report_at"),
                        rs.getTimestamp("computed_at").toInstant(),
                        results),
                runId).stream().findFirst();
    }

    // --- Internals ------------------------------------------------------------------------------------

    private Optional<PendingRun> lockPending(long runId) {
        return jdbc.query("""
                        select r.status, r.finished_at, v.scenario_id,
                               exists (select from run_summary s where s.run_id = r.id) as has_summary
                        from runs r join scenario_versions v on v.id = r.scenario_version_id
                        where r.id = ? and r.verdict = 'PENDING' and r.status in ('COMPLETED', 'FAILED', 'CANCELLED')
                        for update of r skip locked""",
                (rs, n) -> new PendingRun(
                        Ended.valueOf(rs.getString("status")),
                        rs.getTimestamp("finished_at").toInstant(),
                        rs.getLong("scenario_id"),
                        rs.getBoolean("has_summary")),
                runId).stream().findFirst();
    }

    private Optional<ActiveBaseline> baseline(long scenarioId) {
        return jdbc.query("""
                        select b.id, s.run_id is not null as has_summary, %s
                        from baselines b left join run_summary s on s.run_id = b.run_id
                        where b.scenario_id = ? and b.active""".formatted(MEASURED),
                (rs, n) -> new ActiveBaseline(rs.getLong("id"), rs.getBoolean("has_summary") ? measured(rs) : Measured.NONE),
                scenarioId).stream().findFirst();
    }

    private List<StoredRule> rules(long scenarioId) {
        return jdbc.query("""
                        select id, metric, operator, tolerance_type, tolerance, confirm_runs
                        from rules where scenario_id = ? order by created_at, id""",
                (rs, n) -> new StoredRule(rs.getLong("id"), new Rule(
                        RuleMetric.valueOf(rs.getString("metric")),
                        RuleOperator.valueOf(rs.getString("operator")),
                        ToleranceType.valueOf(rs.getString("tolerance_type")),
                        rs.getDouble("tolerance"),
                        rs.getInt("confirm_runs"))),
                scenarioId);
    }

    /**
     * The rule results of the compared runs before this one against the same baseline, newest run first, as many
     * runs as the rule that needs the most runs in a row can use (US-14). "Before" is by run id, the order in
     * which runs were started. Runs that were not compared (ERROR, NO_BASELINE) have no verdict with this baseline,
     * so they are skipped without breaking a streak (decision of 13 Dec).
     */
    private List<List<Earlier>> earlier(long runId, long baselineId, List<StoredRule> rules) {
        int runs = rules.stream().mapToInt(stored -> stored.rule().confirmRuns()).max().orElse(1) - 1;
        if (runs <= 0) {
            return List.of();
        }
        Map<Long, List<Earlier>> byRun = new LinkedHashMap<>();
        jdbc.query("""
                        select vr.run_id, vr.rule_id, vr.metric, vr.operator, vr.tolerance_type, vr.tolerance, vr.confirm_runs,
                               vr.status
                        from verdict_rule_results vr
                        where vr.run_id in (select v.run_id from verdicts v
                                            where v.baseline_id = ? and v.verdict in ('PASS', 'WARN', 'FAIL') and v.run_id < ?
                                            order by v.run_id desc limit ?)
                        order by vr.run_id desc, vr.id""",
                (ResultSet rs) -> {
                    byRun.computeIfAbsent(rs.getLong("run_id"), id -> new ArrayList<>()).add(new Earlier(
                            rs.getLong("rule_id"),
                            new Rule(RuleMetric.valueOf(rs.getString("metric")),
                                    RuleOperator.valueOf(rs.getString("operator")),
                                    ToleranceType.valueOf(rs.getString("tolerance_type")),
                                    rs.getDouble("tolerance"),
                                    rs.getInt("confirm_runs")),
                            !RuleStatus.PASS.name().equals(rs.getString("status"))));
                },
                baselineId, runId, runs);
        return List.copyOf(byRun.values());
    }

    private Measured measured(long runId) {
        return jdbc.query("select " + MEASURED + " from run_summary s where s.run_id = ?", (rs, n) -> measured(rs), runId)
                .stream().findFirst().orElse(Measured.NONE);
    }

    /**
     * The latest second a worker of the run sent, or end of a segment (or of an attempt of one) it reported;
     * {@code null} if there was none.
     */
    private Instant lastReport(long runId) {
        Timestamp last = jdbc.queryForObject("""
                        select greatest(
                            (select max(m.received_at) from metric_points m where m.run_id = ?),
                            (select max(s.finished_at) from run_segments s where s.run_id = ?),
                            (select max(a.ended_at) from run_segment_attempts a
                             join run_segments s on s.id = a.run_segment_id where s.run_id = ?)) as last_report""",
                Timestamp.class, runId, runId, runId);
        return last == null ? null : last.toInstant();
    }

    private void store(long runId, Decision decision, Long baselineId, List<StoredRule> rules, Instant lastReport, Instant now) {
        jdbc.update("""
                        insert into verdicts (run_id, verdict, baseline_id, reason, last_report_at, computed_at)
                        values (?, ?, ?, ?, ?, ?)""",
                runId, decision.verdict().name(), baselineId, decision.reason(),
                lastReport == null ? null : Timestamp.from(lastReport), Timestamp.from(now));
        List<Check> checks = decision.checks();
        for (int i = 0; i < checks.size(); i++) {
            Check check = checks.get(i);
            Rule rule = check.rule();
            jdbc.update("""
                            insert into verdict_rule_results (run_id, rule_id, metric, operator, tolerance_type, tolerance,
                                                              baseline_value, actual_value, limit_value, diff_pct, status,
                                                              confirm_runs, in_a_row)
                            values (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)""",
                    runId, rules.get(i).id(), rule.metric().name(), rule.operator().name(), rule.toleranceType().name(),
                    rule.tolerance(), check.baseline(), check.actual(), check.limit(), check.diffPct(), check.status().name(),
                    rule.confirmRuns(), check.inARow());
        }
        jdbc.update("update runs set verdict = ? where id = ?", decision.verdict().name(), runId);
    }

    private static Measured measured(ResultSet rs) throws SQLException {
        return new Measured(number(rs, "p95"), number(rs, "p99"), number(rs, "mean"), number(rs, "rps"),
                number(rs, "error_rate"), rs.getLong("reqs"));
    }

    private static VerdictView.RuleResult result(ResultSet rs) throws SQLException {
        Rule rule = new Rule(
                RuleMetric.valueOf(rs.getString("metric")),
                RuleOperator.valueOf(rs.getString("operator")),
                ToleranceType.valueOf(rs.getString("tolerance_type")),
                rs.getDouble("tolerance"),
                rs.getInt("confirm_runs"));
        double baseline = rs.getDouble("baseline_value");
        double actual = rs.getDouble("actual_value");
        return new VerdictView.RuleResult(
                rs.getLong("rule_id"),
                rule.metric(),
                rule.operator(),
                rule.toleranceType(),
                rule.tolerance(),
                rule.condition(),
                baseline,
                actual,
                rs.getDouble("limit_value"),
                actual - baseline,
                number(rs, "diff_pct"),
                RuleStatus.valueOf(rs.getString("status")),
                rule.confirmRuns(),
                rs.getInt("in_a_row"));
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
