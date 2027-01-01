package dev.ltp.control.live;

import com.tdunning.math.stats.TDigest;
import dev.ltp.common.digest.DigestCodec;
import dev.ltp.control.run.RunStatus;
import dev.ltp.control.run.RunSummary;
import io.swagger.v3.oas.annotations.media.Schema;
import java.net.URI;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.NavigableMap;
import java.util.TreeMap;

/**
 * Processing layer of the live overview: an in-memory, time-indexed store of the newest cluster seconds of
 * every run (two minutes), the active runs and the worker counts, from which {@link #snapshot} computes
 * rolling windows. Fed only by live signals ({@link LiveProcessor}); filled from the database once at start.
 *
 * <p>Windows are aligned on whole UTC seconds and end at the newest closed second (at most 5 s old), or
 * 3 s ago when no run reported lately, so they fall to zero once the load stops. Percentiles are computed
 * from the merged digests of all runs and seconds in the window (NFR-03: never averaged).
 *
 * <p>Thread-safe: the processor writes, request threads read snapshots.
 */
final class LiveOverview {

    /** Seconds kept: the 60-second window plus slack for late seconds. */
    static final int KEEP_SECONDS = 120;

    static final int HISTORY_SECONDS = 60;

    static final Duration EVENT_RATE_WINDOW = Duration.ofSeconds(10);

    @Schema(name = "LiveWorkerCounts", description = "Workers by status")
    public record WorkerCounts(
            @Schema(description = "Free workers", example = "1", requiredMode = Schema.RequiredMode.REQUIRED) int online,
            @Schema(description = "Workers running a segment", example = "4", requiredMode = Schema.RequiredMode.REQUIRED) int busy,
            @Schema(description = "Workers without a heartbeat for more than 13 s", example = "0", requiredMode = Schema.RequiredMode.REQUIRED) int lost,
            @Schema(description = "Workers that stopped cleanly", example = "2", requiredMode = Schema.RequiredMode.REQUIRED) int offline) {

        static final WorkerCounts NONE = new WorkerCounts(0, 0, 0, 0);
    }

    private record Contribution(long requests, long failed, TDigest digest) {}

    private record RunState(RunSummary run, Instant lastSecond, Long requests, Long failed, Double p95) {}

    private final NavigableMap<Long, Map<Long, Contribution>> seconds = new TreeMap<>();
    private final Map<Long, Double> p95PerSecond = new HashMap<>();
    private final Map<Long, RunState> runs = new TreeMap<>();
    private final ArrayDeque<Long> eventMillis = new ArrayDeque<>();
    private WorkerCounts workers = WorkerCounts.NONE;

    /** A run's cluster second, new or merged again; replaces what the run had for that second. */
    synchronized void addSecond(long runId, long epochSecond, long requests, long failed, byte[] digest, Double p95, Instant now) {
        seconds.computeIfAbsent(epochSecond, k -> new HashMap<>())
                .put(runId, new Contribution(requests, failed, DigestCodec.fromBytes(digest)));
        p95PerSecond.remove(epochSecond);
        RunState state = runs.get(runId);
        if (state != null && (state.lastSecond() == null || state.lastSecond().getEpochSecond() <= epochSecond)) {
            runs.put(runId, new RunState(state.run(), Instant.ofEpochSecond(epochSecond), requests, failed, p95));
        }
        prune(now);
    }

    /** The run's new state; it is listed while it is active. */
    synchronized void updateRun(RunSummary run) {
        if (run.status() == RunStatus.QUEUED || run.status() == RunStatus.RUNNING || run.status() == RunStatus.CANCELLING) {
            RunState old = runs.get(run.id());
            runs.put(run.id(), old == null
                    ? new RunState(run, null, null, null, null)
                    : new RunState(run, old.lastSecond(), old.requests(), old.failed(), old.p95()));
        } else {
            runs.remove(run.id());
        }
    }

    synchronized void removeRun(long runId) {
        runs.remove(runId);
    }

    synchronized void setWorkers(WorkerCounts counts) {
        workers = counts;
    }

    /** {@code count} signals were processed at {@code now} (for events per second). */
    synchronized void countEvents(int count, Instant now) {
        for (int i = 0; i < count; i++) {
            eventMillis.addLast(now.toEpochMilli());
        }
        long cutoff = now.minus(EVENT_RATE_WINDOW).toEpochMilli();
        while (!eventMillis.isEmpty() && eventMillis.peekFirst() < cutoff) {
            eventMillis.removeFirst();
        }
    }

    /** Whether a window still holds data at {@code now}, so it changes as time goes on. */
    synchronized boolean hasRecentData(Instant now) {
        return !seconds.isEmpty() && seconds.lastKey() >= now.getEpochSecond() - HISTORY_SECONDS - 5;
    }

    synchronized OverviewSnapshot snapshot(Instant now) {
        prune(now);
        countEvents(0, now);
        long upTo = upTo(now);
        List<OverviewSnapshot.Point> history = new ArrayList<>(HISTORY_SECONDS);
        for (long second = upTo - HISTORY_SECONDS + 1; second <= upTo; second++) {
            Map<Long, Contribution> perRun = seconds.getOrDefault(second, Map.of());
            long requests = perRun.values().stream().mapToLong(Contribution::requests).sum();
            long failed = perRun.values().stream().mapToLong(Contribution::failed).sum();
            history.add(new OverviewSnapshot.Point(Instant.ofEpochSecond(second), requests, failed, p95(second, perRun)));
        }
        List<OverviewSnapshot.ActiveRun> active = runs.values().stream().map(LiveOverview::activeRun).toList();
        return new OverviewSnapshot(
                now,
                Instant.ofEpochSecond(upTo),
                workers,
                active,
                window(10, upTo),
                window(60, upTo),
                eventMillis.size() / (double) EVENT_RATE_WINDOW.toSeconds(),
                history);
    }

    /** The newest second with data if it is at most 5 s old; otherwise 3 s ago (a second closes within 3 s). */
    private long upTo(Instant now) {
        long current = now.getEpochSecond();
        Long newest = seconds.floorKey(current);
        return newest != null && newest >= current - 5 ? newest : current - 3;
    }

    /**
     * One run's window of {@code length} seconds ending at {@code upToSecond} (the live tiles of its page);
     * null if the store no longer holds that span. In the run's first seconds the window is as long as the run
     * has reported, so its requests per second are not too low (HE-19).
     */
    synchronized OverviewSnapshot.Window runWindow(long runId, long upToSecond, int length, Instant now) {
        if (upToSecond - length + 1 < now.getEpochSecond() - KEEP_SECONDS) {
            return null;
        }
        long first = upToSecond;
        for (Map.Entry<Long, Map<Long, Contribution>> second : seconds.headMap(upToSecond, true).entrySet()) {
            if (second.getValue().containsKey(runId)) {
                first = second.getKey();
                break;
            }
        }
        return window((int) Math.min(length, upToSecond - first + 1), upToSecond, runId);
    }

    private OverviewSnapshot.Window window(int length, long upTo) {
        return window(length, upTo, null);
    }

    /** All runs ({@code onlyRun} null) or one run over {@code (upTo - length, upTo]}. */
    private OverviewSnapshot.Window window(int length, long upTo, Long onlyRun) {
        long requests = 0;
        long failed = 0;
        List<TDigest> digests = new ArrayList<>();
        for (Map<Long, Contribution> perRun : seconds.subMap(upTo - length, false, upTo, true).values()) {
            for (Map.Entry<Long, Contribution> entry : perRun.entrySet()) {
                if (onlyRun != null && !onlyRun.equals(entry.getKey())) {
                    continue;
                }
                Contribution contribution = entry.getValue();
                requests += contribution.requests();
                failed += contribution.failed();
                digests.add(contribution.digest());
            }
        }
        return new OverviewSnapshot.Window(
                length,
                requests,
                failed,
                requests / (double) length,
                requests == 0 ? null : failed / (double) requests,
                requests == 0 ? null : quantile(digests, 0.95));
    }

    private Double p95(long second, Map<Long, Contribution> perRun) {
        if (perRun.values().stream().allMatch(c -> c.requests() == 0)) {
            return null;
        }
        return p95PerSecond.computeIfAbsent(
                second, k -> quantile(perRun.values().stream().map(Contribution::digest).toList(), 0.95));
    }

    private static Double quantile(List<TDigest> digests, double q) {
        TDigest merged = DigestCodec.merge(digests);
        return merged.size() == 0 ? null : merged.quantile(q);
    }

    private void prune(Instant now) {
        long oldest = now.getEpochSecond() - KEEP_SECONDS;
        while (!seconds.isEmpty() && seconds.firstKey() < oldest) {
            p95PerSecond.remove(seconds.pollFirstEntry().getKey());
        }
    }

    private static OverviewSnapshot.ActiveRun activeRun(RunState state) {
        RunSummary run = state.run();
        Double errorRate = state.requests() == null || state.requests() == 0 ? null : state.failed() / (double) state.requests();
        return new OverviewSnapshot.ActiveRun(
                run.id(),
                run.scenarioName(),
                run.status(),
                run.workers(),
                run.startedBy(),
                origin(run.targetUrl()),
                run.startedAt(),
                run.durationSec(),
                state.lastSecond(),
                state.requests(),
                errorRate,
                state.p95());
    }

    /** Scheme, host and port: the overview never shows paths or queries. */
    static String origin(String url) {
        try {
            URI uri = URI.create(url);
            if (uri.getScheme() == null || uri.getHost() == null) {
                return "(hidden)";
            }
            return uri.getScheme() + "://" + uri.getHost() + (uri.getPort() == -1 ? "" : ":" + uri.getPort());
        } catch (IllegalArgumentException | NullPointerException e) {
            return "(hidden)";
        }
    }
}
