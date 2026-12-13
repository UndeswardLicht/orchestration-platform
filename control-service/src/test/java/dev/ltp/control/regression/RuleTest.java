package dev.ltp.control.regression;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.within;

import dev.ltp.control.config.ApiException;
import dev.ltp.control.regression.RuleService.RuleInput;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/**
 * US-12 without a database: the limit a rule sets, whether a value keeps it, the rule in words, and the
 * checks of a request (decision table over metric × operator × tolerance type, boundary values of the tolerance;
 * TS-6). US-13's verdict uses the same {@link Rule#limit} and {@link Rule#holds}.
 */
class RuleTest {

    /** Decision table: metric × operator × tolerance type → limit for a baseline value. */
    @ParameterizedTest(name = "{0} {1} {2} {3} of {4} → limit {5}")
    @CsvSource({
        // LTE adds the tolerance, GTE subtracts it
        "P95, LTE, PERCENT, 10, 80, 88",
        "P95, GTE, PERCENT, 10, 80, 72",
        "P99, LTE, ABSOLUTE, 25, 300, 325",
        "AVG, GTE, ABSOLUTE, 5, 40, 35",
        "RPS, GTE, PERCENT, 5, 200, 190",
        "RPS, LTE, ABSOLUTE, 20, 200, 220",
        // The error rate is a share (0.004 = 0.4 %); its tolerance is in percentage points
        "ERROR_RATE, LTE, ABSOLUTE, 1, 0.004, 0.014",
        "ERROR_RATE, LTE, ABSOLUTE, 0, 0.0, 0.0",
        // Tolerance 0: no worse than the baseline at all
        "P95, LTE, PERCENT, 0, 80, 80",
        "P95, LTE, PERCENT, 1000, 80, 880"
    })
    void theLimitIsTheBaselineMovedByTheToleranceInTheOperatorsDirection(
            RuleMetric metric, RuleOperator operator, ToleranceType type, double tolerance, double baseline, double limit) {
        assertThat(new Rule(metric, operator, type, tolerance, 1).limit(baseline)).isCloseTo(limit, within(1e-9));
    }

    @Test
    void aValueOnTheLimitKeepsTheRuleOneStepBeyondBreaksIt() {
        Rule latency = new Rule(RuleMetric.P95, RuleOperator.LTE, ToleranceType.PERCENT, 10, 1);
        assertThat(latency.holds(88.0, 80)).as("on the limit").isTrue();
        assertThat(latency.holds(88.001, 80)).isFalse();
        assertThat(latency.holds(50, 80)).as("faster is fine").isTrue();

        Rule throughput = new Rule(RuleMetric.RPS, RuleOperator.GTE, ToleranceType.PERCENT, 5, 1);
        assertThat(throughput.holds(190.0, 200)).as("on the limit").isTrue();
        assertThat(throughput.holds(189.999, 200)).isFalse();
        assertThat(throughput.holds(400, 200)).as("more throughput is fine").isTrue();
    }

    @ParameterizedTest(name = "{4}")
    @CsvSource({
        "P95, LTE, PERCENT, 10, p95 <= baseline + 10 %",
        "P99, LTE, ABSOLUTE, 25.5, p99 <= baseline + 25.5 ms",
        "AVG, LTE, ABSOLUTE, 1000000, avg <= baseline + 1000000 ms",
        "ERROR_RATE, LTE, ABSOLUTE, 1, error rate <= baseline + 1 pp",
        "RPS, GTE, PERCENT, 5, rps >= baseline - 5 %",
        "RPS, GTE, ABSOLUTE, 20, rps >= baseline - 20 req/s",
        "P95, LTE, PERCENT, 0, p95 <= baseline + 0 %"
    })
    void theConditionSaysTheRuleInWords(RuleMetric metric, RuleOperator operator, ToleranceType type, double tolerance, String text) {
        assertThat(new Rule(metric, operator, type, tolerance, 1).condition()).isEqualTo(text);
    }

    @Test
    void theDefaultRulesAreP95Plus10PercentAndErrorRatePlus1Point() {
        assertThat(Rule.DEFAULTS).extracting(Rule::condition)
                .containsExactly("p95 <= baseline + 10 %", "error rate <= baseline + 1 pp");
    }

    // --- Request checks (boundary values, TS-6) ----------------------------------------------------------

    @ParameterizedTest(name = "{0} {1} {2}: allowed")
    @CsvSource({
        "P95, PERCENT, 0",
        "P95, PERCENT, 1000",
        "P99, ABSOLUTE, 1000000",
        "RPS, ABSOLUTE, 1000000",
        "ERROR_RATE, ABSOLUTE, 0",
        "ERROR_RATE, ABSOLUTE, 100"
    })
    void toleranceBoundariesAreAllowed(String metric, String type, double tolerance) {
        Rule rule = RuleService.validate(new RuleInput(metric, "LTE", type, tolerance, null), 1);
        assertThat(rule.tolerance()).isEqualTo(tolerance);
    }

    @ParameterizedTest(name = "{0} {1} {2}: {3}")
    @CsvSource(
            delimiter = '|',
            value = {
                "P95 | PERCENT | -0.001 | The tolerance must be a number from 0 up (0 = no worse than the baseline at all).",
                "P95 | PERCENT | 1000.001 | The tolerance must be at most 1000 (percent of the baseline).",
                "P99 | ABSOLUTE | 1000000.001 | The tolerance must be at most 1000000 (ms).",
                "RPS | ABSOLUTE | 1000001 | The tolerance must be at most 1000000 (requests per second).",
                "ERROR_RATE | ABSOLUTE | 100.001 | The tolerance must be at most 100 (percentage points).",
                "AVG | ABSOLUTE | NaN | The tolerance must be a number from 0 up (0 = no worse than the baseline at all).",
                "AVG | ABSOLUTE | Infinity | The tolerance must be a number from 0 up (0 = no worse than the baseline at all)."
            })
    void toleranceOutsideItsRangeIsRefusedNamingTheField(String metric, String type, double tolerance, String message) {
        assertThatThrownBy(() -> RuleService.validate(new RuleInput(metric, "LTE", type, tolerance, null), 1))
                .isInstanceOfSatisfying(ApiException.class, e -> assertThat(e.fieldErrors()).containsExactly(
                        java.util.Map.entry("tolerance", message)));
    }

    @Test
    void everyWrongFieldIsNamedAtOnce() {
        assertThatThrownBy(() -> RuleService.validate(new RuleInput("P90", "LT", null, null, null), 1))
                .isInstanceOfSatisfying(ApiException.class, e -> assertThat(e.fieldErrors())
                        .containsEntry("metric", "'P90' is not one of P95, P99, AVG, ERROR_RATE, RPS.")
                        .containsEntry("operator", "'LT' is not one of LTE, GTE.")
                        .containsEntry("toleranceType", "Choose one of PERCENT, ABSOLUTE.")
                        .containsEntry("tolerance", "Enter a tolerance: a number from 0 up.")
                        .hasSize(4));
    }

    @Test
    void theErrorRateTakesPointsOnly() {
        assertThatThrownBy(() -> RuleService.validate(new RuleInput("ERROR_RATE", "LTE", "PERCENT", 10.0, null), 1))
                .isInstanceOfSatisfying(ApiException.class, e -> assertThat(e.fieldErrors()).containsOnlyKeys("toleranceType")
                        .extractingByKey("toleranceType")
                        .asString()
                        .startsWith("The error rate takes ABSOLUTE only"));
    }

    @Test
    void enumNamesAreExactButSurroundingSpacesAreIgnored() {
        assertThat(RuleService.validate(new RuleInput(" P95 ", "LTE", "PERCENT", 10.0, null), 1).metric()).isEqualTo(RuleMetric.P95);
        assertThatThrownBy(() -> RuleService.validate(new RuleInput("p95", "LTE", "PERCENT", 10.0, null), 1))
                .isInstanceOfSatisfying(ApiException.class, e -> assertThat(e.fieldErrors()).containsOnlyKeys("metric"));
    }

    @ParameterizedTest
    @CsvSource({"0", "6", "-1"})
    void confirmationOutsideOneToFiveIsRefused(int confirmRuns) {
        assertThatThrownBy(() -> RuleService.validate(new RuleInput("P95", "LTE", "PERCENT", 10.0, confirmRuns), 1))
                .isInstanceOfSatisfying(ApiException.class, e -> assertThat(e.fieldErrors()).containsExactly(java.util.Map.entry(
                        "confirmRuns", "Confirmation must be a whole number from 1 to 5 (1 = the first broken run fails).")));
    }

    @Test
    void confirmationLeftOutTakesTheGivenValue() {
        assertThat(RuleService.validate(new RuleInput("P95", "LTE", "PERCENT", 10.0, null), 1).confirmRuns()).isEqualTo(1);
        assertThat(RuleService.validate(new RuleInput("P95", "LTE", "PERCENT", 10.0, null), 3).confirmRuns()).isEqualTo(3);
        assertThat(RuleService.validate(new RuleInput("P95", "LTE", "PERCENT", 10.0, 5), 3).confirmRuns()).isEqualTo(5);
    }

    @Test
    void theDescriptionNamesTheConfirmationOnlyAboveOne() {
        Rule rule = new Rule(RuleMetric.P95, RuleOperator.LTE, ToleranceType.PERCENT, 10, 1);
        assertThat(rule.described()).isEqualTo("p95 <= baseline + 10 %");
        assertThat(new Rule(RuleMetric.P95, RuleOperator.LTE, ToleranceType.PERCENT, 10, 2).described())
                .isEqualTo("p95 <= baseline + 10 %, fails on 2 runs in a row");
    }
}
