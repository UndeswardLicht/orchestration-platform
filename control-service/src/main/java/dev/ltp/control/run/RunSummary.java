package dev.ltp.control.run;

import dev.ltp.control.regression.Verdict;
import io.swagger.v3.oas.annotations.media.Schema;
import java.math.BigDecimal;
import java.time.Instant;

/** One row of the run list (US-03): every parameter of the run, without its segments. */
@Schema(description = "A run with all its parameters")
public record RunSummary(
        @Schema(description = "Id of the run", example = "481", requiredMode = Schema.RequiredMode.REQUIRED) long id,
        @Schema(description = "Id of the scenario", example = "12", requiredMode = Schema.RequiredMode.REQUIRED) long scenarioId,
        @Schema(description = "Name of the scenario", example = "Checkout API", requiredMode = Schema.RequiredMode.REQUIRED) String scenarioName,
        @Schema(example = "3", description = "Version number within the scenario", requiredMode = Schema.RequiredMode.REQUIRED)
                int scenarioVersion,
        @Schema(example = "31", description = "Id of the exact scenario version", requiredMode = Schema.RequiredMode.REQUIRED)
                long scenarioVersionId,
        @Schema(description = "Base URL of the system under test", example = "http://demo-target:8090", requiredMode = Schema.RequiredMode.REQUIRED) String targetUrl,
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED) LoadProfile profile,
        @Schema(description = "Seconds of load", example = "120", requiredMode = Schema.RequiredMode.REQUIRED) int durationSec,
        @Schema(example = "4", description = "Number of workers (segments)", requiredMode = Schema.RequiredMode.REQUIRED)
                int workers,
        @Schema(
                        example = "1000",
                        nullable = true,
                        description = "Most requests per second of the whole run, the administrator's limit when it "
                                + "started (US-22); each worker gets an equal share. Null for runs from before the limits.")
                Integer rpsLimit,
        @Schema(
                        example = "1.0",
                        nullable = true,
                        description = "CPUs each k6 container of the run got, the administrator's setting when it started "
                                + "(US-08). Null for runs from before this setting.")
                BigDecimal k6Cpus,
        @Schema(
                        example = "512",
                        nullable = true,
                        description = "Memory in MB each k6 container of the run got, swap included (US-08). Null for "
                                + "runs from before this setting.")
                Integer k6MemoryMb,
        @Schema(
                        example = "10",
                        nullable = true,
                        description = "Seconds after every worker started that the summary leaves out, the administrator's "
                                + "setting when the run started (US-10). Null for runs from before this setting.")
                Integer warmupSec,
        @Schema(description = "QUEUED (waiting for workers), RUNNING, CANCELLING (stop requested); then COMPLETED, FAILED or CANCELLED", example = "RUNNING", requiredMode = Schema.RequiredMode.REQUIRED) RunStatus status,
        @Schema(
                        example = "k6 on worker 'worker-2' (segment 2 of 4) ended with exit code 107: the script threw an error",
                        nullable = true,
                        description = "Why the run FAILED; for a CANCELLED run, which workers did not confirm in time "
                                + "that k6 stopped (null if all did)")
                String failureReason,
        @Schema(example = "dana", description = "Login of the user who started the run", requiredMode = Schema.RequiredMode.REQUIRED)
                String startedBy,
        @Schema(description = "Where the run was started: UI (in the web app, signed in with a password) or API (with an API token, e.g. by a CI pipeline, US-15)", example = "UI", requiredMode = Schema.RequiredMode.REQUIRED) RunSource source,
        @Schema(description = "When the run was requested", example = "2026-11-30T10:00:00Z", requiredMode = Schema.RequiredMode.REQUIRED) Instant createdAt,
        @Schema(example = "2026-11-30T10:00:03Z", nullable = true, description = "When every worker had started k6")
                Instant startedAt,
        @Schema(description = "When the run ended; null while it goes", example = "2026-11-30T10:02:04Z", nullable = true) Instant finishedAt,
        @Schema(example = "dana", nullable = true, description = "Login of the user who cancelled the run (US-04)")
                String cancelledBy,
        @Schema(example = "2026-11-30T10:01:10Z", nullable = true, description = "When Cancel was pressed (US-04)")
                Instant cancelRequestedAt,
        @Schema(
                        example = "false",
                        description = "A worker was lost during the run: a segment was reissued to another worker, or ended "
                                + "LOST shortly before the planned end (US-07)",
                        requiredMode = Schema.RequiredMode.REQUIRED)
                boolean reassigned,
        @Schema(
                        example = "false",
                        description = "This run is the active baseline of its scenario: later runs are compared with it (US-11)",
                        requiredMode = Schema.RequiredMode.REQUIRED)
                boolean baseline,
        @Schema(
                        example = "PASS",
                        nullable = true,
                        description = "The run compared with its scenario's baseline (US-13): `PENDING` while it goes and "
                                + "for about a second after its end · `PASS` every threshold rule kept · `FAIL` a rule "
                                + "broken on enough runs in a row · `WARN` broken, not yet on as many runs in a row as "
                                + "the rule asks (US-14) · `NO_BASELINE` the scenario has no baseline · `ERROR` the run did not COMPLETE, or could not be "
                                + "compared. Null for runs that ended before automatic verdicts. Set once, never changed")
                Verdict verdict) {

    static RunSummary of(Run run, boolean baseline) {
        var version = run.getScenarioVersion();
        return new RunSummary(
                run.getId(),
                version.getScenario().getId(),
                version.getScenario().getName(),
                version.getVersion(),
                version.getId(),
                run.getTargetUrl(),
                run.getProfile(),
                run.getDurationSec(),
                run.getWorkerCount(),
                run.getRpsLimit(),
                run.getK6Cpus(),
                run.getK6MemoryMb(),
                run.getWarmupSec(),
                run.getStatus(),
                run.getFailureReason(),
                run.getStartedBy().getLogin(),
                run.getSource(),
                run.getCreatedAt(),
                run.getStartedAt(),
                run.getFinishedAt(),
                run.getCancelledBy() == null ? null : run.getCancelledBy().getLogin(),
                run.getCancelRequestedAt(),
                run.isReassigned(),
                baseline,
                run.getVerdict());
    }
}
