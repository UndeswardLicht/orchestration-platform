package dev.ltp.control.run;

import dev.ltp.control.worker.Worker;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.FetchType;
import jakarta.persistence.Id;
import jakarta.persistence.IdClass;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.Table;
import java.io.Serializable;
import java.time.Instant;
import java.util.Objects;

/**
 * An earlier attempt of a segment that was taken away from its worker and reissued (US-07). Written once,
 * when the segment moves on; the current attempt stays in {@link RunSegment}.
 */
@Entity
@Table(name = "run_segment_attempts")
@IdClass(SegmentAttempt.Key.class)
public class SegmentAttempt {

    /** Why the attempt ended. */
    public enum EndedBecause {
        /** The worker sent no heartbeat within the timeout. */
        LOST,
        /** The worker shut down cleanly. */
        OFFLINE,
        /** The worker came back idle: it was restarted and its k6 is gone. */
        RESTARTED
    }

    public record Key(Long runSegmentId, Integer attempt) implements Serializable {}

    @Id
    @Column(name = "run_segment_id")
    private Long runSegmentId;

    @Id
    private Integer attempt;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "worker_id", nullable = false)
    private Worker worker;

    @Column(name = "assigned_at", nullable = false)
    private Instant assignedAt;

    @Column(name = "started_at")
    private Instant startedAt;

    @Column(name = "ended_at", nullable = false)
    private Instant endedAt;

    @Enumerated(EnumType.STRING)
    @Column(name = "ended_because", nullable = false, length = 16)
    private EndedBecause endedBecause;

    protected SegmentAttempt() {}

    /** The current attempt of {@code segment}, as it ends now. */
    SegmentAttempt(RunSegment segment, EndedBecause why, Instant now) {
        this.runSegmentId = Objects.requireNonNull(segment.getId());
        this.attempt = segment.getAttempt();
        this.worker = segment.getWorker();
        this.assignedAt = segment.getAssignedAt();
        this.startedAt = segment.getStartedAt();
        this.endedAt = Objects.requireNonNull(now);
        this.endedBecause = Objects.requireNonNull(why);
    }

    public Long getRunSegmentId() {
        return runSegmentId;
    }

    public int getAttempt() {
        return attempt;
    }

    public Worker getWorker() {
        return worker;
    }

    public Instant getAssignedAt() {
        return assignedAt;
    }

    public Instant getStartedAt() {
        return startedAt;
    }

    public Instant getEndedAt() {
        return endedAt;
    }

    public EndedBecause getEndedBecause() {
        return endedBecause;
    }
}
