package dev.ltp.control.run;

import dev.ltp.control.baseline.BaselineView;
import dev.ltp.control.metrics.MetricsService;
import dev.ltp.control.regression.VerdictView;
import io.swagger.v3.oas.annotations.media.Schema;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

/**
 * A run with every parameter and its segments (US-03, KPI-5: the run can be repeated exactly), and what it
 * measured (US-10).
 */
@Schema(description = "A run with its parameters, segments and summary")
public record RunDetails(
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED) RunSummary run,
        @Schema(description = "Execution segments, one per worker, in segment order", requiredMode = Schema.RequiredMode.REQUIRED) List<Segment> segments,
        @Schema(nullable = true, description = "Null until the first cluster second is written") RunResults.Summary summary,
        @Schema(
                        description = "The active baseline of the run's scenario (US-11), which this run is compared with; "
                                + "null if the scenario has none. It may be this run itself (`run.baseline`), or a run of "
                                + "another scenario version")
                BaselineView baseline,
        @Schema(
                        nullable = true,
                        description = "The run's verdict with one result per threshold rule (US-13); null while "
                                + "`run.verdict` is `PENDING`, and for runs that ended before automatic verdicts")
                VerdictView verdict,
        @Schema(
                        example = "ReferenceError: settings is not defined\n  at script.js:2:11(11)",
                        nullable = true,
                        description = "What k6 logged as errors, one below the other: the script line and the message (at "
                                + "most 10 different ones, 4000 characters). On a FAILED run it explains "
                                + "`run.failureReason`; a COMPLETED run has it if the script threw errors in its "
                                + "iterations, which does not end k6. Without the script's own console output. For a "
                                + "VIEWER every URL is cut to its host. Null if k6 logged no error")
                String k6Errors,
        @Schema(
                        example = "false",
                        description = "True if the run was cancelled because its target was deleted while it ran: the host "
                                + "may no longer be loaded. `run.cancelledBy` is then who deleted the target",
                        requiredMode = Schema.RequiredMode.REQUIRED)
                boolean cancelledWithTarget) {

    @Schema(name = "RunSegment", description = "One k6 execution segment of the run, the worker that runs it, its share of the load and what it reported")
    public record Segment(
            @Schema(example = "0", description = "0-based position", requiredMode = Schema.RequiredMode.REQUIRED) int index,
            @Schema(example = "0:1/4", description = "k6 --execution-segment", requiredMode = Schema.RequiredMode.REQUIRED)
                    String segment,
            @Schema(description = "Id of the worker that runs it (the latest attempt)", example = "3", requiredMode = Schema.RequiredMode.REQUIRED) long workerId,
            @Schema(description = "Name of that worker", example = "worker-1", requiredMode = Schema.RequiredMode.REQUIRED) String workerName,
            @Schema(example = "1", description = "Above 1 once the segment was reissued (US-07)", requiredMode = Schema.RequiredMode.REQUIRED)
                    int attempt,
            @Schema(description = "ASSIGNED, RUNNING; then FINISHED, FAILED, CANCELLED or LOST (its worker stopped answering)", example = "RUNNING", requiredMode = Schema.RequiredMode.REQUIRED) SegmentStatus status,
            @Schema(description = "When it was given to the worker", example = "2026-11-30T10:00:00Z", requiredMode = Schema.RequiredMode.REQUIRED) Instant assignedAt,
            @Schema(description = "When the worker confirmed that k6 started; null until then", example = "2026-11-30T10:00:02Z", nullable = true) Instant startedAt,
            @Schema(description = "When it ended; null while it goes", example = "2026-11-30T10:02:03Z", nullable = true) Instant finishedAt,
            @Schema(example = "0", nullable = true, description = "k6 exit code; -1 if k6 could not be started")
                    Integer exitCode,
            @Schema(description = "What this worker runs of the run's load profile (US-05)",
                            requiredMode = Schema.RequiredMode.REQUIRED)
                    SegmentLoad load,
            @Schema(example = "250", nullable = true,
                            description = "k6 --rps of this worker: its share of the run's request rate cap (US-22); "
                                    + "null for runs from before the cap")
                    Integer rpsLimit,
            @Schema(description = "What its workers reported so far, over all attempts (T-05)", requiredMode = Schema.RequiredMode.REQUIRED)
                    ReportedMetrics metrics,
            @Schema(description = "Earlier attempts on workers that were lost, oldest first; empty if never reissued (US-07)",
                            requiredMode = Schema.RequiredMode.REQUIRED)
                    List<Attempt> previousAttempts) {

        static Segment of(RunSegment segment, Run run, MetricsService.SegmentMetrics metrics, List<SegmentAttempt> earlier) {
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
                    segment.getExitCode(),
                    run.loadShare(segment.getIdx()),
                    run.rpsShare(segment.getIdx()).stream().boxed().findFirst().orElse(null),
                    ReportedMetrics.of(metrics),
                    earlier.stream().map(Attempt::of).toList());
        }
    }

    @Schema(name = "SegmentAttempt", description = "An earlier attempt of a segment, taken away from its worker (US-07)")
    public record Attempt(
            @Schema(description = "Attempt number", example = "1", requiredMode = Schema.RequiredMode.REQUIRED) int attempt,
            @Schema(description = "Id of the worker that had it", example = "2", requiredMode = Schema.RequiredMode.REQUIRED) long workerId,
            @Schema(description = "Name of that worker", example = "worker-2", requiredMode = Schema.RequiredMode.REQUIRED) String workerName,
            @Schema(description = "When it was given to that worker", example = "2026-11-30T10:00:00Z", requiredMode = Schema.RequiredMode.REQUIRED) Instant assignedAt,
            @Schema(description = "When k6 started on that worker; null if it never did", example = "2026-11-30T10:00:02Z", nullable = true) Instant startedAt,
            @Schema(example = "2026-11-30T10:00:48Z", description = "When it was reissued", requiredMode = Schema.RequiredMode.REQUIRED)
                    Instant endedAt,
            @Schema(
                            example = "LOST",
                            description = "LOST: no heartbeat for the timeout; OFFLINE: the worker shut down; RESTARTED: the "
                                    + "worker came back idle without reporting the end",
                            requiredMode = Schema.RequiredMode.REQUIRED)
                    SegmentAttempt.EndedBecause endedBecause) {

        static Attempt of(SegmentAttempt attempt) {
            return new Attempt(
                    attempt.getAttempt(),
                    attempt.getWorker().getId(),
                    attempt.getWorker().getName(),
                    attempt.getAssignedAt(),
                    attempt.getStartedAt(),
                    attempt.getEndedAt(),
                    attempt.getEndedBecause());
        }
    }

    @Schema(
            name = "ReportedMetrics",
            description = "Per-second metrics a worker reported for its segment, added up (T-05). Percentiles come "
                    + "with the cluster view (US-10).")
    public record ReportedMetrics(
            @Schema(example = "58", description = "Seconds received", requiredMode = Schema.RequiredMode.REQUIRED) int seconds,
            @Schema(example = "5812", description = "Requests that ended", requiredMode = Schema.RequiredMode.REQUIRED)
                    long requests,
            @Schema(example = "0", description = "Of those, the failed ones", requiredMode = Schema.RequiredMode.REQUIRED)
                    long failed,
            @Schema(example = "100", description = "Most VUs in any second (k6's vus metric)", requiredMode = Schema.RequiredMode.REQUIRED)
                    int peakVus,
            @Schema(example = "2026-11-30T10:00:59Z", nullable = true, description = "The latest second received")
                    Instant lastSecond) {

        static ReportedMetrics of(MetricsService.SegmentMetrics metrics) {
            return new ReportedMetrics(
                    metrics.seconds(), metrics.requests(), metrics.failed(), metrics.peakVus(), metrics.lastSecond());
        }
    }

    static RunDetails of(
            Run run,
            List<RunSegment> segments,
            List<SegmentAttempt> attempts,
            Map<Long, MetricsService.SegmentMetrics> metrics,
            RunResults.Summary summary,
            BaselineView baseline,
            VerdictView verdict,
            boolean cancelledWithTarget) {
        Map<Long, List<SegmentAttempt>> earlier =
                attempts.stream().collect(Collectors.groupingBy(SegmentAttempt::getRunSegmentId));
        return new RunDetails(
                RunSummary.of(run, baseline != null && baseline.runId() == run.getId()),
                segments.stream()
                        .map(segment -> Segment.of(
                                segment,
                                run,
                                metrics.getOrDefault(segment.getId(), MetricsService.SegmentMetrics.NONE),
                                earlier.getOrDefault(segment.getId(), List.of())))
                        .toList(),
                summary,
                baseline,
                verdict,
                run.getK6Errors(),
                cancelledWithTarget);
    }
}
