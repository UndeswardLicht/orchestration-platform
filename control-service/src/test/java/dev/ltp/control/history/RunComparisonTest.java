package dev.ltp.control.history;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

import dev.ltp.control.history.RunComparison.Change;
import dev.ltp.control.history.RunComparison.Code;
import dev.ltp.control.history.RunComparison.Difference;
import dev.ltp.control.history.RunComparison.Point;
import dev.ltp.control.history.RunComparison.Side;
import dev.ltp.control.regression.RuleMetric;
import dev.ltp.control.run.LoadProfile;
import dev.ltp.control.run.RunResults;
import dev.ltp.control.run.RunSource;
import dev.ltp.control.run.RunStatus;
import dev.ltp.control.run.RunSummary;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/**
 * US-19: the pure comparison of two runs. Differences as a decision table per metric (direction, the 5 % and 0.1
 * point limits as boundaries, zero and missing values), every warning on its own, and the p95 overlay by elapsed second.
 */
class RunComparisonTest {

    static final Instant START = Instant.parse("2026-12-01T10:00:03Z");

    // --- Differences ---------------------------------------------------------------------------------

    @ParameterizedTest(name = "{0}: {1} -> {2} is {3} ({4} %)")
    @CsvSource({
        // lower is better; 5 % is the first notable difference
        "P95, 100, 105, WORSE, 5",
        "P95, 100, 104.99, SAME, 4.99",
        "P95, 100, 95, BETTER, -5",
        "P95, 100, 95.01, SAME, -4.99",
        "P95, 77.4, 81.27, WORSE, 5",
        "P99, 300, 330, WORSE, 10",
        "AVG, 40, 30, BETTER, -25",
        "P95, 100, 100, SAME, 0",
        // higher is better
        "RPS, 400, 420, BETTER, 5",
        "RPS, 400, 380, WORSE, -5",
        "RPS, 400, 380.1, SAME, -4.975",
        // the error rate by percentage points, whatever the percentage
        "ERROR_RATE, 0.002, 0.003, WORSE, 50",
        "ERROR_RATE, 0.002, 0.00299, SAME, 49.5",
        "ERROR_RATE, 0.003, 0.002, BETTER, -33.333333",
        "ERROR_RATE, 0.5, 0.5005, SAME, 0.1",
        // from zero there is no percentage
        "ERROR_RATE, 0, 0.001, WORSE,",
        "ERROR_RATE, 0, 0.0009, SAME,",
        "ERROR_RATE, 0, 0, SAME,",
        "P95, 0, 3, WORSE,",
        "RPS, 0, 3, BETTER,",
        "P95, 0, 0, SAME,",
        // to zero there is
        "RPS, 400, 0, WORSE, -100",
        "ERROR_RATE, 0.01, 0, BETTER, -100",
    })
    void aDifferenceHasAValueAPercentageAndADirection(RuleMetric metric, double a, double b, Change change, Double pct) {
        Difference difference = RunComparison.difference(metric, a, b);

        assertThat(difference.change()).isEqualTo(change);
        assertThat(difference.diff()).isCloseTo(b - a, within(1e-12));
        if (pct == null) {
            assertThat(difference.diffPct()).isNull();
        } else {
            assertThat(difference.diffPct()).isCloseTo(pct, within(1e-5));
        }
    }

    @Test
    void aMissingValueHasNoDifference() {
        assertThat(RunComparison.difference(RuleMetric.P95, null, 80.0))
                .isEqualTo(new Difference(RuleMetric.P95, null, 80.0, null, null, Change.UNKNOWN));
        assertThat(RunComparison.difference(RuleMetric.P95, 80.0, null))
                .isEqualTo(new Difference(RuleMetric.P95, 80.0, null, null, null, Change.UNKNOWN));
        assertThat(RunComparison.difference(RuleMetric.P95, null, null).change()).isEqualTo(Change.UNKNOWN);
    }

    @Test
    void theMetricsComeInAFixedOrderFromTheRunsOwnSummaries() {
        RunComparison compared = compare(new Setup(1), new Setup(2));

        assertThat(compared.metrics()).extracting(Difference::metric)
                .containsExactly(RuleMetric.P95, RuleMetric.P99, RuleMetric.ERROR_RATE, RuleMetric.RPS, RuleMetric.AVG);
        assertThat(compared.metrics()).extracting(Difference::a).containsExactly(80.0, 240.0, 0.002, 400.0, 50.0);
        assertThat(compared.metrics()).extracting(Difference::change).containsOnly(Change.SAME);
        assertThat(compared.metrics()).extracting(Difference::diff).containsOnly(0.0);
    }

    // --- Warnings ------------------------------------------------------------------------------------

    @Test
    void runsSetUpTheSameWayHaveNoWarnings() {
        assertThat(compare(new Setup(1), new Setup(2)).warnings()).isEmpty();
    }

    @Test
    void everyDifferenceInTheSetUpIsNamedWithBothValues() {
        Setup version = new Setup(2);
        version.version = 4;
        warns(version, Code.SCENARIO_VERSION, "Run 1 ran version 3 of the script, run 2 version 4.");

        Setup vus = new Setup(2);
        vus.profile = new LoadProfile.ConstantVus(1);
        warns(vus, Code.LOAD, "Run 1 had a load of 400 VUs, run 2 had a load of 1 VU.");

        Setup rate = new Setup(2);
        rate.profile = new LoadProfile.ConstantArrivalRate(50, 10, null);
        warns(rate, Code.LOAD, "run 2 had a load of 50 iterations/s (10 to 10 VUs).");

        Setup duration = new Setup(2);
        duration.durationSec = 120;
        warns(duration, Code.DURATION, "Run 1 was planned for 60 s, run 2 was planned for 120 s.");

        Setup workers = new Setup(2);
        workers.workers = 1;
        warns(workers, Code.WORKERS, "Run 1 ran on 4 workers, run 2 ran on 1 worker.");

        Setup warmup = new Setup(2);
        warmup.warmupSec = null;
        warns(warmup, Code.WARM_UP, "Run 1 had a warm-up of 10 s, run 2 had a warm-up of unknown size.");

        Setup cap = new Setup(2);
        cap.rpsLimit = 500;
        warns(cap, Code.LIMITS, "Run 1 had a request rate cap of 1000 requests/s, run 2 had a request rate cap of 500 requests/s.");

        Setup cpus = new Setup(2);
        cpus.k6Cpus = new BigDecimal("0.50");
        warns(cpus, Code.LIMITS, "Run 1 gave each k6 container 1 CPU and 512 MB, run 2 gave each k6 container 0.5 CPU and 512 MB.");
    }

    /** RT-2: a VIEWER does not see all of a target URL, so the warning must not repeat it. */
    @Test
    void anotherTargetIsNamedWithoutItsUrl() {
        Setup other = new Setup(2);
        other.targetUrl = "http://user:secret@shop.example.test/?token=abc";
        warns(other, Code.TARGET, "The two runs had different target URLs.");
        assertThat(compare(new Setup(1), other).warnings().getFirst().message()).doesNotContain("secret", "token", "shop");
    }

    @Test
    void theSameSettingsWrittenDifferentlyAreNoDifference() {
        Setup a = new Setup(1);
        a.profile = new LoadProfile.ConstantArrivalRate(50, 10, null);
        a.k6Cpus = new BigDecimal("1.00");
        Setup b = new Setup(2);
        b.profile = new LoadProfile.ConstantArrivalRate(50, 10, 10);
        b.k6Cpus = new BigDecimal("1");
        assertThat(compare(a, b).warnings()).isEmpty();
    }

    @Test
    void aRunThatDidNotCompleteOrFailedManyRequestsIsNamedOnEitherSide() {
        Setup cancelled = new Setup(2);
        cancelled.status = RunStatus.CANCELLED;
        warns(cancelled, Code.NOT_COMPLETED, "Run 2 is CANCELLED: its results are partial.");
        cancelled.id = 1;
        assertThat(compare(cancelled, new Setup(2)).warnings()).extracting(RunComparison.Warning::message)
                .containsExactly("Run 1 is CANCELLED: its results are partial.");

        Setup failing = new Setup(2);
        failing.failed = 100;
        warns(failing, Code.MANY_FAILED, "100 of 1000 requests of run 2 failed.");
        failing.failed = 99;
        assertThat(compare(new Setup(1), failing).warnings()).as("9.9 %: below the limit").isEmpty();

        Setup short_ = new Setup(2);
        short_.warmupLeftOut = false;
        warns(short_, Code.WARM_UP, "Run 2 had no steady seconds: its numbers include the warm-up.");
    }

    private static void warns(Setup b, Code code, String message) {
        List<RunComparison.Warning> warnings = compare(new Setup(1), b).warnings();
        assertThat(warnings).as(message).hasSize(1);
        assertThat(warnings.getFirst().code()).isEqualTo(code);
        assertThat(warnings.getFirst().message()).contains(message);
    }

    // --- Overlay -------------------------------------------------------------------------------------

    @Test
    void theSecondsOfBothRunsAreAlignedFromWhenEveryWorkerHadStarted() {
        Setup later = new Setup(2);
        later.startedAt = START.plusSeconds(86_400).plusMillis(700);
        RunComparison compared = RunComparison.of(
                new Setup(1).side(), List.of(second(START.minusSeconds(1), 9.0), second(START, 70.0), second(START.plusSeconds(1), 71.0),
                        second(START.plusSeconds(3), 73.0)),
                later.side(), List.of(second(START.plusSeconds(86_400), 80.0), second(START.plusSeconds(86_401), null),
                        second(START.plusSeconds(86_402), 82.0)));

        assertThat(compared.p95PerSecond()).as("the second before the start is left out; a gap stays a gap").containsExactly(
                new Point(0, 70.0, 80.0), new Point(1, 71.0, null), new Point(2, null, 82.0), new Point(3, 73.0, null));
    }

    @Test
    void aRunWhoseWorkersNeverAllStartedCountsFromItsFirstSecond() {
        Setup failed = new Setup(2);
        failed.startedAt = null;
        RunComparison compared = RunComparison.of(new Setup(1).side(), List.of(), failed.side(),
                List.of(second(START.plusSeconds(40), 80.0), second(START.plusSeconds(41), 81.0)));

        assertThat(compared.p95PerSecond()).containsExactly(new Point(0, null, 80.0), new Point(1, null, 81.0));
    }

    // --- Helpers -------------------------------------------------------------------------------------

    private static RunComparison compare(Setup a, Setup b) {
        return RunComparison.of(a.side(), List.of(), b.side(), List.of());
    }

    private static RunResults.Second second(Instant at, Double p95) {
        return new RunResults.Second(at, 4, 400, 0, 400, p95, p95, p95, p95);
    }

    /** A completed run of version 3 with 400 VUs on 4 workers; each test changes what it is about. */
    private static final class Setup {
        long id;
        int version = 3;
        String targetUrl = "http://demo-target:8090";
        LoadProfile profile = new LoadProfile.ConstantVus(400);
        int durationSec = 60;
        int workers = 4;
        Integer rpsLimit = 1000;
        BigDecimal k6Cpus = new BigDecimal("1.00");
        Integer warmupSec = 10;
        RunStatus status = RunStatus.COMPLETED;
        Instant startedAt = START;
        long failed = 2;
        boolean warmupLeftOut = true;

        Setup(long id) {
            this.id = id;
        }

        Side side() {
            return new Side(
                    new RunSummary(id, 12, "Checkout API", version, 30 + version, targetUrl, profile, durationSec, workers, rpsLimit,
                            k6Cpus, 512, warmupSec, status, null, "dana", RunSource.UI, START.minusSeconds(3), startedAt,
                            START.plusSeconds(61), null, null, false, false, null),
                    new RunResults.Summary(40.0, 80.0, 240.0, 50.0, 800.0, 400.0, failed / 1000.0, 1000, failed, 50,
                            START.plusSeconds(10), START.plusSeconds(59), warmupSec, warmupLeftOut, 0,
                            status != RunStatus.COMPLETED, true));
        }
    }
}
