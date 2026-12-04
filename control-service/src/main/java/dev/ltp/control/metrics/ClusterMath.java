package dev.ltp.control.metrics;

import com.tdunning.math.stats.Centroid;
import com.tdunning.math.stats.TDigest;
import dev.ltp.common.digest.DigestCodec;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

/**
 * How per-worker seconds become cluster values (US-10, NFR-03): t-digests are merged, and percentiles are
 * read from the merged digest. Never averaged: workers with different load or latency would skew an
 * average of their percentiles (KPI-2: up to 13.9 % for p99). Pure functions, no database.
 */
public final class ClusterMath {

    private ClusterMath() {}

    /** One worker's values for one second (a {@code metric_points} row). */
    public record WorkerSecond(byte[] digest, long reqs, long failed, int vus) {}

    /** All workers' values of one second, merged. */
    public record ClusterSecond(long epochSecond, TDigest digest, long reqs, long failed, int vus, int workers) {

        /** Response time at {@code q} in ms, or {@code null} if no request ended in this second. */
        public Double quantile(double q) {
            return digest.size() == 0 ? null : digest.quantile(q);
        }

        public Double mean() {
            return ClusterMath.mean(digest);
        }
    }

    /** Seconds {@code [from, to]} (whole UTC seconds) the summary covers. */
    public record Window(long from, long to) {

        public boolean contains(long epochSecond) {
            return epochSecond >= from && epochSecond <= to;
        }
    }

    /**
     * The run's numbers over the seconds of its window; {@code gapSeconds} of the window were left out
     * because a worker was missing in them (US-07, D8).
     */
    public record Summary(
            Window window,
            int seconds,
            boolean warmupLeftOut,
            int gapSeconds,
            long reqs,
            long failed,
            double rps,
            double errorRate,
            Double p50,
            Double p95,
            Double p99,
            Double mean,
            Double max,
            TDigest digest) {}

    public static ClusterSecond second(long epochSecond, List<WorkerSecond> workers) {
        List<TDigest> digests = new ArrayList<>(workers.size());
        long reqs = 0;
        long failed = 0;
        int vus = 0;
        for (WorkerSecond worker : workers) {
            digests.add(DigestCodec.fromBytes(worker.digest()));
            reqs += worker.reqs();
            failed += worker.failed();
            vus += worker.vus();
        }
        return new ClusterSecond(epochSecond, DigestCodec.merge(digests), reqs, failed, vus, workers.size());
    }

    /** {@link #steadyWindow(Instant, Instant, int, int)} for workers that all started at {@code startedAt}. */
    public static Window steadyWindow(Instant startedAt, int warmupSec, int durationSec) {
        return steadyWindow(startedAt, startedAt, warmupSec, durationSec);
    }

    /**
     * The steady seconds of a run, in which every worker loads the target: from {@code allStarted +
     * warmup} (the first whole second after it) to the last whole second before {@code firstStarted +
     * duration}.
     *
     * <ul>
     *   <li>{@code allStarted}: when the last worker had started k6 (the run became RUNNING);
     *   <li>{@code firstStarted}: when the first worker started k6. Each k6 runs {@code duration} from its
     *       own start, so this worker stops first; after that the cluster winds down (Sprint 2 exit demo:
     *       workers started 4 s apart, and the last 3 s of the old window had half the load).
     * </ul>
     *
     * Empty if the duration is not longer than the warm-up plus the spread of the starts.
     */
    public static Window steadyWindow(Instant allStarted, Instant firstStarted, int warmupSec, int durationSec) {
        Instant start = allStarted.plusSeconds(warmupSec);
        long from = start.getEpochSecond() + (start.getNano() > 0 ? 1 : 0);
        long to = firstStarted.plusSeconds(durationSec).getEpochSecond() - 1;
        return new Window(from, to);
    }

    /** {@link #summarize(List, Window, int)} keeping every second, whatever its number of workers. */
    public static Summary summarize(List<ClusterSecond> seconds, Window window) {
        return summarize(seconds, window, 0);
    }

    /**
     * Sums up {@code seconds} (oldest first, one cluster second each). The summary covers the seconds in
     * {@code window}; if none of them has data (a run that failed during its warm-up, or a run without
     * a start), it covers all seconds instead, and {@code warmupLeftOut} is false. Empty input: none.
     *
     * <p>Seconds with fewer than {@code fullWorkers} workers are left out (US-07, D8: the gap between a
     * lost worker and its replacement would otherwise show as lower load), unless that would leave
     * nothing. The requests per second are then over the seconds that are left.
     */
    public static Summary summarize(List<ClusterSecond> seconds, Window window, int fullWorkers) {
        List<ClusterSecond> steady = window == null
                ? List.of()
                : seconds.stream().filter(second -> window.contains(second.epochSecond())).toList();
        boolean warmupLeftOut = !steady.isEmpty();
        List<ClusterSecond> used = warmupLeftOut ? steady : seconds;
        if (used.isEmpty()) {
            return null;
        }
        List<ClusterSecond> full = used.stream().filter(second -> second.workers() >= fullWorkers).toList();
        List<ClusterSecond> gaps = List.of();
        if (!full.isEmpty() && full.size() < used.size()) {
            gaps = used.stream().filter(second -> second.workers() < fullWorkers).toList();
            used = full;
        }
        long reqs = 0;
        long failed = 0;
        List<TDigest> digests = new ArrayList<>(used.size());
        for (ClusterSecond second : used) {
            reqs += second.reqs();
            failed += second.failed();
            digests.add(second.digest());
        }
        TDigest all = DigestCodec.merge(digests);
        Window covered = new Window(used.getFirst().epochSecond(), used.getLast().epochSecond());
        long gapsInside = gaps.stream().filter(second -> covered.contains(second.epochSecond())).count();
        int span = Math.toIntExact(covered.to() - covered.from() + 1 - gapsInside);
        boolean empty = all.size() == 0;
        return new Summary(
                covered,
                used.size(),
                warmupLeftOut,
                gaps.size(),
                reqs,
                failed,
                (double) reqs / span,
                reqs == 0 ? 0 : (double) failed / reqs,
                empty ? null : all.quantile(0.50),
                empty ? null : all.quantile(0.95),
                empty ? null : all.quantile(0.99),
                mean(all),
                empty ? null : all.getMax(),
                all);
    }

    /** Mean response time from the digest's centroids (exact up to rounding), or null if empty. */
    static Double mean(TDigest digest) {
        if (digest.size() == 0) {
            return null;
        }
        double sum = 0;
        long count = 0;
        for (Centroid centroid : digest.centroids()) {
            sum += centroid.mean() * centroid.count();
            count += centroid.count();
        }
        return sum / count;
    }
}
