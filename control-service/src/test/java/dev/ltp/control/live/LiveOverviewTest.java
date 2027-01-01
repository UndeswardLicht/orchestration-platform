package dev.ltp.control.live;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

import com.tdunning.math.stats.TDigest;
import dev.ltp.common.digest.DigestCodec;
import dev.ltp.control.auth.Role;
import dev.ltp.control.regression.Verdict;
import dev.ltp.control.run.LoadProfile;
import dev.ltp.control.run.RunSource;
import dev.ltp.control.run.RunStatus;
import dev.ltp.control.run.RunSummary;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Random;
import org.junit.jupiter.api.Test;

/** The overview's rolling windows (US-09): sums over whole seconds, p95 from merged digests, sliding with time. */
class LiveOverviewTest {

    static final long T0 = Instant.parse("2026-11-30T10:00:00Z").getEpochSecond();

    final Random random = new Random(20261205);
    final LiveOverview overview = new LiveOverview();

    static RunSummary run(long id, RunStatus status) {
        return new RunSummary(id, 12, "Checkout API", 3, 31, "https://shop.example:8443/api?token=s3cret",
                new LoadProfile.ConstantVus(200), 120, 2, 1000, null, 512, 10, status, null, "dana", RunSource.UI,
                Instant.ofEpochSecond(T0), Instant.ofEpochSecond(T0 + 2), null, null, null, false, false, Verdict.PENDING);
    }

    /** Adds one second of a run with {@code count} log-normal latencies (times {@code slower}); returns them. */
    double[] second(long runId, long epochSecond, int count, int failed, double slower) {
        double[] values = new double[count];
        TDigest digest = DigestCodec.newDigest();
        for (int i = 0; i < count; i++) {
            values[i] = (random.nextDouble() < 0.02 ? 300 : 40) * Math.exp(0.45 * random.nextGaussian()) * slower;
            digest.add(values[i]);
        }
        overview.addSecond(runId, epochSecond, count, failed, DigestCodec.toBytes(digest), digest.quantile(0.95),
                Instant.ofEpochSecond(epochSecond + 2));
        return values;
    }

    @Test
    void theWindowsSumTheNewestSecondsOfAllRunsAndMergeTheirDigests() {
        overview.updateRun(run(1, RunStatus.RUNNING));
        overview.updateRun(run(2, RunStatus.RUNNING));
        List<double[]> last10 = new ArrayList<>();
        for (long s = T0; s < T0 + 30; s++) {
            double[] a = second(1, s, 300, 3, 1.0);
            double[] b = second(2, s, 100, 0, 1.6);
            if (s >= T0 + 20) {
                last10.add(a);
                last10.add(b);
            }
        }

        OverviewSnapshot snapshot = overview.snapshot(Instant.ofEpochSecond(T0 + 31).plusMillis(400));

        assertThat(snapshot.upTo()).isEqualTo(Instant.ofEpochSecond(T0 + 29));
        assertThat(snapshot.last10s().requests()).isEqualTo(10 * 400);
        assertThat(snapshot.last10s().failed()).isEqualTo(10 * 3);
        assertThat(snapshot.last10s().rps()).isEqualTo(400.0);
        assertThat(snapshot.last10s().errorRate()).isCloseTo(30 / 4000.0, within(1e-9));
        double exact = exactQuantile(last10.stream().flatMapToDouble(Arrays::stream).toArray(), 0.95);
        assertThat(snapshot.last10s().p95()).as("merged digests, not averaged percentiles (NFR-03)").isCloseTo(exact, within(exact * 0.05));
        assertThat(snapshot.last60s().requests()).as("only 30 seconds have data").isEqualTo(30 * 400);
        assertThat(snapshot.last60s().rps()).isEqualTo(30 * 400 / 60.0);
        assertThat(snapshot.history()).hasSize(60);
        assertThat(snapshot.history().getLast().second()).isEqualTo(Instant.ofEpochSecond(T0 + 29));
        assertThat(snapshot.history().getLast().requests()).isEqualTo(400);
        assertThat(snapshot.history().getFirst().requests()).isZero();
        assertThat(snapshot.history().getFirst().p95()).isNull();

        Instant now = Instant.ofEpochSecond(T0 + 31);
        assertThat(overview.runWindow(1, T0 + 29, 10, now).requests()).as("one run's own window").isEqualTo(3000);
        assertThat(overview.runWindow(2, T0 + 29, 10, now).rps()).isEqualTo(100.0);
        assertThat(overview.runWindow(2, T0 + 29, 10, now).errorRate()).isZero();
        assertThat(overview.runWindow(1, T0 + 5, 10, Instant.ofEpochSecond(T0 + 300))).as("older than the store keeps").isNull();
    }

    /** HE-19: a constant 50 requests/s showed 5, 10, 15, ... in the first ten seconds. */
    @Test
    void inARunsFirstSecondsItsWindowIsOnlyAsLongAsTheRun() {
        second(2, T0 - 20, 100, 0, 1.0); // another run: does not count
        for (long s = T0; s < T0 + 12; s++) {
            second(1, s, 50, 0, 1.0);
            OverviewSnapshot.Window window = overview.runWindow(1, s, 10, Instant.ofEpochSecond(s + 2));
            assertThat(window.seconds()).isEqualTo((int) Math.min(10, s - T0 + 1));
            assertThat(window.rps()).isEqualTo(50.0);
        }
        assertThat(overview.runWindow(1, T0 + 15, 10, Instant.ofEpochSecond(T0 + 16)).seconds())
                .as("seconds without requests later on count").isEqualTo(10);
    }

    @Test
    void aSecondMergedAgainReplacesWhatTheRunHadForIt() {
        overview.updateRun(run(1, RunStatus.RUNNING));
        second(1, T0, 100, 0, 1.0);
        second(1, T0, 250, 5, 1.0);

        OverviewSnapshot snapshot = overview.snapshot(Instant.ofEpochSecond(T0 + 2));

        assertThat(snapshot.last10s().requests()).isEqualTo(250);
        assertThat(snapshot.runs()).singleElement().satisfies(run -> {
            assertThat(run.requests()).isEqualTo(250);
            assertThat(run.errorRate()).isEqualTo(0.02);
        });
    }

    @Test
    void theWindowsFallToZeroOnceTheLoadStops() {
        for (long s = T0; s < T0 + 10; s++) {
            second(1, s, 100, 0, 1.0);
        }
        assertThat(overview.hasRecentData(Instant.ofEpochSecond(T0 + 12))).isTrue();

        OverviewSnapshot later = overview.snapshot(Instant.ofEpochSecond(T0 + 80));

        assertThat(later.upTo()).as("no recent second: 3 s ago").isEqualTo(Instant.ofEpochSecond(T0 + 77));
        assertThat(later.last10s().requests()).isZero();
        assertThat(later.last10s().rps()).isZero();
        assertThat(later.last10s().errorRate()).isNull();
        assertThat(later.last10s().p95()).isNull();
        assertThat(later.last60s().requests()).as("seconds 18 to 77 hold nothing").isZero();
        assertThat(overview.hasRecentData(Instant.ofEpochSecond(T0 + 200))).as("pruned after two minutes").isFalse();
    }

    @Test
    void onlyActiveRunsAreListedWithTheirNewestSecond() {
        overview.updateRun(run(1, RunStatus.QUEUED));
        overview.updateRun(run(2, RunStatus.RUNNING));
        second(2, T0 + 5, 100, 0, 1.0);
        second(2, T0 + 4, 90, 0, 1.0);

        OverviewSnapshot snapshot = overview.snapshot(Instant.ofEpochSecond(T0 + 7));
        assertThat(snapshot.runs()).extracting(OverviewSnapshot.ActiveRun::id).containsExactly(1L, 2L);
        assertThat(snapshot.runs().get(1).lastSecond()).as("a late older second does not go back").isEqualTo(Instant.ofEpochSecond(T0 + 5));
        assertThat(snapshot.runs().get(1).requests()).isEqualTo(100);
        assertThat(snapshot.runs().get(1).target()).as("no path, no query").isEqualTo("https://shop.example:8443");

        overview.updateRun(run(2, RunStatus.COMPLETED));
        overview.removeRun(1);
        assertThat(overview.snapshot(Instant.ofEpochSecond(T0 + 8)).runs()).isEmpty();
    }

    @Test
    void aViewerSeesMaskedLogins() {
        overview.updateRun(run(1, RunStatus.RUNNING));
        OverviewSnapshot snapshot = overview.snapshot(Instant.ofEpochSecond(T0 + 3));

        assertThat(snapshot.forRole(Role.VIEWER).runs().getFirst().startedBy()).isEqualTo("d***");
        assertThat(snapshot.forRole(Role.DEVELOPER)).isSameAs(snapshot);
    }

    @Test
    void eventsPerSecondCountTheLastTenSeconds() {
        overview.setWorkers(new LiveOverview.WorkerCounts(1, 4, 0, 2));
        overview.countEvents(25, Instant.ofEpochSecond(T0));
        overview.countEvents(15, Instant.ofEpochSecond(T0 + 5));

        assertThat(overview.snapshot(Instant.ofEpochSecond(T0 + 6)).eventsPerSecond()).isEqualTo(4.0);
        assertThat(overview.snapshot(Instant.ofEpochSecond(T0 + 12)).eventsPerSecond()).isEqualTo(1.5);
        assertThat(overview.snapshot(Instant.ofEpochSecond(T0 + 12)).workers()).isEqualTo(new LiveOverview.WorkerCounts(1, 4, 0, 2));
    }

    static double exactQuantile(double[] values, double q) {
        double[] sorted = values.clone();
        Arrays.sort(sorted);
        double pos = q * (sorted.length - 1);
        int lower = (int) Math.floor(pos);
        int upper = Math.min(lower + 1, sorted.length - 1);
        return sorted[lower] + (pos - lower) * (sorted[upper] - sorted[lower]);
    }
}
