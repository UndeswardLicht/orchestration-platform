package dev.ltp.control.run;

import io.swagger.v3.oas.annotations.media.Schema;
import java.time.Instant;
import java.util.List;

/** A run with every parameter and its segments (US-03, KPI-5: the run can be repeated exactly). */
@Schema(description = "A run with its parameters and segments")
public record RunDetails(
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED) RunSummary run,
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED) List<Segment> segments) {

    @Schema(name = "RunSegment", description = "One k6 execution segment of the run and the worker that runs it")
    public record Segment(
            @Schema(example = "0", description = "0-based position", requiredMode = Schema.RequiredMode.REQUIRED) int index,
            @Schema(example = "0:1/4", description = "k6 --execution-segment", requiredMode = Schema.RequiredMode.REQUIRED)
                    String segment,
            @Schema(example = "3", requiredMode = Schema.RequiredMode.REQUIRED) long workerId,
            @Schema(example = "worker-1", requiredMode = Schema.RequiredMode.REQUIRED) String workerName,
            @Schema(example = "1", requiredMode = Schema.RequiredMode.REQUIRED) int attempt,
            @Schema(example = "RUNNING", requiredMode = Schema.RequiredMode.REQUIRED) SegmentStatus status,
            @Schema(example = "2026-11-30T10:00:00Z", requiredMode = Schema.RequiredMode.REQUIRED) Instant assignedAt,
            @Schema(example = "2026-11-30T10:00:02Z", nullable = true) Instant startedAt,
            @Schema(example = "2026-11-30T10:02:03Z", nullable = true) Instant finishedAt,
            @Schema(example = "0", nullable = true, description = "k6 exit code; -1 if k6 could not be started")
                    Integer exitCode) {

        static Segment of(RunSegment segment) {
            return new Segment(
                    segment.getIdx(),
                    segment.getSegment(),
                    segment.getWorker().getId(),
                    segment.getWorker().getName(),
                    segment.getAttempt(),
                    segment.getStatus(),
                    segment.getAssignedAt(),
                    segment.getStartedAt(),
                    segment.getFinishedAt(),
                    segment.getExitCode());
        }
    }

    static RunDetails of(Run run, List<RunSegment> segments) {
        return new RunDetails(RunSummary.of(run), segments.stream().map(Segment::of).toList());
    }
}
