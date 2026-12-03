package dev.ltp.control.run;

import dev.ltp.common.protocol.WorkerProtocol.Assign;
import dev.ltp.common.protocol.WorkerProtocol.Cancel;
import dev.ltp.common.protocol.WorkerProtocol.Command;
import dev.ltp.common.protocol.WorkerProtocol.FinishRequest;
import dev.ltp.control.config.ApiException;
import dev.ltp.control.scenario.ScenarioVersionRepository;
import dev.ltp.control.worker.WorkerCommands;
import dev.ltp.control.worker.WorkerStatus;
import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Moves runs and segments through their states after the start (US-03, decision D3 of the Sprint 2
 * plan):
 *
 * <ol>
 *   <li>Every heartbeat of a worker with an ASSIGNED segment answers with ASSIGN, until the worker reports
 *       that segment as its {@code activeSegment}: the segment is then RUNNING.
 *   <li>When every segment of a run has started, the run is RUNNING.
 *   <li>The worker reports the end of k6 ({@code finish}). Exit code 0 or 99 (the script's own
 *       thresholds) is FINISHED; anything else fails the segment and the run, with the reason.
 *   <li>When every segment has FINISHED, the run is COMPLETED.
 * </ol>
 *
 * A worker that reports a segment the Control Service no longer counts as running gets CANCEL, so no k6
 * keeps loading the target after its run failed. {@link RunWatchdog} fails runs whose workers do not
 * start in time, are lost, or do not finish.
 *
 * <p>Cancel (US-04): the run is CANCELLING ({@link RunService#cancel}). Each heartbeat of one of its
 * workers is answered with CANCEL instead of ASSIGN; the worker stops k6 ({@code docker stop -t 3}),
 * removes the container and reports the end. That report, or an idle heartbeat of a worker that never
 * started its segment, makes the segment CANCELLED; when none is left, the run is CANCELLED. Whatever a
 * worker reports meanwhile (a failing exit code, an idle worker) cancels, never fails. Workers that did
 * not confirm within {@link RunProperties#cancelTimeout} are named on the run by the watchdog
 * ({@link #cancelIfUnconfirmed}).
 *
 * <p>Every change locks the run row first ({@link RunRepository#lockById}), and segments are loaded only
 * after that lock, so concurrent heartbeats, finish reports and the watchdog never work on stale state.
 */
@Service
public class RunCoordinator implements WorkerCommands {

    private static final Logger log = LoggerFactory.getLogger(RunCoordinator.class);

    /** What the common k6 exit codes mean (k6 {@code errext/exitcodes}). */
    static final Map<Integer, String> K6_EXIT_CODES = Map.of(
            RunSegment.NOT_STARTED, "k6 could not be started",
            104, "the k6 options are invalid",
            105, "k6 was stopped from outside",
            107, "the script threw an error",
            108, "the script aborted the test",
            110, "the script marked the test as failed",
            137, "k6 was killed, most likely because it ran out of memory");

    private final RunRepository runs;
    private final RunSegmentRepository segments;
    private final ScenarioVersionRepository versions;
    private final RunProperties properties;
    private final Clock clock;

    RunCoordinator(
            RunRepository runs,
            RunSegmentRepository segments,
            ScenarioVersionRepository versions,
            RunProperties properties,
            Clock clock) {
        this.runs = runs;
        this.segments = segments;
        this.versions = versions;
        this.properties = properties;
        this.clock = clock;
    }

    // --- Heartbeats -----------------------------------------------------------------------------------

    @Override
    @Transactional
    public List<Command> onHeartbeat(long workerId, WorkerStatus reported, Long activeSegment) {
        Set<Long> runIds = new TreeSet<>(segments.findActiveRunIdsOfWorker(workerId));
        if (activeSegment != null) {
            segments.findRunIdById(activeSegment).ifPresent(runIds::add);
        }
        List<Run> locked = lock(runIds);
        Instant now = now();
        List<Command> commands = new ArrayList<>();

        if (activeSegment != null) {
            RunSegment running = segments.findById(activeSegment).orElse(null);
            if (running == null || running.getWorker().getId() != workerId) {
                log.warn("Worker {} runs segment {}, which is not one of its segments: cancelling it", workerId, activeSegment);
                commands.add(new Cancel(activeSegment));
            } else {
                if (running.getStatus() == SegmentStatus.ASSIGNED) {
                    running.markRunning(now);
                    log.info("Run {} segment {} ({}) RUNNING on worker '{}'",
                            running.getRun().getId(), running.getIdx(), running.getSegment(), running.getWorker().getName());
                }
                if (running.getStatus() == SegmentStatus.FAILED
                        || running.getStatus() == SegmentStatus.CANCELLED
                        || running.getRun().getStatus() == RunStatus.CANCELLING) {
                    commands.add(new Cancel(activeSegment));
                }
            }
        }

        for (Run run : locked) {
            List<RunSegment> all = segments.findByRunId(run.getId());
            for (RunSegment segment : all) {
                if (segment.getWorker().getId() != workerId || segment.getId().equals(activeSegment)) {
                    continue;
                }
                boolean cancelling = run.getStatus() == RunStatus.CANCELLING;
                if (segment.getStatus() == SegmentStatus.ASSIGNED && cancelling) {
                    if (reported == WorkerStatus.ONLINE) {
                        // Idle: it never took the segment, so there is nothing to stop
                        cancelSegment(run, segment, null, "never started k6", now);
                    } else {
                        // Busy without a running k6: it may be loading the script of this segment
                        commands.add(new Cancel(segment.getId()));
                    }
                } else if (segment.getStatus() == SegmentStatus.ASSIGNED) {
                    commands.add(assign(run, segment));
                } else if (segment.getStatus() == SegmentStatus.RUNNING && reported == WorkerStatus.ONLINE && cancelling) {
                    // Idle again: k6 is stopped and its container removed, even if the report got lost
                    cancelSegment(run, segment, null, "is idle again", now);
                } else if (segment.getStatus() == SegmentStatus.RUNNING && reported == WorkerStatus.ONLINE) {
                    // The worker is free and runs nothing, but never reported the end: it restarted, or k6 vanished
                    failRun(run, all, "Worker '" + segment.getWorker().getName() + "' stopped running " + describe(segment, run)
                            + " without reporting its end (was it restarted?)", now);
                }
            }
            advance(run, all, now);
        }
        return commands;
    }

    // --- Worker reports -------------------------------------------------------------------------------

    /** The worker reports that k6 of a segment ended (or could not start). Repeated reports are ignored. */
    @Transactional
    public void finish(long workerId, long segmentId, FinishRequest report) {
        long runId = segments.findRunIdById(segmentId)
                .orElseThrow(() -> ApiException.notFound("No segment with id " + segmentId));
        Run run = lock(List.of(runId)).getFirst();
        RunSegment segment = segments.findById(segmentId).orElseThrow();
        if (segment.getWorker().getId() != workerId) {
            throw ApiException.forbidden("Segment " + segmentId + " belongs to another worker");
        }
        if (report.attempt() != segment.getAttempt()) {
            throw ApiException.conflict("Attempt " + report.attempt() + " of segment " + segmentId
                    + " is outdated; the current attempt is " + segment.getAttempt());
        }
        if (!segment.getStatus().isActive()) {
            log.debug("Ignoring repeated end of segment {} ({})", segmentId, segment.getStatus());
            return;
        }
        Instant now = now();
        List<RunSegment> all;
        if (run.getStatus() == RunStatus.CANCELLING) {
            cancelSegment(run, segment, report.exitCode(), "stopped k6 (exit code " + report.exitCode() + ")", now);
            all = segments.findByRunId(runId);
            advance(run, all, now);
            return;
        }
        boolean hasError = report.error() != null && !report.error().isBlank();
        segment.finish(report.exitCode(), hasError, now);
        all = segments.findByRunId(runId);
        if (segment.getStatus() == SegmentStatus.FAILED) {
            failRun(run, all, failureReason(run, segment, report), now);
        } else {
            log.info("Run {} segment {} FINISHED on worker '{}' (exit code {})",
                    runId, segment.getIdx(), segment.getWorker().getName(), report.exitCode());
            advance(run, all, now);
        }
    }

    /**
     * The script of a scenario version, for a worker that holds an active segment of a run of that
     * version; any other worker gets 403.
     */
    @Transactional(readOnly = true)
    public String script(long workerId, long versionId) {
        if (!segments.workerNeedsVersion(workerId, versionId)) {
            throw ApiException.forbidden("No active segment of this worker uses scenario version " + versionId);
        }
        return versions.findById(versionId).orElseThrow().getScript();
    }

    // --- Watchdog checks (RunWatchdog) ----------------------------------------------------------------

    /** Fails a QUEUED run whose workers have not all started k6 within the start timeout. */
    @Transactional
    public void failIfNotStarted(long runId, Instant now) {
        Run run = lock(List.of(runId)).getFirst();
        if (run.getStatus() != RunStatus.QUEUED || !run.getCreatedAt().plus(properties.startTimeout()).isBefore(now)) {
            return;
        }
        List<RunSegment> all = segments.findByRunId(runId);
        String late = all.stream()
                .filter(segment -> !segment.hasStarted())
                .map(segment -> "'" + segment.getWorker().getName() + "' (" + describe(segment, run) + ")")
                .collect(Collectors.joining(", "));
        failRun(run, all, "Not every worker started k6 within " + properties.startTimeout().toSeconds() + " s: " + late, now);
    }

    /**
     * Fails a run that has an active segment on a LOST or OFFLINE worker (reassignment follows in US-07).
     * A CANCELLING run is left to {@link #cancelIfUnconfirmed}: a lost worker cannot confirm anyway.
     */
    @Transactional
    public void failIfWorkerGone(long runId, Instant now) {
        Run run = lock(List.of(runId)).getFirst();
        if (run.getStatus() == RunStatus.CANCELLING) {
            return;
        }
        List<RunSegment> all = segments.findByRunId(runId);
        all.stream()
                .filter(segment -> segment.getStatus().isActive())
                .filter(segment -> segment.getWorker().getStatus() == WorkerStatus.LOST
                        || segment.getWorker().getStatus() == WorkerStatus.OFFLINE)
                .findFirst()
                .ifPresent(segment -> failRun(run, all, "Worker '" + segment.getWorker().getName() + "' "
                        + (segment.getWorker().getStatus() == WorkerStatus.LOST
                                ? "was lost (no heartbeat)"
                                : "was shut down")
                        + " while running " + describe(segment, run), now));
    }

    /** Fails a RUNNING run whose end was not reported in time after its planned end. */
    @Transactional
    public void failIfOverdue(long runId, Instant now) {
        Run run = lock(List.of(runId)).getFirst();
        if (run.getStatus() != RunStatus.RUNNING || !isOverdue(run, now)) {
            return;
        }
        List<RunSegment> all = segments.findByRunId(runId);
        String open = all.stream()
                .filter(segment -> segment.getStatus().isActive())
                .map(segment -> "'" + segment.getWorker().getName() + "'")
                .collect(Collectors.joining(", "));
        failRun(run, all, "The run did not end within " + properties.finishGrace().toSeconds()
                + " s after its planned duration; no end reported by " + open, now);
    }

    /**
     * Ends a CANCELLING run whose workers have not all confirmed the stop within the cancel timeout
     * (US-04): their segments are CANCELLED anyway and the run names those workers. Such a worker gets
     * CANCEL with its next heartbeat if it comes back; otherwise it stops k6 itself at the run's time limit
     * (US-22) and removes leftover containers when it restarts (US-08).
     */
    @Transactional
    public void cancelIfUnconfirmed(long runId, Instant now) {
        Run run = lock(List.of(runId)).getFirst();
        if (run.getStatus() != RunStatus.CANCELLING
                || !run.getCancelRequestedAt().plus(properties.cancelTimeout()).isBefore(now)) {
            return;
        }
        List<RunSegment> open = segments.findByRunId(runId).stream()
                .filter(segment -> segment.getStatus().isActive())
                .toList();
        String workers = open.stream()
                .map(segment -> "'" + segment.getWorker().getName() + "'"
                        + (segment.getWorker().getStatus() == WorkerStatus.LOST ? " (lost)"
                                : segment.getWorker().getStatus() == WorkerStatus.OFFLINE ? " (shut down)" : ""))
                .collect(Collectors.joining(", "));
        open.forEach(segment -> segment.cancel(null, now));
        String note = "Not confirmed within " + properties.cancelTimeout().toSeconds() + " s that k6 stopped on "
                + (open.size() == 1 ? "worker " : "workers ") + workers
                + ". A worker that comes back is told to stop it; k6 also stops at the run's time limit.";
        run.cancelled(note, now);
        log.warn("Run {} CANCELLED: {}", run.getId(), note);
    }

    boolean isOverdue(Run run, Instant now) {
        return run.getStartedAt() != null
                && run.getStartedAt().plusSeconds(run.getDurationSec()).plus(properties.finishGrace()).isBefore(now);
    }

    // --- Internals ------------------------------------------------------------------------------------

    /**
     * RUNNING once every segment has started; COMPLETED once every segment has FINISHED; a CANCELLING run
     * CANCELLED once no segment is active.
     */
    private void advance(Run run, List<RunSegment> all, Instant now) {
        if (run.getStatus() == RunStatus.CANCELLING) {
            if (all.stream().noneMatch(segment -> segment.getStatus().isActive())) {
                run.cancelled(null, now);
                log.info("Run {} CANCELLED: every worker stopped k6", run.getId());
            }
            return;
        }
        if (run.getStatus() == RunStatus.QUEUED && all.stream().allMatch(RunSegment::hasStarted)) {
            run.markRunning(now);
            log.info("Run {} RUNNING: all {} workers started k6", run.getId(), all.size());
        }
        if (run.getStatus() == RunStatus.RUNNING && all.stream().allMatch(s -> s.getStatus() == SegmentStatus.FINISHED)) {
            run.complete(now);
            log.info("Run {} COMPLETED", run.getId());
        }
    }

    /** Fails the run and every segment that still counts as running; their workers then get CANCEL. */
    private void failRun(Run run, List<RunSegment> all, String reason, Instant now) {
        if (run.getStatus() != RunStatus.QUEUED && run.getStatus() != RunStatus.RUNNING) {
            return;
        }
        run.fail(reason, now);
        all.stream().filter(segment -> segment.getStatus().isActive()).forEach(segment -> segment.fail(now));
        log.warn("Run {} FAILED: {}", run.getId(), reason);
    }

    /** A segment of a CANCELLING run is confirmed stopped (US-04). */
    private static void cancelSegment(Run run, RunSegment segment, Integer exitCode, String how, Instant now) {
        segment.cancel(exitCode, now);
        log.info("Run {} segment {} CANCELLED: worker '{}' {}", run.getId(), segment.getIdx(), segment.getWorker().getName(), how);
    }

    private Assign assign(Run run, RunSegment segment) {
        List<String> k6Args = new ArrayList<>();
        run.rpsShare(segment.getIdx()).ifPresent(share -> {
            k6Args.add("--rps");
            k6Args.add(Integer.toString(share));
        });
        return new Assign(
                run.getId(),
                segment.getId(),
                segment.getAttempt(),
                Long.toString(run.getScenarioVersion().getId()),
                segment.getSegment(),
                segment.getSequence(),
                k6Args,
                Map.of("BASE_URL", run.getTargetUrl()),
                K6Entry.generate(run.getProfile(), run.getDurationSec()),
                Math.toIntExact(run.getDurationSec() + properties.stopGrace().toSeconds()),
                // Runs from before V4 have none: the worker then uses its own defaults
                run.getK6Cpus() == null ? 0 : run.getK6Cpus().doubleValue(),
                run.getK6MemoryMb() == null ? 0 : run.getK6MemoryMb());
    }

    static String failureReason(Run run, RunSegment segment, FinishRequest report) {
        String worker = "'" + segment.getWorker().getName() + "'";
        boolean hasError = report.error() != null && !report.error().isBlank();
        if (hasError && report.exitCode() == RunSegment.NOT_STARTED) {
            return "Worker " + worker + " could not run " + describe(segment, run) + ": " + report.error().strip();
        }
        if (hasError) {
            return "k6 on worker " + worker + " (" + describe(segment, run) + "): " + report.error().strip();
        }
        String meaning = K6_EXIT_CODES.get(report.exitCode());
        return "k6 on worker " + worker + " (" + describe(segment, run) + ") ended with exit code " + report.exitCode()
                + (meaning == null ? "" : ": " + meaning);
    }

    private static String describe(RunSegment segment, Run run) {
        return "segment " + (segment.getIdx() + 1) + " of " + run.getWorkerCount();
    }

    /** Locks the runs in id order, so two transactions that lock several runs cannot deadlock. */
    private List<Run> lock(Collection<Long> runIds) {
        return new TreeSet<>(runIds).stream()
                .map(id -> runs.lockById(id).orElseThrow(() -> ApiException.notFound("No run with id " + id)))
                .toList();
    }

    private Instant now() {
        return clock.instant().truncatedTo(ChronoUnit.MICROS);
    }
}
