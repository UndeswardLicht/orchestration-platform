package dev.ltp.control.regression;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

import dev.ltp.control.regression.RegressionDetector.Check;
import dev.ltp.control.regression.RegressionDetector.Decision;
import dev.ltp.control.regression.RegressionDetector.Ended;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;

/**
 * The verdict of a run (US-13), as a pure function. Decision table over metric × operator × tolerance type ×
 * a value at, beyond and inside the limit (TS-6), and the states a run can end in
 * ({@code PENDING → PASS | FAIL | NO_BASELINE | ERROR}; WARN, from confirmation, in {@link ConfirmationTest}).
 */
class RegressionDetectorTest {

    static final Measured BASELINE = new Measured(100.0, 300.0, 40.0, 400.0, 0.004, 20_000);

    static Rule rule(RuleMetric metric, RuleOperator operator, ToleranceType type, double tolerance) {
        return new Rule(metric, operator, type, tolerance, 1);
    }

    static final Rule P95_10_PERCENT = rule(RuleMetric.P95, RuleOperator.LTE, ToleranceType.PERCENT, 10);
    static final Rule ERROR_RATE_1_POINT = rule(RuleMetric.ERROR_RATE, RuleOperator.LTE, ToleranceType.ABSOLUTE, 1);
    static final Rule RPS_5_PERCENT_LESS = rule(RuleMetric.RPS, RuleOperator.GTE, ToleranceType.PERCENT, 5);

    static Measured run(double p95, double errorRate, double rps) {
        return new Measured(p95, 310.0, 41.0, rps, errorRate, 19_000);
    }

    /**
     * One rule, one baseline value, one run value: the limit and the rule's status. Every metric, both
     * operators, both tolerance types, and for each a value exactly at the limit (kept), just beyond it (broken)
     * and well inside it.
     */
    @ParameterizedTest(name = "{0} {1} {2} {3}, baseline {4}, run {5} → limit {6}, {7}")
    @CsvSource({
        // metric, operator, type, tolerance, baseline, actual, limit, status
        "P95,        LTE, PERCENT,  10,    100,    110,     110,    PASS",
        "P95,        LTE, PERCENT,  10,    100,    110.001, 110,    FAIL",
        "P95,        LTE, PERCENT,  10,    100,    90,      110,    PASS",
        "P95,        LTE, PERCENT,  10,    77.4,   85.14,   85.14,  PASS",
        "P95,        GTE, ABSOLUTE, 10,    100,    90,      90,     PASS",
        "P95,        GTE, ABSOLUTE, 10,    100,    89.999,  90,     FAIL",
        "P99,        LTE, ABSOLUTE, 50,    300,    350,     350,    PASS",
        "P99,        LTE, ABSOLUTE, 50,    300,    350.5,   350,    FAIL",
        "P99,        GTE, PERCENT,  20,    300,    240,     240,    PASS",
        "P99,        GTE, PERCENT,  20,    300,    239.9,   240,    FAIL",
        "AVG,        LTE, PERCENT,  0,     40,     40,      40,     PASS",
        "AVG,        LTE, PERCENT,  0,     40,     40.001,  40,     FAIL",
        "AVG,        GTE, PERCENT,  1000,  40,     0,       -360,   PASS",
        "AVG,        LTE, ABSOLUTE, 0,     40,     39,      40,     PASS",
        "ERROR_RATE, LTE, ABSOLUTE, 1,     0.004,  0.014,   0.014,  PASS",
        "ERROR_RATE, LTE, ABSOLUTE, 1,     0.004,  0.0141,  0.014,  FAIL",
        "ERROR_RATE, LTE, ABSOLUTE, 1,     0,      0,       0.01,   PASS",
        "ERROR_RATE, LTE, ABSOLUTE, 0,     0,      0.0001,  0,      FAIL",
        "ERROR_RATE, LTE, ABSOLUTE, 100,   0,      1,       1,      PASS",
        "ERROR_RATE, GTE, ABSOLUTE, 0,     0.01,   0.005,   0.01,   FAIL",
        "RPS,        GTE, PERCENT,  5,     400,    380,     380,    PASS",
        "RPS,        GTE, PERCENT,  5,     400,    379.9,   380,    FAIL",
        "RPS,        GTE, PERCENT,  5,     400,    500,     380,    PASS",
        "RPS,        GTE, ABSOLUTE, 20,    48.7,   28.7,    28.7,   PASS",
        "RPS,        GTE, ABSOLUTE, 20,    48.7,   28.69,   28.7,   FAIL",
        "RPS,        LTE, PERCENT,  50,    400,    600,     600,    PASS",
        "RPS,        LTE, PERCENT,  50,    400,    600.1,   600,    FAIL"
    })
    void decisionTable(RuleMetric metric, RuleOperator operator, ToleranceType type, double tolerance, double baseline,
            double actual, double limit, RuleStatus status) {
        Check check = RegressionDetector.check(rule(metric, operator, type, tolerance), baseline, actual);

        assertThat(check.limit()).isEqualTo(limit);
        assertThat(check.status()).isEqualTo(status);
        assertThat(check.baseline()).isEqualTo(baseline);
        assertThat(check.actual()).isEqualTo(actual);
    }

    @Test
    void theDifferenceIsInTheMetricsUnitAndInPercentOfTheBaseline() {
        Check slower = RegressionDetector.check(P95_10_PERCENT, 80, 104);
        assertThat(slower.diff()).isEqualTo(24);
        assertThat(slower.diffPct()).isCloseTo(30, within(1e-9));

        Check fewer = RegressionDetector.check(RPS_5_PERCENT_LESS, 400, 300);
        assertThat(fewer.diff()).isEqualTo(-100);
        assertThat(fewer.diffPct()).isCloseTo(-25, within(1e-9));

        Check fromZero = RegressionDetector.check(ERROR_RATE_1_POINT, 0, 0.002);
        assertThat(fromZero.diffPct()).as("no percentage of 0").isNull();
        assertThat(fromZero.diff()).isEqualTo(0.002);
    }

    @Test
    void aRunThatKeepsEveryRulePasses() {
        Decision decision = RegressionDetector.decide(Ended.COMPLETED, run(105, 0.01, 390), BASELINE,
                List.of(P95_10_PERCENT, ERROR_RATE_1_POINT, RPS_5_PERCENT_LESS));

        assertThat(decision.verdict()).isEqualTo(Verdict.PASS);
        assertThat(decision.reason()).isNull();
        assertThat(decision.checks()).extracting(Check::rule)
                .as("one check per rule, in the rules' order")
                .containsExactly(P95_10_PERCENT, ERROR_RATE_1_POINT, RPS_5_PERCENT_LESS);
        assertThat(decision.checks()).extracting(Check::status).containsOnly(RuleStatus.PASS);
        assertThat(decision.broken()).isEmpty();
    }

    @Test
    void oneBrokenRuleFailsTheRunAndTheOthersStillShow() {
        // +30 % latency, as the Demo Target's factor 1.3 gives it (sprint exit demo)
        Decision decision = RegressionDetector.decide(Ended.COMPLETED, run(130, 0.004, 400), BASELINE,
                List.of(P95_10_PERCENT, ERROR_RATE_1_POINT));

        assertThat(decision.verdict()).isEqualTo(Verdict.FAIL);
        assertThat(decision.reason()).isNull();
        assertThat(decision.checks()).extracting(Check::status).containsExactly(RuleStatus.FAIL, RuleStatus.PASS);
        Check broken = decision.broken().getFirst();
        assertThat(broken.rule()).isEqualTo(P95_10_PERCENT);
        assertThat(broken.baseline()).isEqualTo(100);
        assertThat(broken.actual()).isEqualTo(130);
        assertThat(broken.limit()).isEqualTo(110);
        assertThat(broken.diffPct()).isCloseTo(30, within(1e-9));
    }

    @Test
    void everyRuleBrokenIsStillOneFail() {
        Decision decision = RegressionDetector.decide(Ended.COMPLETED, run(200, 0.5, 10), BASELINE,
                List.of(P95_10_PERCENT, ERROR_RATE_1_POINT, RPS_5_PERCENT_LESS));

        assertThat(decision.verdict()).isEqualTo(Verdict.FAIL);
        assertThat(decision.broken()).hasSize(3);
    }

    @Test
    void theSameRunAsTheBaselinePasses() {
        assertThat(RegressionDetector.decide(Ended.COMPLETED, BASELINE, BASELINE,
                        List.of(P95_10_PERCENT, ERROR_RATE_1_POINT, RPS_5_PERCENT_LESS, rule(RuleMetric.AVG, RuleOperator.LTE,
                                ToleranceType.PERCENT, 0))).verdict())
                .as("A/A: tolerance 0 is 'no worse than the baseline'")
                .isEqualTo(Verdict.PASS);
    }

    @ParameterizedTest
    @EnumSource(value = Ended.class, names = {"FAILED", "CANCELLED"})
    void aRunThatDidNotCompleteIsAnErrorWhateverItMeasured(Ended ended) {
        Decision decision = RegressionDetector.decide(ended, run(90, 0, 500), BASELINE, List.of(P95_10_PERCENT));

        assertThat(decision.verdict()).isEqualTo(Verdict.ERROR);
        assertThat(decision.reason()).contains(ended == Ended.FAILED ? "FAILED" : "CANCELLED").contains("Only a COMPLETED run");
        assertThat(decision.checks()).isEmpty();
    }

    @Test
    void aRunThatDidNotCompleteIsAnErrorEvenWithoutABaseline() {
        assertThat(RegressionDetector.decide(Ended.FAILED, null, null, List.of()).verdict()).isEqualTo(Verdict.ERROR);
    }

    @Test
    void withoutABaselineThereIsNothingToCompareWith() {
        Decision decision = RegressionDetector.decide(Ended.COMPLETED, run(130, 0, 400), null, List.of(P95_10_PERCENT));

        assertThat(decision.verdict()).isEqualTo(Verdict.NO_BASELINE);
        assertThat(decision.reason()).contains("no baseline yet").contains("Set a COMPLETED run as its baseline");
        assertThat(decision.checks()).isEmpty();
        assertThat(RegressionDetector.decide(Ended.COMPLETED, run(130, 0, 400), null, List.of()).verdict())
                .as("prepared rules or none: without a baseline it is the same")
                .isEqualTo(Verdict.NO_BASELINE);
    }

    @Test
    void aBaselineWithoutRulesIsAnErrorNotAPass() {
        Decision decision = RegressionDetector.decide(Ended.COMPLETED, run(100, 0, 400), BASELINE, List.of());

        assertThat(decision.verdict()).isEqualTo(Verdict.ERROR);
        assertThat(decision.reason()).contains("no threshold rules");
    }

    @Test
    void aRunThatMeasuredNoRequestsCannotBeCompared() {
        for (Measured nothing : new Measured[] {null, Measured.NONE, new Measured(null, null, null, 0.0, 0.0, 0)}) {
            Decision decision = RegressionDetector.decide(Ended.COMPLETED, nothing, BASELINE, List.of(RPS_5_PERCENT_LESS));

            assertThat(decision.verdict()).as(String.valueOf(nothing)).isEqualTo(Verdict.ERROR);
            assertThat(decision.reason()).contains("measured no requests");
        }
    }

    @Test
    void aValueMissingOnEitherSideIsAnErrorNamingTheRule() {
        Measured baselineWithoutP95 = new Measured(null, 300.0, 40.0, 400.0, 0.0, 0);
        Decision noBaselineValue = RegressionDetector.decide(Ended.COMPLETED, run(100, 0, 400), baselineWithoutP95,
                List.of(ERROR_RATE_1_POINT, P95_10_PERCENT));
        assertThat(noBaselineValue.verdict()).isEqualTo(Verdict.ERROR);
        assertThat(noBaselineValue.reason()).contains("baseline run has no p95").contains("p95 <= baseline + 10 %");
        assertThat(noBaselineValue.checks()).as("a verdict is about every rule, or none").isEmpty();

        Measured runWithoutP99 = new Measured(100.0, null, 40.0, 400.0, 0.0, 5);
        Decision noRunValue = RegressionDetector.decide(Ended.COMPLETED, runWithoutP99, BASELINE,
                List.of(rule(RuleMetric.P99, RuleOperator.LTE, ToleranceType.PERCENT, 10)));
        assertThat(noRunValue.verdict()).isEqualTo(Verdict.ERROR);
        assertThat(noRunValue.reason()).startsWith("The run has no p99");
    }

    @Test
    void withoutRunsBeforeARuleThatNeedsTwoRunsOnlyWarns() {
        Rule twoRuns = new Rule(RuleMetric.P95, RuleOperator.LTE, ToleranceType.PERCENT, 10, 2);
        assertThat(RegressionDetector.decide(Ended.COMPLETED, run(110, 0, 400), BASELINE, List.of(twoRuns)).verdict())
                .as("at the limit").isEqualTo(Verdict.PASS);
        assertThat(RegressionDetector.decide(Ended.COMPLETED, run(500, 0, 400), BASELINE, List.of(twoRuns)).verdict())
                .as("broken on the first run of the streak").isEqualTo(Verdict.WARN);
    }
}
