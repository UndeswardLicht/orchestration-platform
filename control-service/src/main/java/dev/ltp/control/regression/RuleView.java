package dev.ltp.control.regression;

import dev.ltp.control.auth.LoginMasking;
import dev.ltp.control.auth.Role;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.media.Schema.RequiredMode;
import java.time.Instant;

/**
 * A threshold rule of a scenario as the API shows it (US-12): what it checks, in fields and in words, and who
 * wrote and last changed it (logins masked for a VIEWER, RT-2).
 */
@Schema(name = "Rule", description = "A threshold rule of a scenario: how far a run may be from the scenario's baseline")
public record RuleView(
        @Schema(description = "Id of the rule", example = "31", requiredMode = RequiredMode.REQUIRED) long id,
        @Schema(description = "Id of the scenario the rule belongs to", example = "12", requiredMode = RequiredMode.REQUIRED)
                long scenarioId,
        @Schema(description = "Which number of the run's summary is checked: percentiles and the mean in ms, the error "
                        + "rate, or requests per second", example = "P95", requiredMode = RequiredMode.REQUIRED)
                RuleMetric metric,
        @Schema(description = "`LTE`: the run's value must be at most the limit (baseline + tolerance); `GTE`: at least "
                        + "the limit (baseline − tolerance)", example = "LTE", requiredMode = RequiredMode.REQUIRED)
                RuleOperator operator,
        @Schema(description = "`PERCENT`: the tolerance is a percentage of the baseline value; `ABSOLUTE`: in the "
                        + "metric's unit (ms, requests per second, or percentage points for the error rate)",
                        example = "PERCENT", requiredMode = RequiredMode.REQUIRED)
                ToleranceType toleranceType,
        @Schema(description = "How far from the baseline a run may be", example = "10", requiredMode = RequiredMode.REQUIRED)
                double tolerance,
        @Schema(description = "On how many runs in a row the rule must be broken before a run FAILs; before that it "
                        + "gives WARN (US-14). 1 = the first broken run fails", example = "1", minimum = "1", maximum = "5",
                        requiredMode = RequiredMode.REQUIRED)
                int confirmRuns,
        @Schema(description = "The rule in words", example = "p95 <= baseline + 10 %", requiredMode = RequiredMode.REQUIRED)
                String condition,
        @Schema(description = "Login of the user who added the rule (`d***` for a VIEWER); for the default rules, the user "
                        + "who set the scenario's first baseline", example = "dana", requiredMode = RequiredMode.REQUIRED)
                String createdBy,
        @Schema(description = "When it was added", example = "2026-12-11T09:30:00Z", requiredMode = RequiredMode.REQUIRED)
                Instant createdAt,
        @Schema(description = "Login of the user who changed it last; null if never changed", example = "omar", nullable = true)
                String updatedBy,
        @Schema(description = "When it was changed last; null if never changed", example = "2026-12-12T08:15:00Z", nullable = true)
                Instant updatedAt) {

    /** As {@code role} may see it: a VIEWER gets the logins masked (RT-2). */
    public RuleView shownTo(Role role) {
        if (!LoginMasking.masks(role)) {
            return this;
        }
        return new RuleView(id, scenarioId, metric, operator, toleranceType, tolerance, confirmRuns, condition, LoginMasking.mask(createdBy),
                createdAt, updatedBy == null ? null : LoginMasking.mask(updatedBy), updatedAt);
    }
}
