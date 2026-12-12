package dev.ltp.control.regression;

import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.media.Schema.RequiredMode;
import java.time.Instant;
import java.util.List;

/**
 * A run's stored verdict as the API shows it (US-13): the result, why the run was not compared if it was not,
 * the baseline it was compared with, and one result per threshold rule with baseline value, actual value,
 * limit and status. The rules are as they were when the verdict was computed, so changing a rule later does
 * not change it. Holds no logins, so every role sees the same (RT-2).
 */
@Schema(
        name = "RunVerdict",
        description = "The run compared with its scenario's baseline by the scenario's threshold rules. Computed once, "
                + "less than a second after the run's summary is stored, and never changed")
public record VerdictView(
        @Schema(description = "`PASS`: every rule kept · `FAIL`: a rule broken · `WARN`: broken, not confirmed yet "
                        + "(from US-14, not produced yet) · `NO_BASELINE`: the scenario has no baseline · `ERROR`: the "
                        + "run did not COMPLETE, or could not be compared (no requests measured, a value missing)",
                        example = "FAIL", requiredMode = RequiredMode.REQUIRED)
                Verdict verdict,
        @Schema(description = "Why the run was not compared (`NO_BASELINE`, `ERROR`), in plain words; null for `PASS`, "
                        + "`WARN` and `FAIL`",
                        example = "The scenario has no baseline yet, so there is nothing to compare with. Set a COMPLETED "
                                + "run as its baseline; the runs after it are compared with it.",
                        nullable = true)
                String reason,
        @Schema(description = "Id of the baseline entry the run was compared with; null for `NO_BASELINE` and for a "
                        + "run that did not COMPLETE", example = "7", nullable = true)
                Long baselineId,
        @Schema(description = "Id of that baseline's run", example = "481", nullable = true) Long baselineRunId,
        @Schema(description = "The latest report of the run's workers (a second or the end of k6); null if none "
                        + "reported. KPI-4: the verdict is computed within 5 s of it",
                        example = "2026-12-11T10:02:04Z", nullable = true)
                Instant lastReportAt,
        @Schema(description = "When the verdict was computed", example = "2026-12-11T10:02:05Z",
                        requiredMode = RequiredMode.REQUIRED)
                Instant computedAt,
        @Schema(description = "One result per threshold rule of the scenario, in the rules' order; empty when the run "
                        + "was not compared", requiredMode = RequiredMode.REQUIRED)
                List<RuleResult> rules) {

    @Schema(name = "RuleResult", description = "How the run did against one threshold rule, as the rule was then")
    public record RuleResult(
            @Schema(description = "Id of the rule; it may have been changed or deleted since", example = "31",
                            requiredMode = RequiredMode.REQUIRED)
                    long ruleId,
            @Schema(description = "The metric checked", example = "P95", requiredMode = RequiredMode.REQUIRED)
                    RuleMetric metric,
            @Schema(description = "`LTE`: at most the limit; `GTE`: at least the limit", example = "LTE",
                            requiredMode = RequiredMode.REQUIRED)
                    RuleOperator operator,
            @Schema(description = "`PERCENT` of the baseline, or `ABSOLUTE` in the metric's unit", example = "PERCENT",
                            requiredMode = RequiredMode.REQUIRED)
                    ToleranceType toleranceType,
            @Schema(description = "The rule's tolerance", example = "10", requiredMode = RequiredMode.REQUIRED)
                    double tolerance,
            @Schema(description = "The rule in words", example = "p95 <= baseline + 10 %",
                            requiredMode = RequiredMode.REQUIRED)
                    String condition,
            @Schema(description = "The baseline run's value: ms, requests per second, or the error rate as a share from "
                            + "0 to 1", example = "77.4", requiredMode = RequiredMode.REQUIRED)
                    double baseline,
            @Schema(description = "This run's value, in the same unit", example = "101.2",
                            requiredMode = RequiredMode.REQUIRED)
                    double actual,
            @Schema(description = "The value the run had to stay at or below (`LTE`) or at or above (`GTE`)",
                            example = "85.14", requiredMode = RequiredMode.REQUIRED)
                    double limit,
            @Schema(description = "`actual − baseline`, in the same unit", example = "23.8",
                            requiredMode = RequiredMode.REQUIRED)
                    double diff,
            @Schema(description = "`(actual − baseline) / baseline × 100`; null when the baseline value is 0",
                            example = "30.75", nullable = true)
                    Double diffPct,
            @Schema(description = "`PASS`: within the limit · `FAIL`: outside it · `WARN`: outside, not confirmed yet "
                            + "(US-14)", example = "FAIL", requiredMode = RequiredMode.REQUIRED)
                    RuleStatus status) {}
}
