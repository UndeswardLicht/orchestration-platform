package dev.ltp.control.regression;

import java.math.BigDecimal;
import java.util.List;

/**
 * What a threshold rule checks (US-12), without storage or users: "the run's {@code metric} is
 * {@code operator} the baseline's value moved by {@code tolerance}". The verdict (US-13) computes the limit
 * with {@link #limit}; the API, the audit log and the UI show {@link #condition}.
 *
 * <p>The ranges match the database's CHECKs ({@code rules_tolerance_ck}, {@code rules_error_rate_ck}):
 * 0 … 1000 percent, 0 … 100 percentage points for the error rate, 0 … 1 000 000 otherwise. A tolerance of 0 means "no worse than the baseline at all".
 *
 * @param confirmRuns consecutive violating runs before FAIL (US-14); 1 = the first violation fails
 */
public record Rule(RuleMetric metric, RuleOperator operator, ToleranceType toleranceType, double tolerance, int confirmRuns) {

    /** Largest {@link ToleranceType#PERCENT} tolerance: ten times the baseline. */
    public static final double MAX_PERCENT = 1000;

    /** Largest error-rate tolerance, in percentage points. */
    public static final double MAX_POINTS = 100;

    /** Most runs in a row a rule may ask for before FAIL (US-14; {@code rules_confirm_runs_ck}). */
    public static final int MAX_CONFIRM_RUNS = 5;

    /** Largest other {@link ToleranceType#ABSOLUTE} tolerance (ms or requests per second). */
    public static final double MAX_ABSOLUTE = 1_000_000;

    /**
     * The rules a scenario gets when its first baseline is set and it has none (decision D-1 of 11 Dec): p95 at
     * most 10 % above the baseline, error rate at most 1 percentage point above it.
     */
    public static final List<Rule> DEFAULTS = List.of(
            new Rule(RuleMetric.P95, RuleOperator.LTE, ToleranceType.PERCENT, 10, 1),
            new Rule(RuleMetric.ERROR_RATE, RuleOperator.LTE, ToleranceType.ABSOLUTE, 1, 1));

    /** The largest tolerance allowed for this metric and tolerance type. */
    public static double maxTolerance(RuleMetric metric, ToleranceType type) {
        if (type == ToleranceType.PERCENT) {
            return MAX_PERCENT;
        }
        return metric == RuleMetric.ERROR_RATE ? MAX_POINTS : MAX_ABSOLUTE;
    }

    /**
     * The value a run must stay at or below ({@code LTE}) or at or above ({@code GTE}), given the baseline's
     * value of the metric in the summary's own unit (ms, requests per second, or the error rate as a share
     * from 0 to 1).
     *
     * <p>Computed in decimal, then rounded once to the nearest {@code double}: {@code 100 * 1.1} in binary
     * floating point is {@code 110.00000000000001}, which would make a run of exactly 110 ms break
     * "p95 &lt;= baseline + 10 %".
     */
    public double limit(double baseline) {
        BigDecimal base = BigDecimal.valueOf(baseline);
        BigDecimal by = BigDecimal.valueOf(tolerance);
        BigDecimal delta = switch (toleranceType) {
            case PERCENT -> base.multiply(by).movePointLeft(2);
            // The error rate is stored as a share; its tolerance is in percentage points
            case ABSOLUTE -> metric == RuleMetric.ERROR_RATE ? by.movePointLeft(2) : by;
        };
        return (operator == RuleOperator.LTE ? base.add(delta) : base.subtract(delta)).doubleValue();
    }

    /**
     * Whether a run's value keeps the rule against this baseline value (both in the summary's units). A value
     * exactly at the limit keeps it. The comparison is the one the database's {@code
     * verdict_rule_results_status_limit_ck} makes on the stored numbers.
     */
    public boolean holds(double actual, double baseline) {
        double limit = limit(baseline);
        return operator == RuleOperator.LTE ? actual <= limit : actual >= limit;
    }

    /** The rule in words, e.g. {@code p95 <= baseline + 10 %} or {@code rps >= baseline - 20 req/s}. */
    public String condition() {
        String unit = toleranceType == ToleranceType.PERCENT ? "%" : metric.absoluteUnit();
        String sign = operator == RuleOperator.LTE ? "+" : "-";
        return metric.label() + " " + operator.symbol() + " baseline " + sign + " " + number(tolerance) + " " + unit;
    }

    /**
     * The condition and, when it asks for more than one run, the confirmation, e.g. {@code p95 <= baseline + 10 %,
     * fails on 2 runs in a row}; the audit log and the logs show this.
     */
    public String described() {
        return confirmRuns == 1 ? condition() : condition() + ", fails on " + confirmRuns + " runs in a row";
    }

    private static String number(double value) {
        return BigDecimal.valueOf(value).stripTrailingZeros().toPlainString();
    }
}
