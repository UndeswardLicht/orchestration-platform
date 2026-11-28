package dev.ltp.common.segment;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.ArrayList;
import java.util.List;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/** The segment planner of US-05. */
class SegmentMathTest {

    @Test
    void singleWorkerRunsWholeTest() {
        assertThat(SegmentMath.segment(0, 1)).isEqualTo("0:1");
        assertThat(SegmentMath.sequence(1)).isEqualTo("0,1");
        assertThat(SegmentMath.share(400, 0, 1)).isEqualTo(400);
    }

    @Test
    void fourWorkersGetAdjacentNonOverlappingSegments() {
        assertThat(IntStream.range(0, 4).mapToObj(i -> SegmentMath.segment(i, 4)))
                .containsExactly("0:1/4", "1/4:2/4", "2/4:3/4", "3/4:1");
        assertThat(SegmentMath.sequence(4)).isEqualTo("0,1/4,2/4,3/4,1");
    }

    /** US-05 AC: 4 workers, 400 VUs → each worker receives 100 VUs (±1). */
    @Test
    void fourHundredVusOnFourWorkersAreAHundredEach() {
        assertThat(shares(400, 4)).containsExactly(100, 100, 100, 100);
    }

    @Test
    void everySegmentStartsWhereThePreviousEndsAndTheyCoverTheWholeTest() {
        for (int n = 1; n <= 32; n++) {
            String sequence = SegmentMath.sequence(n);
            List<String> points = List.of(sequence.split(","));
            assertThat(points).hasSize(n + 1).startsWith("0").endsWith("1").doesNotHaveDuplicates();
            for (int i = 0; i < n; i++) {
                String[] bounds = SegmentMath.segment(i, n).split(":");
                // k6 needs each segment's bounds in the sequence, in this order
                assertThat(bounds).containsExactly(points.get(i), points.get(i + 1));
                assertThat(value(bounds[1]) - value(bounds[0])).isEqualTo(1.0 / n, org.assertj.core.data.Offset.offset(1e-12));
            }
        }
    }

    /**
     * What k6 2.4.0 gave each segment, read from its {@code vus_max} metric on 2026-11-28 (constant-vus
     * scenario, the segments and sequence above).
     */
    @ParameterizedTest(name = "{0} VUs on {1} workers -> {2}")
    @CsvSource(
            delimiter = ';',
            value = {
                "10; 4; 3 3 2 2",
                "6; 4; 2 2 1 1",
                "401; 4; 101 100 100 100",
                "7; 3; 3 2 2",
                "13; 8; 2 2 2 2 2 1 1 1",
                "3; 4; 1 1 1 0",
                "8; 4; 2 2 2 2"
            })
    void sharesAreWhatK6Runs(int total, int count, String measured) {
        List<Integer> expected = new ArrayList<>();
        for (String share : measured.split(" ")) {
            expected.add(Integer.parseInt(share));
        }
        assertThat(shares(total, count)).isEqualTo(expected);
    }

    @Test
    void sharesAddUpToTheTotalAndDifferByAtMostOne() {
        for (int n = 1; n <= 32; n++) {
            for (int total = 0; total <= 500; total++) {
                List<Integer> shares = shares(total, n);
                assertThat(shares.stream().mapToInt(Integer::intValue).sum()).isEqualTo(total);
                int min = shares.stream().mapToInt(Integer::intValue).min().orElseThrow();
                int max = shares.stream().mapToInt(Integer::intValue).max().orElseThrow();
                assertThat(max - min).isLessThanOrEqualTo(1);
                // the larger shares come first
                assertThat(shares).isSortedAccordingTo((a, b) -> b - a);
            }
        }
    }

    @Test
    void rejectsInvalidArguments() {
        assertThatThrownBy(() -> SegmentMath.segment(4, 4)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> SegmentMath.segment(-1, 4)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> SegmentMath.sequence(0)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> SegmentMath.share(10, 4, 4)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> SegmentMath.share(-1, 0, 4)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> SegmentMath.share(10, 0, 0)).isInstanceOf(IllegalArgumentException.class);
    }

    private static List<Integer> shares(int total, int count) {
        return IntStream.range(0, count).mapToObj(i -> SegmentMath.share(total, i, count)).toList();
    }

    private static double value(String fraction) {
        if (!fraction.contains("/")) {
            return Double.parseDouble(fraction);
        }
        String[] parts = fraction.split("/");
        return Double.parseDouble(parts[0]) / Double.parseDouble(parts[1]);
    }
}
