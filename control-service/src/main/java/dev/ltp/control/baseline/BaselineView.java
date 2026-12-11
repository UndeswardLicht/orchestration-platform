package dev.ltp.control.baseline;

import dev.ltp.control.auth.LoginMasking;
import dev.ltp.control.auth.Role;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.media.Schema.RequiredMode;
import java.time.Instant;

/**
 * A baseline of a scenario (US-11) with the results of its run that later runs are compared with. The
 * percentiles are the run's stored summary, merged from every worker's t-digest, never averaged.
 */
@Schema(name = "Baseline", description = "A run marked as the known good result of its scenario")
public record BaselineView(
        @Schema(description = "Id of the baseline entry", example = "7", requiredMode = RequiredMode.REQUIRED) long id,
        @Schema(description = "Id of the scenario", example = "12", requiredMode = RequiredMode.REQUIRED) long scenarioId,
        @Schema(description = "Id of the run that is (or was) the baseline", example = "481", requiredMode = RequiredMode.REQUIRED)
                long runId,
        @Schema(
                        description = "Scenario version the run executed; a run of another version is still compared with "
                                + "the baseline, and the UI says that the versions differ",
                        example = "3",
                        requiredMode = RequiredMode.REQUIRED)
                int scenarioVersion,
        @Schema(description = "true: the scenario's current baseline; false: replaced by a later one", example = "true",
                        requiredMode = RequiredMode.REQUIRED)
                boolean active,
        @Schema(description = "Login of the user who set it (`d***` for a VIEWER)", example = "dana", requiredMode = RequiredMode.REQUIRED)
                String setBy,
        @Schema(description = "When it was set", example = "2026-12-11T09:30:00Z", requiredMode = RequiredMode.REQUIRED) Instant setAt,
        @Schema(description = "When a later baseline replaced it; null while it is active", nullable = true) Instant replacedAt,
        @Schema(description = "95th percentile of the run's response time, ms (null if it measured no request)", example = "77.4",
                        nullable = true)
                Double p95,
        @Schema(description = "99th percentile of the run's response time, ms", example = "301.9", nullable = true) Double p99,
        @Schema(description = "Requests per second of the run's steady window", example = "48.7", requiredMode = RequiredMode.REQUIRED)
                double rps,
        @Schema(description = "Share of failed requests, 0 to 1", example = "0.004", requiredMode = RequiredMode.REQUIRED)
                double errorRate) {

    /** As {@code role} may see it: a VIEWER gets the login masked (RT-2). */
    public BaselineView shownTo(Role role) {
        if (!LoginMasking.masks(role)) {
            return this;
        }
        return new BaselineView(id, scenarioId, runId, scenarioVersion, active, LoginMasking.mask(setBy), setAt, replacedAt, p95,
                p99, rps, errorRate);
    }
}
