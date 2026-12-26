package dev.ltp.control.run;

import dev.ltp.common.protocol.WorkerProtocol;
import dev.ltp.common.segment.SegmentMath;
import dev.ltp.control.admin.RunLimits;
import dev.ltp.control.auth.User;
import dev.ltp.control.regression.Verdict;
import dev.ltp.control.scenario.ScenarioVersion;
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
import jakarta.persistence.Version;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.Objects;
import java.util.OptionalInt;

/**
 * One load test (US-03): a scenario version against a target with a load profile, split over {@code
 * workerCount} segments. Every parameter is stored, so the run can be repeated exactly (KPI-5). Status
 * changes follow {@link RunTransitions}.
 */
@Entity
@Table(name = "runs")
public class Run {

    /** Longest stored failure reason (column size). */
    static final int MAX_REASON = 1000;

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "scenario_version_id", nullable = false)
    private ScenarioVersion scenarioVersion;

    @Column(name = "target_url", nullable = false, length = 2048)
    private String targetUrl;

    @Column(name = "target_host", nullable = false, length = 253)
    private String targetHost;

    /** The verified target (US-21); null only for runs from before V11. */
    @Column(name = "target_id", updatable = false)
    private Long targetId;

    @Column(name = "profile_type", nullable = false, length = 32)
    private String profileType;

    private Integer vus;

    private Integer rate;

    @Column(name = "pre_allocated_vus")
    private Integer preAllocatedVus;

    @Column(name = "max_vus")
    private Integer maxVus;

    @Column(name = "duration_sec", nullable = false)
    private int durationSec;

    @Column(name = "worker_count", nullable = false)
    private int workerCount;

    /** {@code settings.max_rps} at the start (US-22); {@code null} only for runs from before the limits. */
    @Column(name = "rps_limit")
    private Integer rpsLimit;

    /** {@code settings.k6_cpu} at the start (US-08); {@code null} only for runs from before V4. */
    @Column(name = "k6_cpus", precision = 4, scale = 2)
    private BigDecimal k6Cpus;

    /** {@code settings.k6_mem_mb} at the start (US-08); {@code null} only for runs from before V4. */
    @Column(name = "k6_mem_mb")
    private Integer k6MemoryMb;

    /** {@code settings.warmup_sec} at the start (US-10); {@code null} only for runs from before V6. */
    @Column(name = "warmup_sec")
    private Integer warmupSec;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 16)
    private RunStatus status;

    @Column(name = "failure_reason", length = MAX_REASON)
    private String failureReason;

    /** What k6 logged as errors (T-15): why the script failed, or what went wrong although the run COMPLETED. */
    @Column(name = "k6_errors", length = WorkerProtocol.MAX_K6_ERRORS)
    private String k6Errors;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "started_by", nullable = false)
    private User startedBy;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 8)
    private RunSource source;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    @Column(name = "started_at")
    private Instant startedAt;

    @Column(name = "finished_at")
    private Instant finishedAt;

    /** Who pressed Cancel (US-04); set with {@link #cancelRequestedAt}. */
    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "cancelled_by")
    private User cancelledBy;

    @Column(name = "cancel_requested_at")
    private Instant cancelRequestedAt;

    /** A worker was lost during the run and a segment was reissued or ended LOST (US-07). */
    @Column(nullable = false)
    private boolean reassigned;

    /**
     * The verdict (US-13): PENDING from the start; {@code VerdictService} sets it once with plain SQL after the
     * run ended, so this mapping never writes it after the insert. {@code null} for runs that ended before V15.
     */
    @Enumerated(EnumType.STRING)
    @Column(length = 16, updatable = false)
    private Verdict verdict = Verdict.PENDING;

    @Version
    private long version;

    protected Run() {}

    public Run(
            ScenarioVersion scenarioVersion,
            TargetUrl target,
            long targetId,
            LoadProfile profile,
            int durationSec,
            int workerCount,
            RunLimits limits,
            User startedBy,
            RunSource source,
            Instant now) {
        this.scenarioVersion = Objects.requireNonNull(scenarioVersion);
        this.targetUrl = target.url();
        this.targetHost = target.host();
        this.targetId = targetId;
        setProfile(profile);
        this.durationSec = durationSec;
        this.workerCount = workerCount;
        if (limits.maxRps() < workerCount) {
            throw new IllegalArgumentException("rpsLimit " + limits.maxRps() + " is below 1 request/s per worker");
        }
        this.rpsLimit = limits.maxRps();
        this.k6Cpus = limits.k6Cpus();
        this.k6MemoryMb = limits.k6MemoryMb();
        this.warmupSec = limits.warmupSec();
        this.startedBy = Objects.requireNonNull(startedBy);
        this.source = Objects.requireNonNull(source);
        this.status = RunStatus.QUEUED;
        this.createdAt = Objects.requireNonNull(now);
    }

    /** Every segment has started: QUEUED → RUNNING. */
    void markRunning(Instant now) {
        RunTransitions.check(status, RunStatus.RUNNING);
        status = RunStatus.RUNNING;
        startedAt = now;
    }

    /** Every segment finished normally: RUNNING → COMPLETED. */
    void complete(Instant now) {
        RunTransitions.check(status, RunStatus.COMPLETED);
        status = RunStatus.COMPLETED;
        finishedAt = now;
    }

    /** QUEUED or RUNNING → FAILED with the reason shown to the user. */
    void fail(String reason, Instant now) {
        RunTransitions.check(status, RunStatus.FAILED);
        status = RunStatus.FAILED;
        failureReason = cut(reason);
        finishedAt = now;
    }

    /** A user pressed Cancel (US-04): QUEUED or RUNNING → CANCELLING. */
    void requestCancel(User by, Instant now) {
        RunTransitions.check(status, RunStatus.CANCELLING);
        status = RunStatus.CANCELLING;
        cancelledBy = Objects.requireNonNull(by);
        cancelRequestedAt = Objects.requireNonNull(now);
    }

    /**
     * Every worker stopped k6, or some did not confirm in time: CANCELLING → CANCELLED. {@code note} names
     * those that did not confirm, or is {@code null}.
     */
    void cancelled(String note, Instant now) {
        RunTransitions.check(status, RunStatus.CANCELLED);
        status = RunStatus.CANCELLED;
        failureReason = note == null ? null : cut(note);
        finishedAt = now;
    }

    /**
     * What k6 of an ended segment logged as errors. All segments run the same script, so one worker's errors are
     * kept: those of the segment that failed the run, else the first ones reported.
     */
    void k6Reported(String errors, boolean failedTheRun) {
        String text = errors == null ? "" : errors.replace("\0", "").strip();
        if (!text.isEmpty() && (failedTheRun || k6Errors == null)) {
            k6Errors = text;
        }
    }

    /** A segment of the run was reissued to another worker or ended LOST (US-07). */
    void markReassigned() {
        reassigned = true;
    }

    /** When the run is planned to end: its start plus its duration; null before it is RUNNING. */
    public Instant plannedEnd() {
        return startedAt == null ? null : startedAt.plusSeconds(durationSec);
    }

    private static String cut(String reason) {
        return reason.length() > MAX_REASON ? reason.substring(0, MAX_REASON - 1) + "…" : reason;
    }

    public LoadProfile getProfile() {
        return switch (profileType) {
            case LoadProfile.CONSTANT_VUS -> new LoadProfile.ConstantVus(vus);
            case LoadProfile.CONSTANT_ARRIVAL_RATE -> new LoadProfile.ConstantArrivalRate(rate, preAllocatedVus, maxVus);
            default -> throw new IllegalStateException("Unknown profile type " + profileType);
        };
    }

    private void setProfile(LoadProfile profile) {
        profileType = profile.typeName();
        switch (profile) {
            case LoadProfile.ConstantVus p -> vus = p.vus();
            case LoadProfile.ConstantArrivalRate p -> {
                rate = p.rate();
                preAllocatedVus = p.preAllocatedVus();
                maxVus = p.effectiveMaxVus();
            }
        }
    }

    public Long getId() {
        return id;
    }

    public ScenarioVersion getScenarioVersion() {
        return scenarioVersion;
    }

    public String getTargetUrl() {
        return targetUrl;
    }

    public String getTargetHost() {
        return targetHost;
    }

    public Long getTargetId() {
        return targetId;
    }

    public int getDurationSec() {
        return durationSec;
    }

    public int getWorkerCount() {
        return workerCount;
    }

    public Integer getRpsLimit() {
        return rpsLimit;
    }

    /**
     * Requests per second segment {@code idx} may send (k6 {@code --rps}, which applies to each k6 and is
     * not split by the execution segment, ADR-0007): an equal share of {@link #rpsLimit}, the remainder
     * going to the first segments like k6's own split of VUs (US-05), so the shares add up to exactly the
     * limit.
     */
    public BigDecimal getK6Cpus() {
        return k6Cpus;
    }

    public Integer getK6MemoryMb() {
        return k6MemoryMb;
    }

    public Integer getWarmupSec() {
        return warmupSec;
    }

    public OptionalInt rpsShare(int idx) {
        if (rpsLimit == null) {
            return OptionalInt.empty();
        }
        return OptionalInt.of(SegmentMath.share(rpsLimit, idx, workerCount));
    }

    /** What segment {@code idx} runs of the run's load profile (US-05). */
    public SegmentLoad loadShare(int idx) {
        return SegmentLoad.of(getProfile(), idx, workerCount);
    }

    public RunStatus getStatus() {
        return status;
    }

    public String getFailureReason() {
        return failureReason;
    }

    public String getK6Errors() {
        return k6Errors;
    }

    public User getStartedBy() {
        return startedBy;
    }

    public RunSource getSource() {
        return source;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }

    public Instant getStartedAt() {
        return startedAt;
    }

    public Instant getFinishedAt() {
        return finishedAt;
    }

    public User getCancelledBy() {
        return cancelledBy;
    }

    public Instant getCancelRequestedAt() {
        return cancelRequestedAt;
    }

    public boolean isReassigned() {
        return reassigned;
    }

    public Verdict getVerdict() {
        return verdict;
    }
}
