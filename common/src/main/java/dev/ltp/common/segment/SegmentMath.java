package dev.ltp.common.segment;

import java.util.ArrayList;
import java.util.List;

/**
 * Splits a run into {@code n} equal k6 execution segments (US-05).
 *
 * <p>Worker {@code i} of {@code n} runs {@code --execution-segment i/n:(i+1)/n} with {@code
 * --execution-segment-sequence 0,1/n,…,1}; k6 then distributes VUs and iterations across segments
 * without overlap.
 *
 * <p>How k6 2.4.0 splits a whole number over these equal segments (measured on 2026-11-28 from {@code
 * vus_max} of each segment): every segment gets {@code total / n}, and the first {@code total % n}
 * segments one more, so 10 VUs on 4 workers are 3, 3, 2, 2. {@link #share} computes the same. An
 * arrival rate is not rounded: each segment starts {@code rate / n} iterations per second on average
 * (10/s on 4 segments ran 50 iterations each in 20 s).
 */
public final class SegmentMath {

    private SegmentMath() {}

    /**
     * The part of {@code total} (VUs, or the request cap) that segment {@code index} of {@code count}
     * gets, as k6 splits it. The shares of all segments add up to {@code total} and differ by at most 1.
     */
    public static int share(int total, int index, int count) {
        validate(index, count);
        if (total < 0) {
            throw new IllegalArgumentException("total must be >= 0, was " + total);
        }
        return total / count + (index < total % count ? 1 : 0);
    }

    /** Segment for worker {@code index} (0-based) of {@code count}, e.g. {@code 1/4:2/4}. */
    public static String segment(int index, int count) {
        validate(index, count);
        return fraction(index, count) + ":" + fraction(index + 1, count);
    }

    /** Full segment sequence for {@code count} workers, e.g. {@code 0,1/4,2/4,3/4,1}. */
    public static String sequence(int count) {
        if (count < 1) {
            throw new IllegalArgumentException("count must be >= 1, was " + count);
        }
        List<String> points = new ArrayList<>(count + 1);
        for (int i = 0; i <= count; i++) {
            points.add(fraction(i, count));
        }
        return String.join(",", points);
    }

    private static String fraction(int numerator, int denominator) {
        if (numerator == 0) {
            return "0";
        }
        if (numerator == denominator) {
            return "1";
        }
        return numerator + "/" + denominator;
    }

    private static void validate(int index, int count) {
        if (count < 1) {
            throw new IllegalArgumentException("count must be >= 1, was " + count);
        }
        if (index < 0 || index >= count) {
            throw new IllegalArgumentException(
                    "index must be in [0, " + count + "), was " + index);
        }
    }
}
