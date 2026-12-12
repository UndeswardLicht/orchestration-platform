package dev.ltp.control.regression;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * Decides a run's verdict (US-13): a pure function of how the run ended, its measured values, the baseline's
 * measured values and the scenario's threshold rules. No Spring, no database, no clock, so the unit tests and
 * the experiments ({@code testing/experiments}, KPI-1) use exactly the code the platform uses.
 *
 * <p>In this order:
 *
 * <ol>
 *   <li>A run that FAILED or was CANCELLED is {@link Verdict#ERROR}: what it measured is not a whole run.
 *   <li>No baseline: {@link Verdict#NO_BASELINE}.
 *   <li>No rules (a scenario with a baseline keeps at least one, US-12, so only a safety net), no requests in
 *       the run's steady window, or a value a rule needs missing on either side: {@link Verdict#ERROR}. A gate
 *       never passes without a real comparison (decision of 11 Dec).
 *   <li>Otherwise every rule is checked ({@link Rule#holds}; a value exactly at the limit keeps the rule):
 *       {@link Verdict#FAIL} if any rule is broken, else {@link Verdict#PASS}.
 * </ol>
 *
 * US-14 adds the runs before as a further input, for confirmation (WARN).
 */
public final class RegressionDetector {

    /** How the run ended. */
    public enum Ended {
        COMPLETED,
        FAILED,
        CANCELLED
    }

    /**
     * How the run did against one rule, in the summary's units.
     *
     * @param diffPct {@code (actual - baseline) / baseline * 100}; {@code null} when the baseline value is 0
     */
    public record Check(Rule rule, double baseline, double actual, double limit, Double diffPct, RuleStatus status) {

        /** {@code actual - baseline}: positive when the run's value is higher. */
        public double diff() {
            return actual - baseline;
        }
    }

    /**
     * The verdict, why the run was not compared ({@code null} when it was), and one check per rule in the
     * rules' order (empty when it was not compared).
     */
    public record Decision(Verdict verdict, String reason, List<Check> checks) {

        public Decision {
            Objects.requireNonNull(verdict);
            checks = List.copyOf(checks);
        }

        static Decision notCompared(Verdict verdict, String reason) {
            return new Decision(verdict, reason, List.of());
        }

        /** The checks whose rule the run broke. */
        public List<Check> broken() {
            return checks.stream().filter(check -> check.status() != RuleStatus.PASS).toList();
        }
    }

    private RegressionDetector() {}

    /**
     * The verdict of a run that ended.
     *
     * @param run what the run measured; {@link Measured#NONE} (or {@code null}) without a stored summary
     * @param baseline what the scenario's active baseline run measured; {@code null} if the scenario has none
     * @param rules the scenario's threshold rules, in the order their results are shown
     */
    public static Decision decide(Ended ended, Measured run, Measured baseline, List<Rule> rules) {
        Objects.requireNonNull(ended);
        Objects.requireNonNull(rules);
        if (ended != Ended.COMPLETED) {
            return Decision.notCompared(Verdict.ERROR, "The run "
                    + (ended == Ended.FAILED ? "FAILED" : "was CANCELLED")
                    + ", so it is not compared with the baseline. Only a COMPLETED run gets PASS or FAIL.");
        }
        if (baseline == null) {
            return Decision.notCompared(Verdict.NO_BASELINE, "The scenario has no baseline yet, so there is nothing to "
                    + "compare with. Set a COMPLETED run as its baseline; the runs after it are compared with it.");
        }
        if (rules.isEmpty()) {
            return Decision.notCompared(Verdict.ERROR, "The scenario has a baseline but no threshold rules, so there is "
                    + "nothing to check. Add a rule on the scenario page.");
        }
        Measured measured = run == null ? Measured.NONE : run;
        if (measured.requests() == 0) {
            return Decision.notCompared(Verdict.ERROR, "The run measured no requests in its steady window (after the "
                    + "warm-up), so it cannot be compared with the baseline.");
        }
        List<Check> checks = new ArrayList<>(rules.size());
        for (Rule rule : rules) {
            Double before = baseline.value(rule.metric());
            Double now = measured.value(rule.metric());
            if (before == null || now == null) {
                return Decision.notCompared(Verdict.ERROR, "The " + (before == null ? "baseline run" : "run") + " has no "
                        + rule.metric().label() + " value (it measured no requests), so the rule \"" + rule.condition()
                        + "\" cannot be checked.");
            }
            checks.add(check(rule, before, now));
        }
        boolean broken = checks.stream().anyMatch(check -> check.status() != RuleStatus.PASS);
        return new Decision(broken ? Verdict.FAIL : Verdict.PASS, null, checks);
    }

    /** One rule against one pair of values. */
    static Check check(Rule rule, double baseline, double actual) {
        Double diffPct = baseline == 0 ? null : (actual - baseline) / baseline * 100;
        RuleStatus status = rule.holds(actual, baseline) ? RuleStatus.PASS : RuleStatus.FAIL;
        return new Check(rule, baseline, actual, rule.limit(baseline), diffPct, status);
    }
}
