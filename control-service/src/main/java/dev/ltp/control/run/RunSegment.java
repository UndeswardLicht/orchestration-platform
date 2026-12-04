package dev.ltp.control.run;

import dev.ltp.control.worker.Worker;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.FetchType;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.Table;
import java.time.Instant;
import java.util.Objects;

/**
 * One k6 execution segment of a run, run by one worker (US-03, US-05). A worker holds at most one
 * ASSIGNED or RUNNING segment (partial unique index in V2). Status changes follow {@link RunTransitions}.
 */
@Entity
@Table(name = "run_segments")
public class RunSegment {

    /** Exit code the worker reports when it could not start k6 at all. */
    public static final int NOT_STARTED = -1;

    /** Exit codes of a segment that ended normally: 0, and 99 when the script's own thresholds failed. */
    static boolean isNormalExit(int exitCode) {
        return exitCode == 0 || exitCode == 99;
    }

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "run_id", nullable = false)
    private Run run;

    @Column(nullable = false)
    private int idx;

    @Column(nullable = false, length = 64)
    private String segment;

    @Column(nullable = false, length = 4096)
    private String sequence;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "worker_id", nullable = false)
    private Worker worker;

    @Column(nullable = false)
    private int attempt;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 16)
    private SegmentStatus status;

    @Column(name = "assigned_at", nullable = false)
    private Instant assignedAt;

    @Column(name = "started_at")
    private Instant startedAt;

    @Column(name = "finished_at")
    private Instant finishedAt;

    @Column(name = "exit_code")
    private Integer exitCode;

    protected RunSegment() {}

    public RunSegment(Run run, int idx, String segment, String sequence, Worker worker, Instant now) {
        this.run = Objects.requireNonNull(run);
        this.idx = idx;
        this.segment = Objects.requireNonNull(segment);
        this.sequence = Objects.requireNonNull(sequence);
        this.worker = Objects.requireNonNull(worker);
        this.attempt = 1;
        this.status = SegmentStatus.ASSIGNED;
        this.assignedAt = Objects.requireNonNull(now);
    }

    /** The worker reported that k6 runs: ASSIGNED → RUNNING. */
    void markRunning(Instant now) {
        RunTransitions.check(status, SegmentStatus.RUNNING);
        status = SegmentStatus.RUNNING;
        startedAt = now;
    }

    /**
     * k6 ended with {@code exitCode}: FINISHED for a normal exit, else FAILED; a segment the worker reports
     * with an error (for example k6 stopped for running too long, US-22) always FAILED. A segment whose k6
     * ran but ended before its start was reported counts as started at its end.
     */
    void finish(int exitCode, boolean withError, Instant now) {
        SegmentStatus next = isNormalExit(exitCode) && !withError ? SegmentStatus.FINISHED : SegmentStatus.FAILED;
        RunTransitions.check(status, next);
        if (startedAt == null && exitCode != NOT_STARTED) {
            startedAt = now;
        }
        status = next;
        this.exitCode = exitCode;
        finishedAt = now;
    }

    /**
     * The run was cancelled (US-04) and the worker stopped k6 ({@code exitCode} as it reported it, or
     * {@code null}), or did not confirm in time: → CANCELLED.
     */
    void cancel(Integer exitCode, Instant now) {
        RunTransitions.check(status, SegmentStatus.CANCELLED);
        if (startedAt == null && exitCode != null && exitCode != NOT_STARTED) {
            startedAt = now;
        }
        status = SegmentStatus.CANCELLED;
        this.exitCode = exitCode;
        finishedAt = now;
    }

    /**
     * Reissue (US-07): the segment starts over on {@code to} as the next attempt, ASSIGNED; the times and
     * exit code of the attempt it leaves behind are cleared (the caller keeps them in {@link
     * SegmentAttempt}).
     */
    void reissue(Worker to, Instant now) {
        RunTransitions.check(status, SegmentStatus.ASSIGNED);
        worker = Objects.requireNonNull(to);
        attempt++;
        status = SegmentStatus.ASSIGNED;
        assignedAt = Objects.requireNonNull(now);
        startedAt = null;
        finishedAt = null;
        exitCode = null;
    }

    /** The worker was lost too close to the run's planned end to reissue the segment (US-07): → LOST. */
    void lose(Instant now) {
        RunTransitions.check(status, SegmentStatus.LOST);
        status = SegmentStatus.LOST;
        finishedAt = now;
    }

    /** The segment stops counting as running (worker lost, timeout, run failed): → FAILED. */
    void fail(Instant now) {
        RunTransitions.check(status, SegmentStatus.FAILED);
        status = SegmentStatus.FAILED;
        finishedAt = now;
    }

    public boolean hasStarted() {
        return startedAt != null;
    }

    public Long getId() {
        return id;
    }

    public Run getRun() {
        return run;
    }

    public int getIdx() {
        return idx;
    }

    public String getSegment() {
        return segment;
    }

    public String getSequence() {
        return sequence;
    }

    public Worker getWorker() {
        return worker;
    }

    public int getAttempt() {
        return attempt;
    }

    public SegmentStatus getStatus() {
        return status;
    }

    public Instant getAssignedAt() {
        return assignedAt;
    }

    public Instant getStartedAt() {
        return startedAt;
    }

    public Instant getFinishedAt() {
        return finishedAt;
    }

    public Integer getExitCode() {
        return exitCode;
    }
}
