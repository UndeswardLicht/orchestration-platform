package dev.ltp.worker.runner;

import dev.ltp.common.logging.Correlation;
import dev.ltp.common.protocol.WorkerProtocol.Assign;
import dev.ltp.common.protocol.WorkerProtocol.Cancel;
import dev.ltp.common.protocol.WorkerProtocol.Command;
import dev.ltp.common.protocol.WorkerProtocol.FinishRequest;
import dev.ltp.common.protocol.WorkerProtocol.WorkerStatus;
import dev.ltp.worker.heartbeat.SegmentWork;
import dev.ltp.worker.registration.ControlClient;
import dev.ltp.worker.registration.Patience;
import dev.ltp.worker.registration.Registration;
import dev.ltp.worker.reporter.MetricsReporter;
import dev.ltp.worker.tailer.EgressCheck;
import java.time.Duration;
import java.util.List;
import java.util.Objects;
import java.util.OptionalInt;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.RestClientException;

/**
 * Runs the segments the Control Service assigns, one at a time (US-03):
 *
 * <ol>
 *   <li>ASSIGN while idle: load the script, start k6 ({@link SegmentRunner}). Heartbeats say BUSY; once the
 *       container runs they also name the segment as {@code activeSegment}, which tells the Control
 *       Service that k6 started. A heartbeat goes out at once instead of waiting for the next interval.
 *   <li>While k6 runs, send its per-second metrics ({@link MetricsReporter}, T-05).
 *   <li>Wait for k6 to exit, send the last seconds, report the exit code ({@code finish}), remove the
 *       container and its files.
 *       Heartbeats keep naming the segment until the report is delivered, so the Control Service never
 *       sees an idle worker with a segment it still counts as running.
 *   <li>ASSIGN for the segment that already runs is the normal repeat and is ignored; an ASSIGN for another
 *       segment while busy is refused with a warning (the Control Service gives one at a time).
 *   <li>CANCEL for the running segment stops its container ({@code docker stop}: k6 gets 3 s to end, then
 *       it is killed). The last seconds are sent, the container removed, and the end reported like any
 *       other, which tells the Control Service that the container is gone (US-04). CANCEL while the
 *       script is still loading starts no k6 and reports exit code {@code -1}. The Control Service
 *       ignores the report if it already counts the segment as ended (its run failed).
 * </ol>
 *
 * If the worker cannot load the script or start k6, it reports exit code {@code -1} with the error, so
 * the run fails at once with a reason instead of after the start timeout.
 *
 * <p>k6 that still runs {@link Assign#stopAfterSec} after its start (the run's duration plus a grace
 * period, US-22) is stopped, and the end is reported with k6's exit code and the reason, which fails the
 * run.
 *
 * <p>Missing seconds (DEF-17): the last seconds and the end report are delivered with {@link Patience}, which
 * covers a restart of the Control Service. If seconds are still missing after that, the end is reported with
 * that reason, which fails the run: its results would cover only a part of it.
 *
 * <p>Egress (T-06): when k6 reports a request to a host other than {@link Assign#allowedHost}, the worker
 * stops k6 like on CANCEL and reports the end with that host ({@code foreignHost}) and the reason, which
 * fails the run. A foreign request in k6's last lines, read after k6 exited, is reported the same way.
 */
public class SegmentExecutor implements SegmentWork {

    /** k6 exit code meaning "could not be started" (same value as the Control Service's). */
    public static final int NOT_STARTED = -1;

    /** k6 exit codes of a run that went to its end: 99 means that the script's own thresholds were crossed. */
    static final int K6_PASSED = 0;

    static final int K6_THRESHOLDS_CROSSED = 99;

    /** Upper bound for one segment if the Control Service sends no {@link Assign#stopAfterSec}. */
    public static final Duration MAX_SEGMENT_TIME = Duration.ofHours(2);

    /** How long to wait for the exit code after stopping k6 that ran too long. */
    static final Duration EXIT_AFTER_STOP = Duration.ofSeconds(10);

    /** Exit code reported when k6 ran too long and its exit code cannot be read: killed. */
    static final int KILLED = 137;

    /** Time k6 gets between SIGTERM and SIGKILL on CANCEL (ADR-0007: it ends in about 2 s). */
    static final Duration STOP_GRACE = Duration.ofSeconds(3);

    private static final Logger log = LoggerFactory.getLogger(SegmentExecutor.class);

    /** How long after a second's end k6's samples for it are awaited (ADR-0007: k6 writes in order). */
    public static final Duration METRICS_GRACE = Duration.ofMillis(500);

    private final ControlClient control;
    private final SegmentRunner runner;
    private final Duration maxSegmentTime;
    private final Duration metricsGrace;
    private final Patience patience;
    private volatile Runnable onStateChange = () -> {};
    private volatile Registration registration;

    // Guarded by this
    private Assign current;
    private K6Segment container;
    private boolean cancelled;
    private String foreignHost;

    public SegmentExecutor(ControlClient control, SegmentRunner runner) {
        this(control, runner, MAX_SEGMENT_TIME, METRICS_GRACE, Patience.DEFAULT);
    }

    /**
     * @param maxSegmentTime how long k6 may run if the assignment has no {@link Assign#stopAfterSec}
     * @param metricsGrace how long after a second's end its samples are awaited ({@link MetricsReporter})
     * @param patience how long the last seconds and the end report are tried
     */
    public SegmentExecutor(
            ControlClient control, SegmentRunner runner, Duration maxSegmentTime, Duration metricsGrace, Patience patience) {
        this.control = control;
        this.runner = runner;
        this.maxSegmentTime = maxSegmentTime;
        this.metricsGrace = metricsGrace;
        this.patience = patience;
    }

    @Override
    public synchronized State state() {
        if (current == null) {
            return State.IDLE;
        }
        return new State(WorkerStatus.BUSY, container == null || cancelled ? null : current.segmentId());
    }

    @Override
    public void onStateChange(Runnable listener) {
        this.onStateChange = Objects.requireNonNull(listener);
    }

    @Override
    public void prepare() {
        try {
            runner.prepare();
        } catch (RuntimeException e) {
            log.warn("Could not prepare the k6 image ({}); trying again at the first run", e.getMessage());
        }
    }

    @Override
    public void handle(List<Command> commands, Registration registration) {
        this.registration = registration;
        for (Command command : commands) {
            switch (command) {
                case Assign assign -> assign(assign);
                case Cancel cancel -> cancel(cancel.segmentId());
            }
        }
    }

    private void assign(Assign assign) {
        synchronized (this) {
            if (current != null) {
                if (current.segmentId() != assign.segmentId() || current.attempt() != assign.attempt()) {
                    log.warn("Refusing segment {} of run {}: still busy with segment {}",
                            assign.segmentId(), assign.runId(), current.segmentId());
                }
                return;
            }
            current = assign;
            container = null;
            cancelled = false;
            foreignHost = null;
        }
        // The segment's thread keeps the correlation ID of the heartbeat that assigned it, so the script
        // download, the metrics and the end report carry it too; its log lines also name run and segment
        Runnable task;
        try (Correlation.Scope run = Correlation.put(Correlation.RUN_ID, assign.runId());
                Correlation.Scope segment = Correlation.put(Correlation.SEGMENT_ID, assign.segmentId())) {
            log.info("Assigned run {} segment {} ({}, attempt {})", assign.runId(), assign.segmentId(), assign.segment(), assign.attempt());
            task = Correlation.inheriting(() -> execute(assign));
        }
        Thread.ofVirtual().name("segment-" + assign.segmentId()).start(task);
    }

    private void cancel(long segmentId) {
        K6Segment toStop;
        synchronized (this) {
            if (current == null || current.segmentId() != segmentId || cancelled) {
                return;
            }
            cancelled = true;
            toStop = container;
        }
        log.warn("The Control Service cancelled segment {}: stopping k6", segmentId);
        if (toStop != null) {
            Thread.ofVirtual().name("cancel-" + segmentId).start(Correlation.inheriting(() -> runner.stop(toStop, STOP_GRACE)));
        }
        onStateChange.run();
    }

    /**
     * k6 sent a request to another host than the run's verified one (T-06): stop it like on CANCEL. Called
     * once per segment from the metrics reporter's thread.
     */
    private void stopForForeignHost(Assign assign, String host) {
        K6Segment toStop;
        synchronized (this) {
            if (current != assign || foreignHost != null) {
                return;
            }
            foreignHost = host;
            toStop = cancelled ? null : container;
        }
        log.warn("k6 of run {} segment {} sent a request to '{}', which is not the run's target host '{}': stopping k6",
                assign.runId(), assign.segmentId(), host, assign.allowedHost());
        if (toStop != null) {
            Thread.ofVirtual().name("egress-" + assign.segmentId())
                    .start(Correlation.inheriting(() -> runner.stop(toStop, STOP_GRACE)));
        }
    }

    private synchronized String foreignHost() {
        return foreignHost;
    }

    private void execute(Assign assign) {
        K6Segment started = null;
        MetricsReporter metrics = null;
        int exitCode = NOT_STARTED;
        String error = null;
        String overrun = null;
        String k6Errors = null;
        String missing = null;
        try {
            String script = control.script(registration, assign.scriptRef());
            if (isCancelled()) {
                return;
            }
            started = runner.start(assign, script);
            boolean stopNow;
            synchronized (this) {
                container = started;
                stopNow = cancelled;
            }
            if (stopNow) {
                runner.stop(started, STOP_GRACE);
            }
            Registration sender = registration;
            EgressCheck egress = assign.allowedHost() == null ? null : new EgressCheck(assign.allowedHost());
            metrics = new MetricsReporter(
                    batch -> control.metrics(sender, assign.segmentId(), batch),
                    assign.segmentId(), assign.attempt(), started.outputFile(), metricsGrace,
                    egress, host -> stopForForeignHost(assign, host), patience).start();
            onStateChange.run();
            Duration stopAfter = stopAfter(assign);
            OptionalInt exit = runner.awaitExit(started, stopAfter);
            if (exit.isPresent()) {
                exitCode = exit.getAsInt();
                log.info("k6 of run {} segment {} exited with code {}", assign.runId(), assign.segmentId(), exitCode);
            } else if (!isCancelled()) {
                log.warn("k6 of run {} segment {} still runs {} s after its start: stopping it",
                        assign.runId(), assign.segmentId(), stopAfter.toSeconds());
                runner.stop(started, STOP_GRACE);
                exitCode = runner.awaitExit(started, EXIT_AFTER_STOP).orElse(KILLED);
                overrun = "k6 was still running " + stopAfter.toSeconds()
                        + " s after its start (the run's duration plus the grace period) and was stopped";
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            error = "The worker was interrupted";
        } catch (RuntimeException e) {
            error = describe(started, e);
            log.error("Run {} segment {} (scenario version id {}): {}",
                    assign.runId(), assign.segmentId(), assign.scriptRef(), error, e);
            if (started != null) {
                runner.stop(started, STOP_GRACE);
            }
        } finally {
            if (metrics != null) {
                // The last seconds, before the files go and before the end is reported. Metrics trouble
                // must never keep the container or hold back the end of the segment
                try {
                    missing = PlainReasons.missingSeconds(metrics.finish().dropped());
                } catch (RuntimeException e) {
                    missing = PlainReasons.missingSeconds(1);
                    log.error("Run {} segment {}: could not send the last metrics", assign.runId(), assign.segmentId(), e);
                }
            }
            if (started != null) {
                if (!isCancelled()) {
                    k6Errors = runner.errorLines(started);
                }
                runner.remove(started);
            }
            // A foreign request may also be in the lines read after k6 exited
            String foreign = foreignHost();
            if (foreign == null && metrics != null) {
                foreign = metrics.foreignHost();
            }
            // k6's own failure says more than the seconds that are missing because of it
            boolean ended = exitCode == K6_PASSED || exitCode == K6_THRESHOLDS_CROSSED;
            String reason = foreign == null
                    ? overrun == null && ended ? missing : overrun
                    : "k6 sent a request to '" + foreign + "', which is not the run's target host '"
                            + assign.allowedHost() + "'";
            // Also after CANCEL: the report is the Control Service's confirmation that k6 is gone (US-04)
            FinishRequest finish = error != null
                    ? new FinishRequest(assign.attempt(), NOT_STARTED, null, error, foreign, k6Errors)
                    : new FinishRequest(assign.attempt(), exitCode, null, reason, foreign, k6Errors);
            report(assign, finish);
            synchronized (this) {
                current = null;
                container = null;
                cancelled = false;
                foreignHost = null;
            }
            onStateChange.run();
        }
    }

    /** Delivers the end of a segment; keeps trying while the Control Service is unreachable ({@link Patience}). */
    private void report(Assign assign, FinishRequest finish) {
        Patience.Tries tries = patience.tries();
        while (true) {
            try {
                control.finish(registration, assign.segmentId(), finish);
                return;
            } catch (HttpClientErrorException e) {
                log.warn("The Control Service refused the end of segment {}: {}", assign.segmentId(), e.getStatusCode());
                return;
            } catch (RestClientException e) {
                if (!tries.again()) {
                    log.error("Could not report the end of segment {}: {}", assign.segmentId(), e.getMessage());
                    return;
                }
            }
        }
    }

    private Duration stopAfter(Assign assign) {
        return assign.stopAfterSec() > 0 ? Duration.ofSeconds(assign.stopAfterSec()) : maxSegmentTime;
    }

    /** How long after its start the worker stops k6 of this assignment at the latest (container label). */
    static Duration latestStop(Assign assign) {
        return assign.stopAfterSec() > 0 ? Duration.ofSeconds(assign.stopAfterSec()) : MAX_SEGMENT_TIME;
    }

    /** For the user, in plain words; the exception goes to the log. */
    private static String describe(K6Segment started, RuntimeException e) {
        if (e instanceof RestClientException notLoaded && started == null) {
            return PlainReasons.cannotLoadScript(notLoaded);
        }
        return started == null ? PlainReasons.cannotStart(e) : PlainReasons.lostTrack(e);
    }

    private synchronized boolean isCancelled() {
        return cancelled;
    }
}
