package dev.ltp.control.run;

import dev.ltp.common.logging.Correlation;
import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Every second, fails runs that cannot end well (US-03): workers that did not start k6 within the start
 * timeout, and runs whose end was never reported. Reissues the segments of workers that became LOST or
 * OFFLINE during a run, or fails the run if that is not possible (US-07). Also ends cancelled runs whose workers did not all confirm the
 * stop in time (US-04). Each run is checked in its own transaction under its row lock, so
 * one broken run does not hold up the others.
 */
@Component
class RunWatchdog {

    private static final Logger log = LoggerFactory.getLogger(RunWatchdog.class);

    private final RunRepository runs;
    private final RunSegmentRepository segments;
    private final RunCoordinator coordinator;
    private final RunProperties properties;
    private final Clock clock;

    RunWatchdog(
            RunRepository runs,
            RunSegmentRepository segments,
            RunCoordinator coordinator,
            RunProperties properties,
            Clock clock) {
        this.runs = runs;
        this.segments = segments;
        this.coordinator = coordinator;
        this.properties = properties;
        this.clock = clock;
    }

    @Scheduled(fixedDelay = 1000, initialDelay = 1000)
    void tick() {
        check(clock.instant());
    }

    /** One pass over all active runs at {@code now}; tests call it directly. */
    void check(Instant checkTime) {
        Instant now = checkTime.truncatedTo(ChronoUnit.MICROS);
        for (long runId : runs.findQueuedCreatedBefore(now.minus(properties.startTimeout()))) {
            guarded(runId, () -> coordinator.failIfNotStarted(runId, now));
        }
        for (long runId : segments.findActiveRunIdsOnGoneWorkers()) {
            guarded(runId, () -> coordinator.reassignIfWorkerGone(runId, now));
        }
        for (long runId : runs.findCancellingRequestedBefore(now.minus(properties.cancelTimeout()))) {
            guarded(runId, () -> coordinator.cancelIfUnconfirmed(runId, now));
        }
        for (Run run : runs.findRunning()) {
            if (coordinator.isOverdue(run, now)) {
                guarded(run.getId(), () -> coordinator.failIfOverdue(run.getId(), now));
            }
        }
    }

    /** One run's check: its failure is logged and does not stop the others; its log lines carry the run ID. */
    private static void guarded(long runId, Runnable check) {
        try (Correlation.Scope run = Correlation.put(Correlation.RUN_ID, runId)) {
            check.run();
        } catch (RuntimeException e) {
            log.error("Checking run {} failed", runId, e);
        }
    }
}
