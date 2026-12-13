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
 *   <li>Otherwise every rule is checked ({@link Rule#holds}; a value exactly at the limit keeps the rule).
 *       A broken rule is {@link RuleStatus#FAIL} once it was broken on {@link Rule#confirmRuns} runs in a row
 *       (this one and the compared runs right before it, US-14), else {@link RuleStatus#WARN}. The verdict is
 *       {@link Verdict#FAIL} if any rule failed, else {@link Verdict#WARN} if any warned, else
 *       {@link Verdict#PASS}.
 * </ol>
 *
 * <p>The runs before come in as {@link Earlier} results; {@link #brokenInARow} counts them (decisions of 13 Dec):
 * only runs compared with the same baseline count, runs that were not compared (ERROR, NO_BASELINE) are left
 * out without breaking the streak, and an earlier result counts only if it was checked against the same rule
 * unchanged (metric, direction, tolerance type and tolerance), so editing a rule starts its count again.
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
     * @param inARow on how many runs in a row the rule was broken, this one included, at most
     *     {@link Rule#confirmRuns}; 0 when this run kept it
     */
    public record Check(Rule rule, double baseline, double actual, double limit, Double diffPct, RuleStatus status,
            int inARow) {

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

    /**
     * One rule result of a run compared before this one (US-14), with the rule as it was then.
     *
     * @param broken whether that run broke the rule (status WARN or FAIL)
     */
    public record Earlier(long ruleId, Rule rule, boolean broken) {}

    private RegressionDetector() {}

    /**
     * On how many compared runs right before this one the rule was broken without a break: the runs' results
     * newest first, one list per run. Counting stops at the first run that kept the rule, or was not checked
     * against it unchanged (the rule was added later, or edited since); at most {@code confirmRuns - 1}, which
     * is all a decision needs.
     *
     * @param earlier the results of the compared runs before this one, newest run first, all against the same
     *     baseline; runs that were not compared are not in it
     */
    public static int brokenInARow(long ruleId, Rule rule, List<List<Earlier>> earlier) {
        int count = 0;
        for (List<Earlier> results : earlier) {
            if (count >= rule.confirmRuns() - 1) {
                break;
            }
            boolean broken = results.stream()
                    .anyMatch(result -> result.ruleId() == ruleId && sameCheck(result.rule(), rule) && result.broken());
            if (!broken) {
                break;
            }
            count++;
        }
        return count;
    }

    /** The same metric, direction, tolerance type and tolerance; how many runs it needs may differ. */
    static boolean sameCheck(Rule a, Rule b) {
        return a.metric() == b.metric() && a.operator() == b.operator() && a.toleranceType() == b.toleranceType()
                && Double.compare(a.tolerance(), b.tolerance()) == 0;
    }

    /**
     * The verdict of a run that ended.
     *
     * @param run what the run measured; {@link Measured#NONE} (or {@code null}) without a stored summary
     * @param baseline what the scenario's active baseline run measured; {@code null} if the scenario has none
     * @param rules the scenario's threshold rules, in the order their results are shown
     */
    public static Decision decide(Ended ended, Measured run, Measured baseline, List<Rule> rules) {
        return decide(ended, run, baseline, rules, rules.stream().map(rule -> 0).toList());
    }

    /**
     * The verdict of a run that ended, with confirmation (US-14).
     *
     * @param brokenBefore per rule, in the rules' order: on how many compared runs right before this one it was
     *     broken in a row ({@link #brokenInARow})
     */
    public static Decision decide(Ended ended, Measured run, Measured baseline, List<Rule> rules, List<Integer> brokenBefore) {
        Objects.requireNonNull(ended);
        Objects.requireNonNull(rules);
        if (brokenBefore.size() != rules.size()) {
            throw new IllegalArgumentException("one count per rule: " + brokenBefore.size() + " for " + rules.size() + " rules");
        }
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
        for (int i = 0; i < rules.size(); i++) {
            Rule rule = rules.get(i);
            Double before = baseline.value(rule.metric());
            Double now = measured.value(rule.metric());
            if (before == null || now == null) {
                return Decision.notCompared(Verdict.ERROR, "The " + (before == null ? "baseline run" : "run") + " has no "
                        + rule.metric().label() + " value (it measured no requests), so the rule \"" + rule.condition()
                        + "\" cannot be checked.");
            }
            checks.add(check(rule, before, now, brokenBefore.get(i)));
        }
        Verdict verdict = checks.stream().anyMatch(check -> check.status() == RuleStatus.FAIL) ? Verdict.FAIL
                : checks.stream().anyMatch(check -> check.status() == RuleStatus.WARN) ? Verdict.WARN
                : Verdict.PASS;
        return new Decision(verdict, null, checks);
    }

    /** One rule against one pair of values, on its own (no runs before). */
    static Check check(Rule rule, double baseline, double actual) {
        return check(rule, baseline, actual, 0);
    }

    /**
     * One rule against one pair of values: kept is PASS; broken is FAIL once broken on {@code confirmRuns} runs
     * in a row, this one included, else WARN.
     */
    static Check check(Rule rule, double baseline, double actual, int brokenBefore) {
        Double diffPct = baseline == 0 ? null : (actual - baseline) / baseline * 100;
        if (rule.holds(actual, baseline)) {
            return new Check(rule, baseline, actual, rule.limit(baseline), diffPct, RuleStatus.PASS, 0);
        }
        int inARow = Math.min(brokenBefore + 1, rule.confirmRuns());
        RuleStatus status = inARow >= rule.confirmRuns() ? RuleStatus.FAIL : RuleStatus.WARN;
        return new Check(rule, baseline, actual, rule.limit(baseline), diffPct, status, inARow);
    }
}
