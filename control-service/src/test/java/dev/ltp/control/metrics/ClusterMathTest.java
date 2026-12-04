package dev.ltp.control.metrics;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.data.Percentage.withPercentage;

import com.tdunning.math.stats.TDigest;
import dev.ltp.common.digest.DigestCodec;
import dev.ltp.control.metrics.ClusterMath.ClusterSecond;
import dev.ltp.control.metrics.ClusterMath.Summary;
import dev.ltp.control.metrics.ClusterMath.Window;
import dev.ltp.control.metrics.ClusterMath.WorkerSecond;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Random;
import org.junit.jupiter.api.Test;

/**
 * US-10: cluster percentiles from merged t-digests stay within 5 % of the exact percentile of all samples
 * (NFR-03), also when the load is split unevenly and the workers see different latencies, where averaging
 * the workers' percentiles goes wrong (KPI-2 simulation).
 */
class ClusterMathTest {

    static final long T0 = Instant.parse("2026-11-30T10:00:00Z").getEpochSecond();
    static final int SECONDS = 60;

    /** Share of the requests per worker: uneven (KPI-2: "unequal load"). */
    static final double[] SHARE = {0.4, 0.3, 0.2, 0.1};

    /** Latency factor per worker: different hosts, different paths (KPI-2: "different latency per worker"). */
    static final double[] SLOWER = {1.0, 1.2, 0.8, 1.6};

    /** Requests per second of the whole cluster. */
    static final int RPS = 1000;

    /**
     * US-10 AC: given a reference data set split over several workers, when the platform aggregates it,
     * then cluster p95 and p99 differ from the reference by at most 5 %.
     */
    @Test
    void clusterPercentilesOfUnevenWorkersAreWithinFivePercentOfTheExactOnes() {
        DataSet data = DataSet.generate(new Random(20261130));

        List<ClusterSecond> seconds = new ArrayList<>();
        for (int s = 0; s < SECONDS; s++) {
            seconds.add(ClusterMath.second(T0 + s, data.workerSeconds(s)));
        }
        Summary summary = ClusterMath.summarize(seconds, new Window(T0, T0 + SECONDS - 1));

        double exactP95 = exactQuantile(data.all(), 0.95);
        double exactP99 = exactQuantile(data.all(), 0.99);
        report("run", summary.p95(), exactP95, summary.p99(), exactP99, data.naive(0.95), data.naive(0.99));
        assertThat(summary.p95()).isCloseTo(exactP95, withPercentage(5));
        assertThat(summary.p99()).isCloseTo(exactP99, withPercentage(5));
        assertThat(summary.reqs()).isEqualTo(data.all().length);
        assertThat(summary.mean()).isCloseTo(Arrays.stream(data.all()).average().orElseThrow(), withPercentage(0.1));

        // Every single second's p95 too (about 1 000 samples each). A second's p99 is not held to 5 %: it
        // lies among its ~10 slowest requests, in the sparse slow tail, where even the exact value of one
        // second is noise; NFR-03 is about the run, and verdicts (US-13) use the summary
        double worst95 = 0;
        double worst99 = 0;
        for (int s = 0; s < SECONDS; s++) {
            double[] exact = data.second(s);
            assertThat(seconds.get(s).quantile(0.95)).isCloseTo(exactQuantile(exact, 0.95), withPercentage(5));
            worst95 = Math.max(worst95, relativeError(seconds.get(s).quantile(0.95), exactQuantile(exact, 0.95)));
            worst99 = Math.max(worst99, relativeError(seconds.get(s).quantile(0.99), exactQuantile(exact, 0.99)));
        }
        System.out.printf("[US-10] worst single-second error: p95 %.2f %%, p99 %.2f %%%n", worst95 * 100, worst99 * 100);
    }

    /** Why the rule "never average percentiles" exists: the naive way is far off here, the merge is not. */
    @Test
    void averagingTheWorkersPercentilesWouldBeWrong() {
        DataSet data = DataSet.generate(new Random(20261130));
        List<ClusterSecond> seconds = new ArrayList<>();
        for (int s = 0; s < SECONDS; s++) {
            seconds.add(ClusterMath.second(T0 + s, data.workerSeconds(s)));
        }
        Summary summary = ClusterMath.summarize(seconds, new Window(T0, T0 + SECONDS - 1));
        double exactP99 = exactQuantile(data.all(), 0.99);

        double merged = Math.abs(summary.p99() - exactP99) / exactP99;
        double naive = Math.abs(data.naive(0.99) - exactP99) / exactP99;

        assertThat(naive).as("naive mean of the workers' p99").isGreaterThan(0.05);
        assertThat(merged).isLessThan(naive / 5);
    }

    @Test
    void aSecondAddsUpTheWorkersCounts() {
        ClusterSecond second = ClusterMath.second(T0, List.of(
                new WorkerSecond(digestOf(10, 20), 2, 1, 50), new WorkerSecond(digestOf(30), 1, 0, 25)));

        assertThat(second.reqs()).isEqualTo(3);
        assertThat(second.failed()).isEqualTo(1);
        assertThat(second.vus()).isEqualTo(75);
        assertThat(second.workers()).isEqualTo(2);
        assertThat(second.digest().size()).isEqualTo(3);
        assertThat(second.mean()).isEqualTo(20.0);
    }

    @Test
    void aSecondWithoutRequestsHasNoPercentiles() {
        ClusterSecond second = ClusterMath.second(T0, List.of(new WorkerSecond(digestOf(), 0, 0, 10)));

        assertThat(second.quantile(0.95)).isNull();
        assertThat(second.mean()).isNull();
    }

    @Test
    void theSteadyWindowLeavesOutTheWarmUpAndTheTail() {
        // Every worker had started at 10:00:00.4; warm-up 10 s; duration 60 s
        Window window = ClusterMath.steadyWindow(Instant.parse("2026-11-30T10:00:00.400Z"), 10, 60);

        assertThat(window.from()).as("first whole second after 10:00:10.4").isEqualTo(T0 + 11);
        assertThat(window.to()).as("last whole second before 10:01:00.4").isEqualTo(T0 + 59);

        Window exact = ClusterMath.steadyWindow(Instant.parse("2026-11-30T10:00:00Z"), 0, 30);
        assertThat(exact).isEqualTo(new Window(T0, T0 + 29));
    }

    /**
     * Found in the Sprint 2 exit demo: workers started 4 s apart, each k6 ran its 60 s from its own start,
     * so the first workers stopped 4 s before "all started + 60 s". The window ends before the first
     * worker's end.
     */
    @Test
    void theWindowEndsBeforeTheFirstWorkerStops() {
        Instant first = Instant.parse("2026-12-02T19:46:56.237Z");
        Instant all = Instant.parse("2026-12-02T19:47:00.324Z");

        Window window = ClusterMath.steadyWindow(all, first, 10, 60);

        assertThat(window.from()).as("19:47:10.324 -> the next whole second")
                .isEqualTo(Instant.parse("2026-12-02T19:47:11Z").getEpochSecond());
        assertThat(window.to()).as("19:47:56.237 -> the second before")
                .isEqualTo(Instant.parse("2026-12-02T19:47:55Z").getEpochSecond());
    }

    @Test
    void theSummaryCoversTheWindowWithRpsAndErrorRate() {
        List<ClusterSecond> seconds = new ArrayList<>();
        for (int s = 0; s < 20; s++) {
            // warm-up seconds 0..4 are slow; steady seconds have 100 requests, 2 failed
            double latency = s < 5 ? 500 : 50;
            seconds.add(ClusterMath.second(T0 + s, List.of(new WorkerSecond(digestOf(latency, latency), 100, 2, 10))));
        }

        Summary summary = ClusterMath.summarize(seconds, new Window(T0 + 5, T0 + 14));

        assertThat(summary.window()).isEqualTo(new Window(T0 + 5, T0 + 14));
        assertThat(summary.seconds()).isEqualTo(10);
        assertThat(summary.warmupLeftOut()).isTrue();
        assertThat(summary.reqs()).isEqualTo(1000);
        assertThat(summary.rps()).isEqualTo(100.0);
        assertThat(summary.errorRate()).isEqualTo(0.02);
        assertThat(summary.p95()).as("the slow warm-up is left out").isEqualTo(50.0);
        assertThat(summary.max()).isEqualTo(50.0);
    }

    @Test
    void withoutSteadySecondsTheSummaryCoversWhatThereIs() {
        List<ClusterSecond> seconds = List.of(
                ClusterMath.second(T0, List.of(new WorkerSecond(digestOf(40), 1, 0, 1))),
                ClusterMath.second(T0 + 3, List.of(new WorkerSecond(digestOf(60), 1, 1, 1))));

        Summary failedEarly = ClusterMath.summarize(seconds, new Window(T0 + 10, T0 + 59));
        Summary neverStarted = ClusterMath.summarize(seconds, null);

        assertThat(failedEarly.warmupLeftOut()).isFalse();
        assertThat(failedEarly.window()).isEqualTo(new Window(T0, T0 + 3));
        assertThat(failedEarly.rps()).as("2 requests over 4 seconds").isEqualTo(0.5);
        assertThat(neverStarted.seconds()).isEqualTo(2);
        assertThat(ClusterMath.summarize(List.of(), new Window(T0, T0 + 1))).isNull();
    }

    /**
     * US-07, D8: a worker was lost and its replacement started 3 s later. Those seconds hold one worker
     * instead of two and are left out, so they do not show as lower load; the requests per second are over
     * the seconds that are left.
     */
    @Test
    void secondsWithAMissingWorkerAreLeftOutOfTheSummary() {
        List<ClusterSecond> seconds = new ArrayList<>();
        for (int s = 0; s < 10; s++) {
            WorkerSecond one = new WorkerSecond(digestOf(40), 50, 0, 5);
            WorkerSecond two = new WorkerSecond(digestOf(900), 50, 0, 5);
            // the gap: seconds 4, 5 and 6 have worker one only
            seconds.add(ClusterMath.second(T0 + s, s >= 4 && s <= 6 ? List.of(one) : List.of(one, two)));
        }

        Summary summary = ClusterMath.summarize(seconds, new Window(T0 + 1, T0 + 8), 2);
        Summary kept = ClusterMath.summarize(seconds, new Window(T0 + 1, T0 + 8));

        assertThat(summary.gapSeconds()).isEqualTo(3);
        assertThat(summary.seconds()).isEqualTo(5);
        assertThat(summary.window()).isEqualTo(new Window(T0 + 1, T0 + 8));
        assertThat(summary.reqs()).isEqualTo(500);
        assertThat(summary.rps()).as("full load, not lowered by the gap").isEqualTo(100.0);
        assertThat(kept.gapSeconds()).isZero();
        assertThat(kept.rps()).isEqualTo(650 / 8.0);
    }

    @Test
    void ifEverySecondMissesAWorkerNoneIsLeftOut() {
        List<ClusterSecond> seconds = List.of(
                ClusterMath.second(T0, List.of(new WorkerSecond(digestOf(40), 10, 0, 1))),
                ClusterMath.second(T0 + 1, List.of(new WorkerSecond(digestOf(40), 10, 0, 1))));

        Summary summary = ClusterMath.summarize(seconds, new Window(T0, T0 + 1), 2);

        assertThat(summary.gapSeconds()).isZero();
        assertThat(summary.seconds()).isEqualTo(2);
    }

    // --- Synthetic data (KPI-2 simulation) -----------------------------------------------------------

    /** samples[worker][second] in ms. */
    record DataSet(double[][][] samples) {

        static DataSet generate(Random random) {
            double[][][] samples = new double[SHARE.length][SECONDS][];
            for (int w = 0; w < SHARE.length; w++) {
                for (int s = 0; s < SECONDS; s++) {
                    int n = (int) Math.round(RPS * SHARE[w]);
                    double[] second = new double[n];
                    for (int i = 0; i < n; i++) {
                        second[i] = latency(random) * SLOWER[w];
                    }
                    samples[w][s] = second;
                }
            }
            return new DataSet(samples);
        }

        /** Log-normal around 40 ms; 2 % slow tail around 300 ms (Demo Target's /products). */
        static double latency(Random random) {
            double median = random.nextDouble() < 0.02 ? 300 : 40;
            return median * Math.exp(0.45 * random.nextGaussian());
        }

        /** What each worker sends for second {@code s}: its digest through the wire format, and counts. */
        List<WorkerSecond> workerSeconds(int s) {
            List<WorkerSecond> result = new ArrayList<>();
            for (double[][] worker : samples) {
                TDigest digest = DigestCodec.newDigest();
                for (double value : worker[s]) {
                    digest.add(value);
                }
                byte[] wire = java.util.Base64.getDecoder().decode(DigestCodec.toBase64(digest));
                result.add(new WorkerSecond(wire, worker[s].length, 0, 25));
            }
            return result;
        }

        double[] second(int s) {
            return Arrays.stream(samples).flatMapToDouble(worker -> Arrays.stream(worker[s])).toArray();
        }

        double[] all() {
            return Arrays.stream(samples).flatMap(Arrays::stream).flatMapToDouble(Arrays::stream).toArray();
        }

        /** The wrong way: the mean of the workers' own percentiles over the whole run. */
        double naive(double q) {
            return Arrays.stream(samples)
                    .mapToDouble(worker -> exactQuantile(Arrays.stream(worker).flatMapToDouble(Arrays::stream).toArray(), q))
                    .average()
                    .orElseThrow();
        }
    }

    /** numpy's default ("linear") percentile, the KPI-2 reference. */
    static double exactQuantile(double[] values, double q) {
        double[] sorted = values.clone();
        Arrays.sort(sorted);
        double pos = q * (sorted.length - 1);
        int lower = (int) Math.floor(pos);
        int upper = Math.min(lower + 1, sorted.length - 1);
        return sorted[lower] + (pos - lower) * (sorted[upper] - sorted[lower]);
    }

    static double relativeError(double actual, double expected) {
        return Math.abs(actual - expected) / expected;
    }

    static byte[] digestOf(double... values) {
        TDigest digest = DigestCodec.newDigest();
        for (double value : values) {
            digest.add(value);
        }
        return DigestCodec.toBytes(digest);
    }

    static void report(String what, double p95, double exactP95, double p99, double exactP99, double naive95, double naive99) {
        System.out.printf("[US-10] %s: p95 %.2f ms (exact %.2f, %.2f %%; naive %.2f %%), p99 %.2f ms (exact %.2f, %.2f %%; naive %.2f %%)%n",
                what, p95, exactP95, 100 * Math.abs(p95 - exactP95) / exactP95, 100 * Math.abs(naive95 - exactP95) / exactP95,
                p99, exactP99, 100 * Math.abs(p99 - exactP99) / exactP99, 100 * Math.abs(naive99 - exactP99) / exactP99);
    }
}
