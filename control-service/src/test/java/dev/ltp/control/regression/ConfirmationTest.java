package dev.ltp.control.regression;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.ltp.control.regression.RegressionDetector.Check;
import dev.ltp.control.regression.RegressionDetector.Decision;
import dev.ltp.control.regression.RegressionDetector.Earlier;
import dev.ltp.control.regression.RegressionDetector.Ended;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/**
 * Confirmation before FAIL (US-14), as a pure function: a decision table over consecutive runs (TS-6). Each
 * row plays a sequence of runs of one scenario through the detector, as {@link VerdictService} does, feeding
 * every compared run's results into the next one, and lists the verdicts.
 *
 * <p>Tokens: {@code B} a COMPLETED run that breaks "p95 <= baseline + 10 %" (p95 130 against 100), {@code K} one
 * that keeps it (p95 100), {@code E} a run that was not compared (ERROR or NO_BASELINE: no results, skipped),
 * {@code N} a new baseline (the runs before were compared with another one), {@code T} the rule's tolerance
 * changed to 20 % (130 still breaks it), {@code C1}..{@code C5} only its confirmation changed. Changes print
 * {@code |}.
 */
class ConfirmationTest {

    static final long RULE_ID = 31;
    static final Measured BASELINE = RegressionDetectorTest.BASELINE;

    static Rule p95(double tolerance, int confirmRuns) {
        return new Rule(RuleMetric.P95, RuleOperator.LTE, ToleranceType.PERCENT, tolerance, confirmRuns);
    }

    /** Plays the runs and returns the verdicts, e.g. {@code WARN FAIL}; each with its count when asked. */
    static String play(int confirmRuns, String runs, boolean counts) {
        Rule rule = p95(10, confirmRuns);
        List<List<Earlier>> earlier = new ArrayList<>(); // newest run first, against the current baseline
        List<String> shown = new ArrayList<>();
        for (String token : runs.trim().split("\\s+")) {
            switch (token.charAt(0)) {
                case 'B', 'K' -> {
                    int before = RegressionDetector.brokenInARow(RULE_ID, rule, earlier);
                    Decision decision = RegressionDetector.decide(Ended.COMPLETED,
                            RegressionDetectorTest.run(token.equals("B") ? 130 : 100, 0.004, 400), BASELINE, List.of(rule),
                            List.of(before));
                    Check check = decision.checks().getFirst();
                    shown.add(decision.verdict() + (counts ? check.inARow() + "/" + rule.confirmRuns() : ""));
                    earlier.addFirst(List.of(new Earlier(RULE_ID, rule, check.status() != RuleStatus.PASS)));
                }
                case 'E' -> shown.add("ERROR");
                case 'N' -> {
                    earlier.clear();
                    shown.add("|");
                }
                case 'T' -> {
                    rule = p95(20, rule.confirmRuns());
                    shown.add("|");
                }
                case 'C' -> {
                    rule = p95(rule.tolerance(), Integer.parseInt(token.substring(1)));
                    shown.add("|");
                }
                default -> throw new IllegalArgumentException(token);
            }
        }
        return String.join(" ", shown);
    }

    @ParameterizedTest(name = "confirm on {0}: {1} → {2}")
    @CsvSource(delimiter = ';', value = {
        // confirmRuns; runs; verdicts
        // 1 run: the first broken run fails, as before US-14
        "1; B;                 FAIL",
        "1; K B K;             PASS FAIL PASS",
        // The acceptance criterion: confirmation on 2 runs, WARN first, FAIL on the second violation in a row
        "2; B B;               WARN FAIL",
        "2; B B B;             WARN FAIL FAIL",
        "2; K B B K;           PASS WARN FAIL PASS",
        // A run that keeps the rule breaks the streak
        "2; B K B;             WARN PASS WARN",
        "3; B B K B B B;       WARN WARN PASS WARN WARN FAIL",
        // Runs that were not compared are skipped and do not break it (decision of 13 Dec)
        "2; B E B;             WARN ERROR FAIL",
        "3; B E E B E B;       WARN ERROR ERROR WARN ERROR FAIL",
        // A new baseline starts the count again: only runs against the same baseline count
        "2; B N B;             WARN | WARN",
        "2; B N B B;           WARN | WARN FAIL",
        // Changing what the rule checks starts it again (decision of 13 Dec) ...
        "2; B T B;             WARN | WARN",
        "2; B T B B;           WARN | WARN FAIL",
        // ... changing only how many runs it needs does not
        "1; B C2 B;            FAIL | FAIL",
        "2; B C3 B B;          WARN | WARN FAIL",
        "3; B B C2 B;          WARN WARN | FAIL",
        // The most a rule may ask for
        "5; B B B B B;         WARN WARN WARN WARN FAIL",
        "5; B B B B K B B B B B; WARN WARN WARN WARN PASS WARN WARN WARN WARN FAIL"
    })
    void decisionTableOverConsecutiveRuns(int confirmRuns, String runs, String verdicts) {
        assertThat(play(confirmRuns, runs, false)).isEqualTo(verdicts.trim());
    }

    @Test
    void eachResultKeepsOnHowManyRunsInARowItWasBroken() {
        assertThat(play(3, "K B B B B K", true)).isEqualTo("PASS0/3 WARN1/3 WARN2/3 FAIL3/3 FAIL3/3 PASS0/3");
        assertThat(play(1, "B K", true)).isEqualTo("FAIL1/1 PASS0/1");
    }

    @Test
    void anotherRuleBrokenBeforeDoesNotCount() {
        Rule errorRate = new Rule(RuleMetric.ERROR_RATE, RuleOperator.LTE, ToleranceType.ABSOLUTE, 1, 2);
        Rule p95 = p95(10, 2);
        // The run before broke the error-rate rule (id 32) and kept p95 (id 31)
        List<List<Earlier>> earlier = List.of(List.of(new Earlier(RULE_ID, p95, false), new Earlier(32, errorRate, true)));

        assertThat(RegressionDetector.brokenInARow(RULE_ID, p95, earlier)).isZero();
        assertThat(RegressionDetector.brokenInARow(32, errorRate, earlier)).isOne();
    }

    @Test
    void aRuleAddedAfterTheRunsBeforeStartsFromZero() {
        List<List<Earlier>> earlier = List.of(List.of(new Earlier(32, p95(10, 1), true)));

        assertThat(RegressionDetector.brokenInARow(RULE_ID, p95(10, 2), earlier)).isZero();
    }

    @Test
    void theVerdictIsFailIfAnyRuleFailedElseWarnIfAnyWarned() {
        Rule p95 = p95(10, 2);
        Rule errorRate = new Rule(RuleMetric.ERROR_RATE, RuleOperator.LTE, ToleranceType.ABSOLUTE, 1, 1);
        Measured bothBroken = RegressionDetectorTest.run(130, 0.5, 400);

        Decision warnAndFail = RegressionDetector.decide(Ended.COMPLETED, bothBroken, BASELINE, List.of(p95, errorRate),
                List.of(0, 0));
        assertThat(warnAndFail.verdict()).isEqualTo(Verdict.FAIL);
        assertThat(warnAndFail.checks()).extracting(Check::status).containsExactly(RuleStatus.WARN, RuleStatus.FAIL);
        assertThat(warnAndFail.broken()).as("WARN counts as broken").hasSize(2);

        Decision warnOnly = RegressionDetector.decide(Ended.COMPLETED, RegressionDetectorTest.run(130, 0.004, 400), BASELINE,
                List.of(p95, errorRate), List.of(0, 0));
        assertThat(warnOnly.verdict()).isEqualTo(Verdict.WARN);
        assertThat(warnOnly.checks()).extracting(Check::status).containsExactly(RuleStatus.WARN, RuleStatus.PASS);
    }

    @Test
    void aKeptRuleIsPassWhateverCameBefore() {
        Check kept = RegressionDetector.check(p95(10, 2), 100, 100, 1);

        assertThat(kept.status()).isEqualTo(RuleStatus.PASS);
        assertThat(kept.inARow()).isZero();
    }

    @Test
    void theCountsMustMatchTheRules() {
        assertThatThrownBy(() -> RegressionDetector.decide(Ended.COMPLETED, BASELINE, BASELINE, List.of(p95(10, 2)), List.of()))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void sameCheckIgnoresOnlyTheConfirmation() {
        assertThat(RegressionDetector.sameCheck(p95(10, 1), p95(10, 3))).isTrue();
        assertThat(RegressionDetector.sameCheck(p95(10, 1), p95(10.5, 1))).isFalse();
        assertThat(RegressionDetector.sameCheck(p95(10, 1),
                new Rule(RuleMetric.P95, RuleOperator.LTE, ToleranceType.ABSOLUTE, 10, 1))).isFalse();
        assertThat(RegressionDetector.sameCheck(p95(10, 1),
                new Rule(RuleMetric.P99, RuleOperator.LTE, ToleranceType.PERCENT, 10, 1))).isFalse();
    }
}
