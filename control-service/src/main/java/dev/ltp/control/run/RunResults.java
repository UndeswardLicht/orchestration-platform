package dev.ltp.control.run;

import dev.ltp.control.metrics.ClusterService;
import io.swagger.v3.oas.annotations.media.Schema;
import java.time.Instant;

/** What a run measured (US-10): its summary and its cluster seconds, from merged t-digests. */
public final class RunResults {

    private RunResults() {}

    @Schema(nullable = true,
            name = "MetricsSummary",
            description = "The run's numbers over its steady seconds: from every worker started + warm-up to every worker "
                    + "started + duration. Percentiles come from the merged t-digests of all workers, never from averaging.")
    public record Summary(
            @Schema(example = "38.2", nullable = true, description = "Median response time, ms") Double p50,
            @Schema(example = "77.4", nullable = true, description = "95th percentile of the response time, ms") Double p95,
            @Schema(example = "301.9", nullable = true, description = "99th percentile of the response time, ms") Double p99,
            @Schema(example = "47.1", nullable = true, description = "Mean response time, ms") Double mean,
            @Schema(example = "1210.5", nullable = true, description = "Slowest response, ms") Double max,
            @Schema(example = "398.6", description = "Requests per second over the window", requiredMode = Schema.RequiredMode.REQUIRED)
                    double rps,
            @Schema(example = "0.002", description = "Failed requests / requests, 0 to 1", requiredMode = Schema.RequiredMode.REQUIRED)
                    double errorRate,
            @Schema(description = "Requests that ended in the window", example = "19930", requiredMode = Schema.RequiredMode.REQUIRED) long requests,
            @Schema(description = "Of those, the failed ones", example = "40", requiredMode = Schema.RequiredMode.REQUIRED) long failed,
            @Schema(example = "50", description = "Cluster seconds summed up", requiredMode = Schema.RequiredMode.REQUIRED) int seconds,
            @Schema(example = "2026-11-30T10:00:13Z", description = "First second of the window", requiredMode = Schema.RequiredMode.REQUIRED)
                    Instant from,
            @Schema(example = "2026-11-30T10:01:02Z", description = "Last second of the window", requiredMode = Schema.RequiredMode.REQUIRED)
                    Instant to,
            @Schema(example = "10", nullable = true, description = "Warm-up of the run in seconds") Integer warmupSec,
            @Schema(
                            example = "true",
                            description = "False when there were no steady seconds (the run ended during its warm-up, or "
                                    + "never had every worker started): then all its seconds are summed up",
                            requiredMode = Schema.RequiredMode.REQUIRED)
                    boolean warmupLeftOut,
            @Schema(
                            example = "0",
                            description = "Seconds of the window left out because a worker was missing in them: the gap between "
                                    + "a lost worker and its replacement (US-07)",
                            requiredMode = Schema.RequiredMode.REQUIRED)
                    int gapSeconds,
            @Schema(example = "false", description = "The run did not COMPLETE", requiredMode = Schema.RequiredMode.REQUIRED)
                    boolean partial,
            @Schema(
                            example = "true",
                            description = "Computed after the run ended and kept; false while the run is going",
                            requiredMode = Schema.RequiredMode.REQUIRED)
                    boolean done) {

        static Summary of(ClusterService.SummaryView view) {
            var s = view.summary();
            return new Summary(
                    s.p50(), s.p95(), s.p99(), s.mean(), s.max(), s.rps(), s.errorRate(), s.reqs(), s.failed(), s.seconds(),
                    Instant.ofEpochSecond(s.window().from()), Instant.ofEpochSecond(s.window().to()), view.warmupSec(),
                    s.warmupLeftOut(), s.gapSeconds(), view.partial(), view.stored());
        }
    }

    @Schema(name = "ClusterSecond", description = "One UTC second of the whole cluster: the workers' digests merged")
    public record Second(
            @Schema(description = "The UTC second", example = "2026-11-30T10:00:15Z", requiredMode = Schema.RequiredMode.REQUIRED) Instant second,
            @Schema(example = "4", description = "Workers whose values it holds", requiredMode = Schema.RequiredMode.REQUIRED)
                    int workers,
            @Schema(example = "401", description = "Requests that ended in this second", requiredMode = Schema.RequiredMode.REQUIRED)
                    long requests,
            @Schema(description = "Of those, the failed ones", example = "1", requiredMode = Schema.RequiredMode.REQUIRED) long failed,
            @Schema(example = "400", description = "Active VUs of all workers", requiredMode = Schema.RequiredMode.REQUIRED) int vus,
            @Schema(example = "38.0", nullable = true, description = "ms; null when no request ended") Double p50,
            @Schema(example = "76.9", nullable = true, description = "ms") Double p95,
            @Schema(example = "290.4", nullable = true, description = "ms; a single second's p99 rests on few samples") Double p99,
            @Schema(example = "46.8", nullable = true, description = "ms") Double mean) {

        static Second of(ClusterService.SecondView view) {
            return new Second(
                    view.second(), view.workers(), view.reqs(), view.failed(), view.vus(), view.p50(), view.p95(), view.p99(),
                    view.mean());
        }
    }
}
