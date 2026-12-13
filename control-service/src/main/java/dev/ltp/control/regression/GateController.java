package dev.ltp.control.regression;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.ExampleObject;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.http.ProblemDetail;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.support.ServletUriComponentsBuilder;

/**
 * The quality gate for CI pipelines (US-16): one call a pipeline repeats until the gate is no longer
 * {@code PENDING}, then maps the gate to its exit code ({@code scripts/ltp-gate.sh}). Every role may read, with
 * a session or an API token; the answer holds no logins or target URLs, so there is nothing to mask (RT-2).
 */
@RestController
@Tag(name = "Quality gate", description = "The verdict of a run for a CI pipeline: pass or fail the build (US-16)")
class GateController {

    private static final String RUN_URL = "\"runUrl\": \"https://ltp.example.com/runs/481\"";

    static final String PENDING_EXAMPLE = """
            {"runId": 481, "gate": "PENDING", "runStatus": "RUNNING",
             "reason": "The run is RUNNING. Ask again in a few seconds.", "baselineRunId": null, "rulesChecked": 0,
             "violatedRules": [], """ + RUN_URL + ", \"decidedAt\": null}";

    static final String PASS_EXAMPLE = """
            {"runId": 481, "gate": "PASS", "runStatus": "COMPLETED", "reason": "All 2 rules kept",
             "baselineRunId": 455, "rulesChecked": 2, "violatedRules": [], """ + RUN_URL + """
            , "decidedAt": "2026-12-11T10:02:05Z"}""";

    static final String WARN_EXAMPLE = """
            {"runId": 481, "gate": "WARN", "runStatus": "COMPLETED",
             "reason": "Not confirmed yet: 1 of 2 rules broken: p95 <= baseline + 10 % (1 of 2 runs in a row)",
             "baselineRunId": 455, "rulesChecked": 2,
             "violatedRules": [{"ruleId": 31, "metric": "P95", "condition": "p95 <= baseline + 10 %", "baseline": 77.4,
               "actual": 88.9, "limit": 85.14, "diffPct": 14.86, "status": "WARN", "confirmRuns": 2, "inARow": 1}],
             """ + RUN_URL + ", \"decidedAt\": \"2026-12-11T10:02:05Z\"}";

    static final String FAIL_EXAMPLE = """
            {"runId": 482, "gate": "FAIL", "runStatus": "COMPLETED",
             "reason": "1 of 2 rules broken: p95 <= baseline + 10 % (2 of 2 runs in a row)", "baselineRunId": 455,
             "rulesChecked": 2,
             "violatedRules": [{"ruleId": 31, "metric": "P95", "condition": "p95 <= baseline + 10 %", "baseline": 77.4,
               "actual": 101.2, "limit": 85.14, "diffPct": 30.75, "status": "FAIL", "confirmRuns": 2, "inARow": 2}],
             """ + RUN_URL + ", \"decidedAt\": \"2026-12-11T10:02:05Z\"}";

    static final String NO_BASELINE_EXAMPLE = """
            {"runId": 481, "gate": "NO_BASELINE", "runStatus": "COMPLETED",
             "reason": "The scenario has no baseline yet, so there is nothing to compare with. Set a COMPLETED run as its baseline; the runs after it are compared with it.",
             "baselineRunId": null, "rulesChecked": 0, "violatedRules": [], """ + RUN_URL + """
            , "decidedAt": "2026-12-11T10:02:05Z"}""";

    static final String ERROR_EXAMPLE = """
            {"runId": 481, "gate": "ERROR", "runStatus": "CANCELLED",
             "reason": "The run was CANCELLED, so it is not compared with the baseline. Only a COMPLETED run gets PASS or FAIL.",
             "baselineRunId": null, "rulesChecked": 0, "violatedRules": [], """ + RUN_URL + """
            , "decidedAt": "2026-12-11T10:01:12Z"}""";

    private static final String NOT_FOUND_EXAMPLE = """
            {"type": "about:blank", "title": "Not Found", "status": 404,
             "detail": "No run with id 481", "instance": "/api/v1/runs/481/gate",
             "correlationId": "4f6c1b2e-0d1a-4c9e-9a51-2f0e3c7d8b61"}""";

    private final GateService gates;

    GateController(GateService gates) {
        this.gates = gates;
    }

    @GetMapping("/api/v1/runs/{id}/gate")
    @Operation(
            operationId = "getRunGate",
            summary = "Get a run's quality gate",
            description = "The run's verdict (US-13) as a CI pipeline needs it: one word, a reason in plain words, and "
                    + "only the rules the run broke, with baseline, actual value, limit and difference. Always `200` for "
                    + "a run that exists: `PENDING` while the run goes and for about a second after its end, then "
                    + "`PASS`, `WARN`, `FAIL`, `NO_BASELINE` or `ERROR`, which never changes.\n\n"
                    + "**In a pipeline (US-16):** start the run with an API token (`POST /api/v1/runs`), ask this every "
                    + "5 s with the same token, and map the gate to the exit code: `PASS` 0 · `WARN` 0 with a warning · "
                    + "`FAIL` and `ERROR` 1 · `NO_BASELINE` your choice. Give up after the run's duration plus 5 minutes. "
                    + "`scripts/ltp-gate.sh` does all of it.\n\n"
                    + "Every role may read. The answer holds no logins or target URLs, so a VIEWER sees the same. "
                    + "A run that ended before automatic verdicts existed gets `ERROR`.")
    @ApiResponse(
            responseCode = "200",
            description = "The gate",
            content = @Content(
                    schema = @Schema(implementation = GateView.class),
                    examples = {
                        @ExampleObject(name = "PENDING", summary = "The run is still going", value = PENDING_EXAMPLE),
                        @ExampleObject(name = "PASS", summary = "Every rule kept: the build goes on", value = PASS_EXAMPLE),
                        @ExampleObject(name = "WARN", summary = "Broken, not confirmed yet (US-14): goes on with a warning",
                                value = WARN_EXAMPLE),
                        @ExampleObject(name = "FAIL", summary = "p95 30 % above the baseline: the build fails", value = FAIL_EXAMPLE),
                        @ExampleObject(name = "NO_BASELINE", summary = "Nothing to compare with: the pipeline's policy decides",
                                value = NO_BASELINE_EXAMPLE),
                        @ExampleObject(name = "ERROR", summary = "The run was cancelled: the build fails", value = ERROR_EXAMPLE)
                    }))
    @ApiResponse(
            responseCode = "404",
            description = "No such run",
            content = @Content(
                    mediaType = "application/problem+json",
                    schema = @Schema(implementation = ProblemDetail.class),
                    examples = @ExampleObject(value = NOT_FOUND_EXAMPLE)))
    GateView gate(@Parameter(description = "Run id", example = "481") @PathVariable long id) {
        // Scheme, host and port come from X-Forwarded-* behind Caddy (server.forward-headers-strategy: native)
        String runUrl = ServletUriComponentsBuilder.fromCurrentContextPath().path("/runs/{id}").buildAndExpand(id).toUriString();
        return gates.gate(id, runUrl);
    }
}
