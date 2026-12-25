package dev.ltp.control.history;

import dev.ltp.control.regression.Verdict;
import dev.ltp.control.run.LoadProfile;
import dev.ltp.control.run.RunStatus;
import io.swagger.v3.oas.annotations.media.Schema;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * The p95 of a scenario's last runs, oldest first, with its baseline (US-20). {@link #of} is a pure function; each p95
 * is the run's own stored summary over merged t-digests, and nothing is averaged across runs (RT-3). It holds no logins
 * and no URLs, so every role gets the same answer (RT-2).
 */
@Schema(description = "The p95 of a scenario's last runs, with its baseline")
public record Trend(
        @Schema(description = "Id of the scenario", example = "12", requiredMode = Schema.RequiredMode.REQUIRED) long scenarioId,
        @Schema(
                        description = "One point per run, in the order the runs were requested (oldest first). Runs that have "
                                + "not ended or measured no response time are left out",
                        requiredMode = Schema.RequiredMode.REQUIRED)
                List<Point> points,
        @Schema(
                        nullable = true,
                        description = "The scenario's active baseline, also when its run is older than the points; null if it has none")
                Baseline baseline,
        @Schema(
                        example = "481",
                        nullable = true,
                        description = "The run that `differsIn` of every point refers to: the baseline's, or without a baseline "
                                + "the newest point's. Null when there is neither")
                Long referenceRunId) {

    @Schema(name = "TrendBaseline", nullable = true, description = "The run the scenario's later runs are compared with")
    public record Baseline(
            @Schema(description = "Id of the baseline run", example = "481", requiredMode = Schema.RequiredMode.REQUIRED) long runId,
            @Schema(example = "77.4", nullable = true, description = "Its p95, ms; null if it measured no response time") Double p95) {}

    @Schema(name = "TrendPoint", description = "One run of the scenario")
    public record Point(
            @Schema(description = "Id of the run", example = "482", requiredMode = Schema.RequiredMode.REQUIRED) long runId,
            @Schema(description = "When the run was requested", example = "2026-12-02T10:00:00Z", requiredMode = Schema.RequiredMode.REQUIRED)
                    Instant createdAt,
            @Schema(description = "Version of the script it ran", example = "3", requiredMode = Schema.RequiredMode.REQUIRED)
                    int scenarioVersion,
            @Schema(
                            description = "How the run ended: COMPLETED, FAILED or CANCELLED",
                            example = "COMPLETED",
                            requiredMode = Schema.RequiredMode.REQUIRED)
                    RunStatus status,
            @Schema(
                            example = "PASS",
                            nullable = true,
                            description = "The run's stored verdict (US-13); null for runs that ended before automatic verdicts")
                    Verdict verdict,
            @Schema(
                            description = "95th percentile of the run's response time, ms, from the merged t-digests of its workers",
                            example = "88.9",
                            requiredMode = Schema.RequiredMode.REQUIRED)
                    double p95,
            @Schema(
                            description = "The run did not COMPLETE: its p95 covers only a part of the planned time",
                            example = "false",
                            requiredMode = Schema.RequiredMode.REQUIRED)
                    boolean partial,
            @Schema(
                            description = "What was set up differently from the run `referenceRunId`, so that a jump may come from "
                                    + "it and not from the system under test; empty when nothing was",
                            requiredMode = Schema.RequiredMode.REQUIRED)
                    List<Setup> differsIn) {}

    /** The parts of a run's configuration that move its p95 by themselves (author decision of 25 Dec 2026). */
    @Schema(name = "TrendSetup")
    public enum Setup {
        LOAD,
        DURATION,
        WORKERS,
        TARGET
    }

    /** A run as it was configured and what it measured; {@code p95} is null if it measured no response time. */
    record Measured(
            long runId, Instant createdAt, int scenarioVersion, RunStatus status, Verdict verdict, Double p95, boolean partial,
            LoadProfile profile, int durationSec, int workers, String targetUrl) {}

    /**
     * @param runs the scenario's last runs with a p95, oldest first
     * @param baseline the run of the active baseline, or null
     */
    static Trend of(long scenarioId, List<Measured> runs, Measured baseline) {
        Measured reference = baseline != null ? baseline : runs.isEmpty() ? null : runs.getLast();
        return new Trend(
                scenarioId,
                runs.stream()
                        .map(run -> new Point(run.runId(), run.createdAt(), run.scenarioVersion(), run.status(), run.verdict(), run.p95(),
                                run.partial(), differsIn(run, reference)))
                        .toList(),
                baseline == null ? null : new Baseline(baseline.runId(), baseline.p95()),
                reference == null ? null : reference.runId());
    }

    private static List<Setup> differsIn(Measured run, Measured reference) {
        List<Setup> found = new ArrayList<>();
        // The same words, so the same meaning, as the warnings of the comparison (US-19)
        if (!RunComparison.load(run.profile()).equals(RunComparison.load(reference.profile()))) {
            found.add(Setup.LOAD);
        }
        if (run.durationSec() != reference.durationSec()) {
            found.add(Setup.DURATION);
        }
        if (run.workers() != reference.workers()) {
            found.add(Setup.WORKERS);
        }
        if (!Objects.equals(run.targetUrl(), reference.targetUrl())) {
            found.add(Setup.TARGET);
        }
        return List.copyOf(found);
    }
}
