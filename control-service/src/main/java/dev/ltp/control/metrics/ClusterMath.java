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

    /** The run's numbers over the seconds of its window. */
    public record Summary(
            Window window,
            int seconds,
            boolean warmupLeftOut,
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

    /**
     * The steady seconds of a run: from {@code startedAt + warmup} (the first whole second after it) to
     * the last whole second before {@code startedAt + duration}. {@code startedAt} is when every worker
     * had started k6 (the run became RUNNING), so every second of the window has all workers loading,
     * and the tail in which k6 lets iterations finish after the duration is left out. Empty if the
     * duration is not longer than the warm-up.
     */
    public static Window steadyWindow(Instant startedAt, int warmupSec, int durationSec) {
        Instant start = startedAt.plusSeconds(warmupSec);
        long from = start.getEpochSecond() + (start.getNano() > 0 ? 1 : 0);
        long to = startedAt.plusSeconds(durationSec).getEpochSecond() - 1;
        return new Window(from, to);
    }

    /**
     * Sums up {@code seconds} (oldest first, one cluster second each). The summary covers the seconds in
     * {@code window}; if none of them has data (a run that failed during its warm-up, or a run without
     * a start), it covers all seconds instead, and {@code warmupLeftOut} is false. Empty input: none.
     */
    public static Summary summarize(List<ClusterSecond> seconds, Window window) {
        List<ClusterSecond> steady = window == null
                ? List.of()
                : seconds.stream().filter(second -> window.contains(second.epochSecond())).toList();
        boolean warmupLeftOut = !steady.isEmpty();
        List<ClusterSecond> used = warmupLeftOut ? steady : seconds;
        if (used.isEmpty()) {
            return null;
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
        int span = Math.toIntExact(covered.to() - covered.from() + 1);
        boolean empty = all.size() == 0;
        return new Summary(
                covered,
                used.size(),
                warmupLeftOut,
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
