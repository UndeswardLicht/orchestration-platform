package dev.ltp.control.live;

import dev.ltp.control.auth.Role;
import dev.ltp.control.run.RunMasking;
import dev.ltp.control.run.RunStatus;
import io.swagger.v3.oas.annotations.media.Schema;
import java.time.Instant;
import java.util.List;

/**
 * The whole platform right now (US-09, live overview): workers, active runs, and rolling windows over the
 * cluster seconds of all runs. Rates and error rates are sums over the window; p95 comes from the merged
 * t-digests of the window's seconds, never from averaged percentiles.
 */
@Schema(name = "LiveOverview", description = "Workers, active runs and rolling windows over all runs")
public record OverviewSnapshot(
        @Schema(example = "2026-11-30T10:00:20.104Z", requiredMode = Schema.RequiredMode.REQUIRED, description = "When it was computed")
                Instant at,
        @Schema(
                        example = "2026-11-30T10:00:17Z",
                        requiredMode = Schema.RequiredMode.REQUIRED,
                        description = "The newest second the windows include (the newest closed second, or 3 s ago)")
                Instant upTo,
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED) LiveOverview.WorkerCounts workers,
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED, description = "QUEUED, RUNNING and CANCELLING runs, oldest first")
                List<ActiveRun> runs,
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED, description = "The last 10 seconds") Window last10s,
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED, description = "The last 60 seconds") Window last60s,
        @Schema(example = "6.4", requiredMode = Schema.RequiredMode.REQUIRED,
                        description = "Live signals this instance processed per second, over the last 10 s")
                double eventsPerSecond,
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED, description = "The 60 seconds up to `upTo`, oldest first")
                List<Point> history) {

    @Schema(name = "LiveActiveRun", description = "A run that is going, with its newest cluster second")
    public record ActiveRun(
            @Schema(example = "481", requiredMode = Schema.RequiredMode.REQUIRED) long id,
            @Schema(example = "Checkout API", requiredMode = Schema.RequiredMode.REQUIRED) String scenarioName,
            @Schema(example = "RUNNING", requiredMode = Schema.RequiredMode.REQUIRED) RunStatus status,
            @Schema(example = "4", requiredMode = Schema.RequiredMode.REQUIRED) int workers,
            @Schema(example = "dana", requiredMode = Schema.RequiredMode.REQUIRED, description = "Masked for a VIEWER: d***")
                    String startedBy,
            @Schema(example = "http://demo-target:8090", requiredMode = Schema.RequiredMode.REQUIRED,
                            description = "Scheme, host and port only")
                    String target,
            @Schema(example = "2026-11-30T10:00:03Z", nullable = true) Instant startedAt,
            @Schema(example = "120", requiredMode = Schema.RequiredMode.REQUIRED) int durationSec,
            @Schema(example = "2026-11-30T10:00:17Z", nullable = true, description = "Its newest cluster second") Instant lastSecond,
            @Schema(example = "398", nullable = true, description = "Requests in its newest second") Long requests,
            @Schema(example = "0.0025", nullable = true, description = "Failed share in its newest second") Double errorRate,
            @Schema(example = "77.4", nullable = true, description = "p95 in ms of its newest second") Double p95) {}

    @Schema(name = "LiveWindow", description = "All runs together over a rolling window")
    public record Window(
            @Schema(example = "10", requiredMode = Schema.RequiredMode.REQUIRED) int seconds,
            @Schema(example = "3981", requiredMode = Schema.RequiredMode.REQUIRED) long requests,
            @Schema(example = "8", requiredMode = Schema.RequiredMode.REQUIRED) long failed,
            @Schema(example = "398.1", requiredMode = Schema.RequiredMode.REQUIRED, description = "requests / seconds") double rps,
            @Schema(example = "0.002", nullable = true, description = "failed / requests; null without requests") Double errorRate,
            @Schema(example = "77.9", nullable = true, description = "ms, from the merged digests; null without requests") Double p95) {}

    @Schema(name = "LivePoint", description = "One second of all runs together")
    public record Point(
            @Schema(example = "2026-11-30T10:00:17Z", requiredMode = Schema.RequiredMode.REQUIRED) Instant second,
            @Schema(example = "398", requiredMode = Schema.RequiredMode.REQUIRED) long requests,
            @Schema(example = "1", requiredMode = Schema.RequiredMode.REQUIRED) long failed,
            @Schema(example = "77.4", nullable = true, description = "ms; null without requests") Double p95) {}

    /** The snapshot as this role may see it: a VIEWER gets masked logins. */
    public OverviewSnapshot forRole(Role role) {
        if (!RunMasking.masks(role)) {
            return this;
        }
        List<ActiveRun> masked = runs.stream()
                .map(run -> new ActiveRun(run.id(), run.scenarioName(), run.status(), run.workers(), RunMasking.login(run.startedBy()),
                        run.target(), run.startedAt(), run.durationSec(), run.lastSecond(), run.requests(), run.errorRate(), run.p95()))
                .toList();
        return new OverviewSnapshot(at, upTo, workers, masked, last10s, last60s, eventsPerSecond, history);
    }
}
