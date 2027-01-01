package dev.ltp.control.run;

import dev.ltp.common.protocol.WorkerProtocol.Assign;
import dev.ltp.common.protocol.WorkerProtocol.Cancel;
import dev.ltp.common.protocol.WorkerProtocol.Command;
import dev.ltp.common.protocol.WorkerProtocol.FinishRequest;
import dev.ltp.control.audit.Audit;
import dev.ltp.control.config.ApiException;
import dev.ltp.control.run.SegmentAttempt.EndedBecause;
import dev.ltp.control.scenario.ScenarioVersionRepository;
import dev.ltp.control.worker.Worker;
import dev.ltp.control.worker.WorkerCommands;
import dev.ltp.control.worker.WorkerProperties;
import dev.ltp.control.worker.WorkerStatus;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.LinkedHashMap;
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
 * <p>Reassignment (US-07): the active segment of a worker that is lost, shut down or restarted is reissued
 * as its next attempt, with the time left until the run's planned end, to a free worker
 * ({@link #reassignIfWorkerGone}); a restarted worker takes its own segment back. If no worker is free,
 * the segment waits up to {@link RunProperties#reissueWait} after the loss, then the run fails. With less
 * than {@link RunProperties#reissueMinLeft} left the segment ends LOST instead, and a segment is reissued
 * at most {@link RunProperties#maxReissues} times.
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
            100, "the script's setup() took too long",
            101, "the script's teardown() took too long",
            104, "the k6 options are invalid",
            105, "k6 was stopped from outside",
            107, "the script threw an error",
            108, "the script aborted the test",
            110, "the script marked the test as failed",
            137, "k6 was killed, most likely because it ran out of memory");

    private final RunRepository runs;
    private final RunSegmentRepository segments;
    private final SegmentAttemptRepository attempts;
    private final FreeWorkers freeWorkers;
    private final ScenarioVersionRepository versions;
    private final RunProperties properties;
    private final WorkerProperties workerProperties;
    private final Audit audit;
    private final Clock clock;

    RunCoordinator(
            RunRepository runs,
            RunSegmentRepository segments,
            SegmentAttemptRepository attempts,
            FreeWorkers freeWorkers,
            ScenarioVersionRepository versions,
            RunProperties properties,
            WorkerProperties workerProperties,
            Audit audit,
            Clock clock) {
        this.runs = runs;
        this.segments = segments;
        this.attempts = attempts;
        this.freeWorkers = freeWorkers;
        this.versions = versions;
        this.properties = properties;
        this.workerProperties = workerProperties;
        this.audit = audit;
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
                        || running.getStatus() == SegmentStatus.LOST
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
                    commands.add(assign(run, segment, now));
                } else if (segment.getStatus() == SegmentStatus.RUNNING && reported == WorkerStatus.ONLINE && cancelling) {
                    // Idle again: k6 is stopped and its container removed, even if the report got lost
                    cancelSegment(run, segment, null, "is idle again", now);
                } else if (segment.getStatus() == SegmentStatus.RUNNING && reported == WorkerStatus.ONLINE) {
                    // The worker is free and runs nothing, but never reported the end: it restarted, or k6 vanished
                    if (isOverdue(run, now)) {
                        // It gave up reporting while this service was away: seconds may be missing (DEF-17)
                        failOverdue(run, all, now);
                    } else if (run.getStatus() == RunStatus.RUNNING) {
                        if (!endedInstead(run, all, segment, EndedBecause.RESTARTED, now)) {
                            // It is free again, so it takes its own segment back (US-07)
                            reissue(run, segment, segment.getWorker(), EndedBecause.RESTARTED, now);
                            commands.add(assign(run, segment, now));
                        }
                    } else {
                        failRun(run, all, gone(segment, run, EndedBecause.RESTARTED) + ", before every worker had started k6", now);
                    }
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
        // A worker whose attempt was reissued gets 409 like any outdated attempt, not 403 (US-07)
        if (segment.getWorker().getId() != workerId && !attempts.ranBefore(segmentId, report.attempt(), workerId)) {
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
        boolean foreign = report.foreignHost() != null && !report.foreignHost().isBlank();
        if (foreign) {
            auditEgressViolation(run, segment, report.foreignHost().strip());
        }
        List<RunSegment> all;
        if (run.getStatus() == RunStatus.CANCELLING) {
            cancelSegment(run, segment, report.exitCode(), "stopped k6 (exit code " + report.exitCode() + ")", now);
            all = segments.findByRunId(runId);
            advance(run, all, now);
            return;
        }
        boolean hasError = foreign || report.error() != null && !report.error().isBlank();
        segment.finish(report.exitCode(), hasError, now);
        all = segments.findByRunId(runId);
        run.k6Reported(report.k6Errors(), segment.getStatus() == SegmentStatus.FAILED);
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
     * A run with an active segment on a LOST or OFFLINE worker (US-07). A RUNNING run gets each such
     * segment reissued to a free worker, or waits for one up to {@link RunProperties#reissueWait} after
     * the loss, then fails; with too little time left the segment ends LOST instead. A QUEUED run fails:
     * it has no planned end yet that a replacement could run to. A CANCELLING run is left to {@link
     * #cancelIfUnconfirmed}: a lost worker cannot confirm anyway.
     */
    @Transactional
    public void reassignIfWorkerGone(long runId, Instant now) {
        Run run = lock(List.of(runId)).getFirst();
        if (run.getStatus() != RunStatus.QUEUED && run.getStatus() != RunStatus.RUNNING) {
            return;
        }
        List<RunSegment> all = segments.findByRunId(runId);
        List<RunSegment> orphans = new ArrayList<>(all.stream()
                .filter(segment -> segment.getStatus().isActive())
                .filter(segment -> isGone(segment.getWorker()))
                .toList());
        if (orphans.isEmpty()) {
            return;
        }
        if (run.getStatus() == RunStatus.QUEUED) {
            RunSegment first = orphans.getFirst();
            failLost(run, all, gone(first, run, endedBecause(first.getWorker())) + ", before every worker had started k6", now);
            return;
        }
        // The longest-waiting segment gets the first free worker
        orphans.sort(Comparator.comparing(segment -> goneAt(segment.getWorker())));
        List<RunSegment> toReissue = new ArrayList<>();
        for (RunSegment segment : orphans) {
            if (endedInstead(run, all, segment, endedBecause(segment.getWorker()), now)) {
                if (run.getStatus() == RunStatus.FAILED) {
                    return;
                }
            } else {
                toReissue.add(segment);
            }
        }
        if (!toReissue.isEmpty()) {
            List<Worker> free = freeWorkers.lock(
                    toReissue.size(),
                    run.getK6Cpus() == null ? BigDecimal.ZERO : run.getK6Cpus(),
                    run.getK6MemoryMb() == null ? 0 : run.getK6MemoryMb());
            if (free.size() < toReissue.size()) {
                RunSegment waiting = toReissue.get(free.size());
                if (!now.isBefore(goneAt(waiting.getWorker()).plus(properties.reissueWait()))) {
                    failLost(run, all, gone(waiting, run, endedBecause(waiting.getWorker()))
                            + ", and no free worker took it over within " + properties.reissueWait().toSeconds() + " s", now);
                    return;
                }
                log.debug("Run {}: {} segment(s) wait for a free worker", runId, toReissue.size() - free.size());
            }
            for (int i = 0; i < free.size(); i++) {
                RunSegment segment = toReissue.get(i);
                reissue(run, segment, free.get(i), endedBecause(segment.getWorker()), now);
            }
        }
        advance(run, all, now);
    }

    /** Fails a RUNNING run whose end was not reported in time after its planned end. */
    @Transactional
    public void failIfOverdue(long runId, Instant now) {
        Run run = lock(List.of(runId)).getFirst();
        if (run.getStatus() != RunStatus.RUNNING || !isOverdue(run, now)) {
            return;
        }
        failOverdue(run, segments.findByRunId(runId), now);
    }

    private void failOverdue(Run run, List<RunSegment> all, Instant now) {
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
        // A LOST segment (US-07) ended early but did not fail: the run completes without its last seconds
        if (run.getStatus() == RunStatus.RUNNING && all.stream()
                .allMatch(s -> s.getStatus() == SegmentStatus.FINISHED || s.getStatus() == SegmentStatus.LOST)) {
            run.complete(now);
            log.info("Run {} COMPLETED{}", run.getId(), run.isReassigned() ? " (a worker was replaced)" : "");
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

    /**
     * Ends an orphaned segment without a reissue, if it must: the run fails if the segment was already
     * reissued {@link RunProperties#maxReissues} times; the segment ends LOST if less than {@link
     * RunProperties#reissueMinLeft} is left until the planned end. Returns whether it did either.
     */
    private boolean endedInstead(Run run, List<RunSegment> all, RunSegment segment, EndedBecause why, Instant now) {
        int reissues = segment.getAttempt() - 1;
        if (reissues >= properties.maxReissues()) {
            failLost(run, all, gone(segment, run, why) + "; it was already reissued " + reissues
                    + (reissues == 1 ? " time" : " times") + ", so it is not reissued again", now);
            return true;
        }
        Duration left = Duration.between(now, run.plannedEnd());
        if (left.compareTo(properties.reissueMinLeft()) < 0) {
            String from = segment.getWorker().getName();
            segment.lose(now);
            run.markReassigned();
            long seconds = Math.max(0, left.toSeconds());
            log.warn("Run {} {} LOST: {}; only {} s were left, so it is not reissued",
                    run.getId(), describe(segment, run), gone(segment, run, why), seconds);
            Map<String, Object> details = reassignDetails(run, segment, from, why);
            details.put("outcome", "LOST");
            details.put("secondsLeft", seconds);
            audit.recordSystem("run.reassigned", details);
            return true;
        }
        return false;
    }

    /**
     * Moves the segment on to {@code to} as its next attempt (US-07); the attempt it leaves behind is kept.
     * {@code to} gets ASSIGN with the time left until the run's planned end at its next heartbeat.
     */
    private void reissue(Run run, RunSegment segment, Worker to, EndedBecause why, Instant now) {
        String from = segment.getWorker().getName();
        attempts.save(new SegmentAttempt(segment, why, now));
        segment.reissue(to, now);
        run.markReassigned();
        log.warn("Run {} {} reissued as attempt {}: worker '{}' {}, now on worker '{}'",
                run.getId(), describe(segment, run), segment.getAttempt(), from, how(why), to.getName());
        Map<String, Object> details = reassignDetails(run, segment, from, why);
        details.put("to", to.getName());
        details.put("attempt", segment.getAttempt());
        audit.recordSystem("run.reassigned", details);
    }

    /** Fails the run because of a lost worker, and records it in the audit log (US-07). */
    private void failLost(Run run, List<RunSegment> all, String reason, Instant now) {
        failRun(run, all, reason, now);
        Map<String, Object> details = new LinkedHashMap<>();
        details.put("run", run.getId());
        details.put("reason", run.getFailureReason());
        audit.recordSystem("run.failed", details);
    }

    private static Map<String, Object> reassignDetails(Run run, RunSegment segment, String from, EndedBecause why) {
        Map<String, Object> details = new LinkedHashMap<>();
        details.put("run", run.getId());
        details.put("segment", segment.getIdx() + 1);
        details.put("from", from);
        details.put("because", why.name());
        return details;
    }

    private boolean isGone(Worker worker) {
        return worker.getStatus() == WorkerStatus.LOST || worker.getStatus() == WorkerStatus.OFFLINE;
    }

    private static EndedBecause endedBecause(Worker worker) {
        return worker.getStatus() == WorkerStatus.OFFLINE ? EndedBecause.OFFLINE : EndedBecause.LOST;
    }

    /** When the worker was given up: its last heartbeat, plus the heartbeat timeout if it is LOST. */
    private Instant goneAt(Worker worker) {
        return worker.getStatus() == WorkerStatus.LOST
                ? worker.getLastHeartbeatAt().plus(workerProperties.heartbeatTimeout())
                : worker.getLastHeartbeatAt();
    }

    private static String how(EndedBecause why) {
        return switch (why) {
            case LOST -> "was lost (no heartbeat)";
            case OFFLINE -> "was shut down";
            case RESTARTED -> "stopped running it without reporting its end (was it restarted?)";
        };
    }

    private static String gone(RunSegment segment, Run run, EndedBecause why) {
        String worker = "Worker '" + segment.getWorker().getName() + "'";
        return why == EndedBecause.RESTARTED
                ? worker + " stopped running " + describe(segment, run) + " without reporting its end (was it restarted?)"
                : worker + " " + how(why) + " while running " + describe(segment, run);
    }

    /** A segment of a CANCELLING run is confirmed stopped (US-04). */
    private static void cancelSegment(Run run, RunSegment segment, Integer exitCode, String how, Instant now) {
        segment.cancel(exitCode, now);
        log.info("Run {} segment {} CANCELLED: worker '{}' {}", run.getId(), segment.getIdx(), segment.getWorker().getName(), how);
    }

    /**
     * The ASSIGN command of the segment's current attempt. A reissued attempt (US-07) runs only the time
     * left until the run's planned end, and its hard stop (US-22) is the planned end plus the grace, so
     * the replacement ends with the others.
     */
    private Assign assign(Run run, RunSegment segment, Instant now) {
        int durationSec = run.getDurationSec();
        int stopAfterSec = Math.toIntExact(run.getDurationSec() + properties.stopGrace().toSeconds());
        if (segment.getAttempt() > 1 && run.plannedEnd() != null) {
            durationSec = Math.max(1, secondsUntil(now, run.plannedEnd()));
            stopAfterSec = Math.max(1, secondsUntil(now, run.plannedEnd().plus(properties.stopGrace())));
        }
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
                K6Entry.generate(run.getProfile(), durationSec),
                stopAfterSec,
                // Runs from before V4 have none: the worker then uses its own defaults
                run.getK6Cpus() == null ? 0 : run.getK6Cpus().doubleValue(),
                run.getK6MemoryMb() == null ? 0 : run.getK6MemoryMb(),
                // T-06: the worker stops k6 on the first request to any other host
                run.getTargetHost());
    }

    /**
     * k6 of a segment sent a request to a host other than the run's verified target, and its worker stopped
     * it (T-06). Recorded even when the run is being cancelled anyway.
     */
    private void auditEgressViolation(Run run, RunSegment segment, String host) {
        log.warn("Run {} {}: k6 on worker '{}' sent a request to '{}', which is not the run's target host '{}'",
                run.getId(), describe(segment, run), segment.getWorker().getName(), host, run.getTargetHost());
        Map<String, Object> details = new LinkedHashMap<>();
        details.put("run", run.getId());
        details.put("segment", segment.getIdx() + 1);
        details.put("worker", segment.getWorker().getName());
        details.put("host", host);
        details.put("target", run.getTargetHost());
        audit.recordSystem(Audit.EGRESS_VIOLATION, details);
    }

    static String failureReason(Run run, RunSegment segment, FinishRequest report) {
        String worker = "'" + segment.getWorker().getName() + "'";
        if (report.foreignHost() != null && !report.foreignHost().isBlank()) {
            return "The script sent a request to '" + report.foreignHost().strip() + "', which is not this run's "
                    + "verified target host '" + run.getTargetHost() + "', so worker " + worker + " stopped k6 ("
                    + describe(segment, run) + ") and the run was aborted. A redirect to another host counts too: "
                    + "start the run against the host it redirects to, or set redirects: 0 in the script";
        }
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

    /** Whole seconds from {@code now} to {@code end}, rounded up. */
    static int secondsUntil(Instant now, Instant end) {
        long millis = Duration.between(now, end).toMillis();
        return Math.toIntExact(Math.ceilDiv(millis, 1000));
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
