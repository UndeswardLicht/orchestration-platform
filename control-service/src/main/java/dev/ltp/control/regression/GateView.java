package dev.ltp.control.regression;

import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.media.Schema.RequiredMode;
import java.time.Instant;
import java.util.List;

/**
 * The quality-gate answer for a pipeline (US-16): the run's verdict in one word, why, and only the rules the
 * run broke. It is a view of the stored verdict (US-13), so it never changes once it left {@code PENDING}
 * (decision D-2). Holds no logins and no target URL, so every role gets the same answer (RT-2).
 */
@Schema(
        name = "RunGate",
        description = "The quality gate of a run for a CI pipeline: `PENDING` while the run goes and for about a second "
                + "after its end, then the run's verdict, which never changes")
public record GateView(
        @Schema(description = "Id of the run", example = "481", requiredMode = RequiredMode.REQUIRED) long runId,
        @Schema(description = "`PENDING`: wait and ask again · `PASS`: every rule kept · `WARN`: a rule broken, not "
                        + "yet on as many runs in a row as it asks (US-14) · `FAIL`: a rule broken on enough runs in a row "
                        + "· `NO_BASELINE`: the scenario "
                        + "has no baseline · `ERROR`: the run did not COMPLETE or could not be compared. A pipeline "
                        + "fails on `FAIL` and `ERROR`; `NO_BASELINE` is its own policy",
                        example = "FAIL", requiredMode = RequiredMode.REQUIRED)
                Verdict gate,
        @Schema(description = "The run's status: QUEUED, RUNNING, CANCELLING, COMPLETED, FAILED or CANCELLED",
                        example = "COMPLETED", requiredMode = RequiredMode.REQUIRED)
                String runStatus,
        @Schema(description = "The gate in plain words, for the pipeline's log", requiredMode = RequiredMode.REQUIRED,
                        example = "1 of 2 rules broken: p95 <= baseline + 10 %")
                String reason,
        @Schema(description = "Id of the baseline run the run was compared with; null unless the gate is `PASS`, "
                        + "`WARN` or `FAIL`", example = "455", nullable = true)
                Long baselineRunId,
        @Schema(description = "How many threshold rules were checked; 0 unless the gate is `PASS`, `WARN` or `FAIL`",
                        example = "2", requiredMode = RequiredMode.REQUIRED)
                int rulesChecked,
        @Schema(description = "The rules the run broke (status `FAIL` or `WARN`), in the rules' order; empty for "
                        + "every other gate", requiredMode = RequiredMode.REQUIRED)
                List<ViolatedRule> violatedRules,
        @Schema(description = "The run's page in the web app, built from the address the call was made to",
                        example = "https://ltp.example.com/runs/481", requiredMode = RequiredMode.REQUIRED)
                String runUrl,
        @Schema(description = "When the verdict was computed; null while `PENDING`, and for runs that ended before "
                        + "automatic verdicts", example = "2026-12-11T10:02:05Z", nullable = true)
                Instant decidedAt) {

    @Schema(name = "GateViolatedRule", description = "A threshold rule the run broke, as the rule was when it was checked")
    public record ViolatedRule(
            @Schema(description = "Id of the rule; it may have been changed or deleted since", example = "31",
                            requiredMode = RequiredMode.REQUIRED)
                    long ruleId,
            @Schema(description = "The metric checked", example = "P95", requiredMode = RequiredMode.REQUIRED)
                    RuleMetric metric,
            @Schema(description = "The rule in words", example = "p95 <= baseline + 10 %",
                            requiredMode = RequiredMode.REQUIRED)
                    String condition,
            @Schema(description = "The baseline run's value: ms, requests per second, or the error rate as a share "
                            + "from 0 to 1", example = "77.4", requiredMode = RequiredMode.REQUIRED)
                    double baseline,
            @Schema(description = "This run's value, in the same unit", example = "101.2",
                            requiredMode = RequiredMode.REQUIRED)
                    double actual,
            @Schema(description = "The value the run had to stay at or below (`LTE`) or at or above (`GTE`)",
                            example = "85.14", requiredMode = RequiredMode.REQUIRED)
                    double limit,
            @Schema(description = "`(actual − baseline) / baseline × 100`; null when the baseline value is 0",
                            example = "30.75", nullable = true)
                    Double diffPct,
            @Schema(description = "`FAIL`: broken on `confirmRuns` runs in a row; `WARN`: not yet (US-14)", example = "FAIL",
                            requiredMode = RequiredMode.REQUIRED)
                    RuleStatus status,
            @Schema(description = "On how many runs in a row the rule had to be broken to fail; 1 = at once", example = "1",
                            minimum = "1", maximum = "5", requiredMode = RequiredMode.REQUIRED)
                    int confirmRuns,
            @Schema(description = "On how many runs in a row it was broken, this run included (at most `confirmRuns`)",
                            example = "1", minimum = "1", maximum = "5", requiredMode = RequiredMode.REQUIRED)
                    int inARow) {

        static ViolatedRule of(VerdictView.RuleResult result) {
            return new ViolatedRule(result.ruleId(), result.metric(), result.condition(), result.baseline(),
                    result.actual(), result.limit(), result.diffPct(), result.status(), result.confirmRuns(),
                    result.inARow());
        }

        /** The condition, with the count when the rule needs more than one run, e.g. "… (1 of 2 runs)". */
        String described() {
            return confirmRuns == 1 ? condition : condition + " (" + inARow + " of " + confirmRuns + " runs in a row)";
        }
    }
}
