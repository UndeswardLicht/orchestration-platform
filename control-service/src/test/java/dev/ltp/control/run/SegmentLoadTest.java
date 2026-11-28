package dev.ltp.control.run;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;

/** US-05: what each worker runs of a run's load profile. */
class SegmentLoadTest {

    @Test
    void oneWorkerRunsTheWholeProfile() {
        assertThat(SegmentLoad.of(new LoadProfile.ConstantVus(400), 0, 1)).isEqualTo(new SegmentLoad.ConstantVus(400));
        assertThat(SegmentLoad.of(new LoadProfile.ConstantArrivalRate(400, 100, 200), 0, 1))
                .isEqualTo(new SegmentLoad.ConstantArrivalRate(400.0, 100, 200));
    }

    @Test
    void vusAreSplitInWholeNumbersTheFirstWorkersGettingTheRemainder() {
        assertThat(loads(new LoadProfile.ConstantVus(400), 4)).containsExactly(
                new SegmentLoad.ConstantVus(100), new SegmentLoad.ConstantVus(100),
                new SegmentLoad.ConstantVus(100), new SegmentLoad.ConstantVus(100));
        assertThat(loads(new LoadProfile.ConstantVus(7), 3)).containsExactly(
                new SegmentLoad.ConstantVus(3), new SegmentLoad.ConstantVus(2), new SegmentLoad.ConstantVus(2));
    }

    @Test
    void theArrivalRateIsNotRoundedAndMaxVusDefaultsToPreAllocatedVus() {
        assertThat(loads(new LoadProfile.ConstantArrivalRate(1000, 5, null), 3)).containsExactly(
                new SegmentLoad.ConstantArrivalRate(1000.0 / 3, 2, 2),
                new SegmentLoad.ConstantArrivalRate(1000.0 / 3, 2, 2),
                new SegmentLoad.ConstantArrivalRate(1000.0 / 3, 1, 1));
    }

    private static List<SegmentLoad> loads(LoadProfile profile, int workers) {
        return IntStream.range(0, workers).mapToObj(i -> SegmentLoad.of(profile, i, workers)).toList();
    }
}
