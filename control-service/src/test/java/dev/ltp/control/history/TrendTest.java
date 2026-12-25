package dev.ltp.control.history;

import static org.assertj.core.api.Assertions.assertThat;

import dev.ltp.control.history.Trend.Measured;
import dev.ltp.control.history.Trend.Setup;
import dev.ltp.control.regression.Verdict;
import dev.ltp.control.run.LoadProfile;
import dev.ltp.control.run.LoadProfile.ConstantArrivalRate;
import dev.ltp.control.run.LoadProfile.ConstantVus;
import dev.ltp.control.run.RunStatus;
import java.time.Instant;
import java.util.List;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

/** The rules of the trend (US-20) without a database: what a point says and which run it is measured against. */
class TrendTest {

    static final String TARGET = "http://demo-target:8090";

    static Measured run(long id, Double p95, LoadProfile profile, int durationSec, int workers, String target) {
        return new Measured(id, Instant.parse("2026-12-01T00:00:00Z").plusSeconds(id * 3600), 1, RunStatus.COMPLETED, Verdict.PASS,
                p95, false, profile, durationSec, workers, target);
    }

    static Measured run(long id, double p95) {
        return run(id, p95, new ConstantVus(10), 30, 2, TARGET);
    }

    @Test
    void theBaselineIsMarkedAndThePointsKeepTheirOrderAndValues() {
        Trend trend = Trend.of(12, List.of(run(1, 80), run(2, 90), run(3, 85)), run(1, 80));

        assertThat(trend.points()).extracting(Trend.Point::runId).containsExactly(1L, 2L, 3L);
        assertThat(trend.points()).extracting(Trend.Point::p95).containsExactly(80.0, 90.0, 85.0);
        assertThat(trend.points()).allSatisfy(point -> assertThat(point.differsIn()).isEmpty());
        assertThat(trend.baseline()).isEqualTo(new Trend.Baseline(1, 80.0));
        assertThat(trend.referenceRunId()).isEqualTo(1);
    }

    @Test
    void aBaselineOlderThanThePointsIsStillTheReference() {
        Measured old = run(1, 80.0, new ConstantVus(50), 30, 2, TARGET);

        Trend trend = Trend.of(12, List.of(run(7, 90), run(8, 85)), old);

        assertThat(trend.baseline().runId()).isEqualTo(1);
        assertThat(trend.referenceRunId()).isEqualTo(1);
        assertThat(trend.points()).allSatisfy(point -> assertThat(point.differsIn()).containsExactly(Setup.LOAD));
    }

    @Test
    void withoutABaselineTheNewestRunIsTheReference() {
        Trend trend = Trend.of(12, List.of(run(1, 80.0, new ConstantVus(10), 30, 1, TARGET), run(2, 90)), null);

        assertThat(trend.baseline()).isNull();
        assertThat(trend.referenceRunId()).isEqualTo(2);
        assertThat(trend.points().getFirst().differsIn()).containsExactly(Setup.WORKERS);
        assertThat(trend.points().getLast().differsIn()).isEmpty();
    }

    @Test
    void aBaselineThatMeasuredNoResponseTimeHasNoValueButIsTheReference() {
        Trend trend = Trend.of(12, List.of(run(2, 90)), run(1, null, new ConstantVus(10), 30, 2, TARGET));

        assertThat(trend.baseline()).isEqualTo(new Trend.Baseline(1, null));
        assertThat(trend.referenceRunId()).isEqualTo(1);
    }

    @Test
    void withoutRunsThereIsNothingToReferTo() {
        assertThat(Trend.of(12, List.of(), null)).isEqualTo(new Trend(12, List.of(), null, null));
    }

    static Stream<Arguments> setups() {
        LoadProfile vus = new ConstantVus(10);
        LoadProfile rate = new ConstantArrivalRate(50, 10, 40);
        return Stream.of(
                Arguments.of("the same", vus, vus, 30, 2, TARGET, List.of()),
                Arguments.of("one VU more", vus, new ConstantVus(11), 30, 2, TARGET, List.of(Setup.LOAD)),
                Arguments.of("the other kind of load", vus, rate, 30, 2, TARGET, List.of(Setup.LOAD)),
                Arguments.of("another rate", rate, new ConstantArrivalRate(51, 10, 40), 30, 2, TARGET, List.of(Setup.LOAD)),
                Arguments.of("other prepared VUs", rate, new ConstantArrivalRate(50, 11, 40), 30, 2, TARGET, List.of(Setup.LOAD)),
                Arguments.of("other most VUs", rate, new ConstantArrivalRate(50, 10, 41), 30, 2, TARGET, List.of(Setup.LOAD)),
                Arguments.of("most VUs left out = prepared VUs", new ConstantArrivalRate(50, 10, 10),
                        new ConstantArrivalRate(50, 10, null), 30, 2, TARGET, List.of()),
                Arguments.of("one second longer", vus, vus, 31, 2, TARGET, List.of(Setup.DURATION)),
                Arguments.of("one worker less", vus, vus, 30, 1, TARGET, List.of(Setup.WORKERS)),
                Arguments.of("another path", vus, vus, 30, 2, TARGET + "/v2", List.of(Setup.TARGET)),
                Arguments.of("everything", vus, rate, 60, 4, "http://other:1", List.of(Setup.values())));
    }

    @ParameterizedTest(name = "{0}: {6}")
    @MethodSource("setups")
    void aPointNamesWhatWasSetUpDifferently(String what, LoadProfile baseline, LoadProfile profile, int durationSec, int workers,
            String target, List<Setup> expected) {
        Trend trend = Trend.of(12, List.of(run(2, 90.0, profile, durationSec, workers, target)), run(1, 80.0, baseline, 30, 2, TARGET));

        assertThat(trend.points().getFirst().differsIn()).isEqualTo(expected);
    }
}
