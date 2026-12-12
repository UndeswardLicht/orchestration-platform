package dev.ltp.control.live;

import dev.ltp.control.config.ApiException;
import dev.ltp.control.regression.Verdict;
import dev.ltp.control.run.RunDetails;
import dev.ltp.control.run.RunMasking;
import dev.ltp.control.run.RunService;
import dev.ltp.control.run.RunStatus;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.SmartLifecycle;
import org.springframework.stereotype.Component;

/**
 * Processing layer of the live view (US-09). Takes the signals of the bus in order, folds duplicates that
 * arrive together, reads what changed and publishes it:
 *
 * <ul>
 *   <li>{@code second} / {@code second-updated}: the cluster second with its per-segment shares and the
 *       run's rolling 10-second window, to the run's streams, and into the overview's rolling windows; also
 *       the run's {@code status} at most every {@link #STATUS_EVERY} (its summary so far);
 *   <li>{@code run}: the run as {@code GET /api/v1/runs/{id}} shows it ({@code status} event), and the
 *       overview's list of active runs;
 *   <li>{@code summary}: the final run with its stored summary ({@code summary} event), then the run's
 *       streams end;
 *   <li>{@code workers}: the overview's worker counts.
 * </ul>
 *
 * <p>The overview is pushed at most every {@link #OVERVIEW_EVERY} while signals arrive, and once a second
 * while its windows still hold data (they slide as time goes on), never when nothing changes. A failing
 * signal is logged and skipped; it never stops the loop.
 */
@Component
class LiveProcessor implements SmartLifecycle {

    static final int PHASE = 0;

    static final Duration OVERVIEW_EVERY = Duration.ofMillis(500);

    static final int INBOX = 100_000;

    /**
     * While seconds arrive, a run's streams also get its {@code status} at most this often: its summary so far
     * and its segments' reported counts change with every second, but are costlier to compute.
     */
    static final Duration STATUS_EVERY = Duration.ofSeconds(5);

    private static final Logger log = LoggerFactory.getLogger(LiveProcessor.class);

    private final LiveQueries queries;
    private final RunService runService;
    private final LiveHub hub;
    private final Clock clock;
    private final LiveOverview overview = new LiveOverview();
    private final BlockingQueue<LiveSignal> inbox = new LinkedBlockingQueue<>(INBOX);

    private volatile boolean running;
    private volatile Thread thread;
    private boolean overviewChanged;
    private Instant overviewSentAt = Instant.EPOCH;
    private final java.util.Map<Long, Instant> statusSentAt = new java.util.HashMap<>();

    LiveProcessor(LiveQueries queries, RunService runService, LiveHub hub, Clock clock) {
        this.queries = queries;
        this.runService = runService;
        this.hub = hub;
        this.clock = clock;
    }

    /** Takes a signal from the bus; never blocks the listener. */
    void accept(LiveSignal signal) {
        if (!inbox.offer(signal)) {
            log.warn("Live inbox full; dropped {}", signal.encode());
        }
    }

    /**
     * Re-reads the state after a (re)connect to the bus, when signals may have been missed: the worker
     * counts, every active run, and the recent seconds of the overview.
     */
    void resync() {
        accept(LiveSignal.workers());
        try {
            for (long runId : queries.activeRunIds()) {
                accept(LiveSignal.run(runId));
            }
            Instant now = clock.instant();
            for (LiveQueries.SecondRow row : queries.secondsSince(now.minusSeconds(LiveOverview.KEEP_SECONDS))) {
                overview.addSecond(row.runId(), row.metrics().second().getEpochSecond(), row.metrics().requests(),
                        row.metrics().failed(), row.digest(), row.metrics().p95(), now);
            }
        } catch (RuntimeException e) {
            log.warn("Live view: could not re-read the active runs: {}", e.getMessage());
        }
    }

    /** The overview as it is now (the current-state endpoint). */
    OverviewSnapshot snapshot() {
        return overview.snapshot(clock.instant());
    }

    /** The run's 10 seconds up to {@code epochSecond}; null once they are older than the store keeps. */
    OverviewSnapshot.Window runWindow(long runId, long epochSecond) {
        return overview.runWindow(runId, epochSecond, 10, clock.instant());
    }

    @Override
    public void start() {
        running = true;
        thread = Thread.ofVirtual().name("live-processor").start(this::loop);
    }

    @Override
    public void stop() {
        running = false;
        Thread current = thread;
        if (current != null) {
            current.interrupt();
        }
    }

    @Override
    public boolean isRunning() {
        return running;
    }

    @Override
    public int getPhase() {
        return PHASE;
    }

    private void loop() {
        while (running) {
            try {
                LiveSignal first = inbox.poll(OVERVIEW_EVERY.toMillis(), TimeUnit.MILLISECONDS);
                List<LiveSignal> batch = new ArrayList<>();
                if (first != null) {
                    batch.add(first);
                    inbox.drainTo(batch);
                }
                process(batch);
                publishOverviewIfDue();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return;
            } catch (RuntimeException e) {
                log.error("Live view: processing failed", e);
            }
        }
    }

    /** Handles a batch; identical signals in it are handled once, in the order they first came. */
    void process(List<LiveSignal> batch) {
        if (batch.isEmpty()) {
            return;
        }
        Set<LiveSignal> unique = new LinkedHashSet<>(batch);
        overview.countEvents(batch.size(), clock.instant());
        for (LiveSignal signal : unique) {
            try {
                switch (signal.kind()) {
                    case SECOND, SECOND_UPDATED -> second(signal);
                    case RUN, SUMMARY -> run(signal.runId());
                    case WORKERS -> overview.setWorkers(queries.workerCounts());
                }
                overviewChanged = true;
            } catch (RuntimeException e) {
                log.warn("Live view: could not process {}: {}", signal.encode(), e.getMessage());
            }
        }
    }

    private void second(LiveSignal signal) {
        LiveQueries.SecondRow row = queries.second(signal.runId(), signal.second()).orElse(null);
        if (row == null) {
            return;
        }
        Instant now = clock.instant();
        overview.addSecond(signal.runId(), signal.second(), row.metrics().requests(), row.metrics().failed(), row.digest(),
                row.metrics().p95(), now);
        if (!hub.hasRunSubscribers(signal.runId())) {
            return;
        }
        List<LiveSecond.SegmentShare> shares =
                queries.shares(signal.runId(), signal.second(), signal.second()).getOrDefault(signal.second(), List.of());
        LiveSecond data = new LiveSecond(row.metrics(), shares, row.firstReport(), row.closedAt(), now,
                overview.runWindow(signal.runId(), signal.second(), 10, now));
        boolean updated = signal.kind() == LiveSignal.Kind.SECOND_UPDATED;
        // A re-merged second carries no id: Last-Event-ID must stay at the newest second the client has
        hub.publishRun(signal.runId(), LiveEvent.of(updated ? "second-updated" : "second", updated ? null : Long.toString(signal.second()), data));
        if (!now.isBefore(statusSentAt.getOrDefault(signal.runId(), Instant.EPOCH).plus(STATUS_EVERY))) {
            run(signal.runId());
        }
    }

    /**
     * Publishes the run's state: as {@code status} while it may still change, as {@code summary} once it has
     * ended, its summary is stored and its verdict is no longer PENDING (US-13: the verdict follows the summary
     * by up to half a second; then its streams end). A run that ended without any second has no summary; the
     * browser stops listening when it sees that and the verdict.
     */
    private void run(long runId) {
        RunDetails details;
        try {
            details = runService.get(runId);
        } catch (ApiException e) {
            overview.removeRun(runId);
            return;
        }
        overview.updateRun(details.run());
        if (!hub.hasRunSubscribers(runId)) {
            statusSentAt.remove(runId);
            return;
        }
        statusSentAt.put(runId, clock.instant());
        boolean ended = !(details.run().status() == RunStatus.QUEUED
                || details.run().status() == RunStatus.RUNNING
                || details.run().status() == RunStatus.CANCELLING);
        boolean done = ended && details.summary() != null && details.summary().done()
                && details.run().verdict() != Verdict.PENDING;
        if (done) {
            hub.publishRun(runId, new LiveEvent("summary", null, role -> RunMasking.mask(details, role)));
            hub.completeRun(runId);
        } else {
            hub.publishRun(runId, new LiveEvent("status", null, role -> RunMasking.mask(details, role)));
        }
    }

    private void publishOverviewIfDue() {
        Instant now = clock.instant();
        boolean due = overviewChanged
                ? !now.isBefore(overviewSentAt.plus(OVERVIEW_EVERY))
                : overview.hasRecentData(now) && !now.isBefore(overviewSentAt.plusSeconds(1));
        if (!due || !hub.hasOverviewSubscribers()) {
            return;
        }
        OverviewSnapshot snapshot = overview.snapshot(now);
        hub.publishOverview(new LiveEvent("overview", null, snapshot::forRole));
        overviewSentAt = now;
        overviewChanged = false;
    }
}
