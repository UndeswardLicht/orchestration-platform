package dev.ltp.control.history;

import dev.ltp.control.auth.AuthenticatedUser;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.ExampleObject;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import org.springframework.http.ProblemDetail;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** Two runs of one scenario side by side (US-19). Every role may read it; a VIEWER gets the runs masked (RT-2). */
@RestController
class RunComparisonController {

    private static final String RUN_A = """
            {"id": 481, "scenarioId": 12, "scenarioName": "Checkout API", "scenarioVersion": 3, "scenarioVersionId": 31,
             "targetUrl": "http://demo-target:8090", "profile": {"type": "constant-vus", "vus": 400}, "durationSec": 60,
             "workers": 4, "rpsLimit": 1000, "k6Cpus": 1.0, "k6MemoryMb": 512, "warmupSec": 10, "status": "COMPLETED",
             "failureReason": null, "startedBy": "dana", "source": "UI", "createdAt": "2026-12-01T10:00:00Z",
             "startedAt": "2026-12-01T10:00:03Z", "finishedAt": "2026-12-01T10:01:04Z", "cancelledBy": null,
             "cancelRequestedAt": null, "reassigned": false, "baseline": true, "verdict": "NO_BASELINE"}""";

    /** Run 482 without its workers, status and verdict, which each example adds. */
    private static final String RUN_B = """
            {"id": 482, "scenarioId": 12, "scenarioName": "Checkout API", "scenarioVersion": 3, "scenarioVersionId": 31,
             "targetUrl": "http://demo-target:8090", "profile": {"type": "constant-vus", "vus": 400}, "durationSec": 60,
             "rpsLimit": 1000, "k6Cpus": 1.0, "k6MemoryMb": 512, "warmupSec": 10, "failureReason": null,
             "startedBy": "dana", "source": "API", "createdAt": "2026-12-02T10:00:00Z",
             "startedAt": "2026-12-02T10:00:03Z", "finishedAt": "2026-12-02T10:01:04Z", "reassigned": false,
             "baseline": false, """;

    private static final String SUMMARY_A = """
            {"p50": 38.2, "p95": 77.4, "p99": 301.9, "mean": 47.1, "max": 1210.5, "rps": 398.6, "errorRate": 0.0,
             "requests": 19930, "failed": 0, "seconds": 50, "from": "2026-12-01T10:00:13Z", "to": "2026-12-01T10:01:02Z",
             "warmupSec": 10, "warmupLeftOut": true, "gapSeconds": 0, "partial": false, "done": true}""";

    /** The summary of run 482 without {@code partial}. */
    private static final String SUMMARY_B = """
            {"p50": 43.9, "p95": 88.9, "p99": 310.2, "mean": 53.8, "max": 1180.0, "rps": 396.2, "errorRate": 0.002,
             "requests": 19810, "failed": 40, "seconds": 50, "from": "2026-12-02T10:00:13Z", "to": "2026-12-02T10:01:02Z",
             "warmupSec": 10, "warmupLeftOut": true, "gapSeconds": 0, "done": true, """;

    /** p95 worse by 14.86 %, p99 and rps about the same, errors where there were none: no percentage. */
    private static final String METRICS = """
            , "metrics": [
              {"metric": "P95", "a": 77.4, "b": 88.9, "diff": 11.5, "diffPct": 14.86, "change": "WORSE"},
              {"metric": "P99", "a": 301.9, "b": 310.2, "diff": 8.3, "diffPct": 2.75, "change": "SAME"},
              {"metric": "ERROR_RATE", "a": 0.0, "b": 0.002, "diff": 0.002, "diffPct": null, "change": "WORSE"},
              {"metric": "RPS", "a": 398.6, "b": 396.2, "diff": -2.4, "diffPct": -0.6, "change": "SAME"},
              {"metric": "AVG", "a": 47.1, "b": 53.8, "diff": 6.7, "diffPct": 14.23, "change": "WORSE"}],
             "p95PerSecond": [{"second": 10, "a": 76.9, "b": 87.2}, {"second": 11, "a": 78.1, "b": 90.4}],
             """;

    private static final String SIDE_A = "{\"a\": {\"run\": " + RUN_A + ", \"summary\": " + SUMMARY_A + "}, ";

    private static final String COMPARABLE_EXAMPLE = SIDE_A + "\"b\": {\"run\": " + RUN_B + """
            "workers": 4, "status": "COMPLETED", "cancelledBy": null, "cancelRequestedAt": null, "verdict": "FAIL"},
             "summary": """ + SUMMARY_B + "\"partial\": false}}" + METRICS + "\"warnings\": []}";

    private static final String WARNINGS_EXAMPLE = SIDE_A + "\"b\": {\"run\": " + RUN_B + """
            "workers": 2, "status": "CANCELLED", "cancelledBy": "dana", "cancelRequestedAt": "2026-12-02T10:01:03Z",
             "verdict": "ERROR"},
             "summary": """ + SUMMARY_B + "\"partial\": true}}" + METRICS + """
            "warnings": [
              {"code": "NOT_COMPLETED", "message": "Run 482 is CANCELLED: its results are partial."},
              {"code": "WORKERS", "message": "Run 481 ran on 4 workers, run 482 ran on 2 workers."}]}""";

    private static final String VALIDATION_EXAMPLE = """
            {"type": "about:blank", "title": "Bad Request", "status": 400, "detail": "Validation failed",
             "instance": "/api/v1/runs/compare", "correlationId": "4f6c1b2e-0d1a-4c9e-9a51-2f0e3c7d8b61",
             "errors": [{"field": "b", "message": "must be a run of the same scenario as 'a': run 481 is of 'Checkout API', run 490 of 'Search'"}]}""";

    private static final String NOT_FOUND_EXAMPLE = """
            {"type": "about:blank", "title": "Not Found", "status": 404, "detail": "No run with id 482",
             "instance": "/api/v1/runs/compare", "correlationId": "4f6c1b2e-0d1a-4c9e-9a51-2f0e3c7d8b61"}""";

    private static final String CONFLICT_EXAMPLE = """
            {"type": "about:blank", "title": "Conflict", "status": 409,
             "detail": "Run 482 is still RUNNING; it can be compared once it has ended.",
             "instance": "/api/v1/runs/compare", "correlationId": "4f6c1b2e-0d1a-4c9e-9a51-2f0e3c7d8b61"}""";

    private final RunComparisonService comparisons;

    RunComparisonController(RunComparisonService comparisons) {
        this.comparisons = comparisons;
    }

    @GetMapping("/api/v1/runs/compare")
    @Operation(
            tags = "Runs",
            operationId = "compareRuns",
            summary = "Compare two runs",
            description = "Two ended runs of one scenario side by side (US-19): `b` measured against `a`, so give the older "
                    + "or the known good run as `a`. Each metric has both values, the difference and the difference in "
                    + "percent, and whether `b` is better, worse or about the same (below 5 %, for the error rate below "
                    + "0.1 percentage points). The values are the runs' own summaries (merged t-digests, never averaged).\n\n"
                    + "`warnings` says why a difference may not come from the system under test: another script version, "
                    + "load, duration, number of workers, target, warm-up or limits; a run that did not complete; many "
                    + "failed requests. `p95PerSecond` has the p95 of both runs by second since every worker had started.\n\n"
                    + "This is not a verdict: threshold rules do not matter here. For a VIEWER, logins are masked (`d***`) "
                    + "and target URLs lose user-info, query and fragment.")
    @ApiResponse(
            responseCode = "200",
            description = "Both runs, the differences and the warnings",
            content = @Content(
                    schema = @Schema(implementation = RunComparison.class),
                    examples = {
                        @ExampleObject(name = "comparable (p95 worse, errors where there were none)", value = COMPARABLE_EXAMPLE),
                        @ExampleObject(name = "with warnings", value = WARNINGS_EXAMPLE)
                    }))
    @ApiResponse(
            responseCode = "400",
            description = "The same run twice, runs of two scenarios, or `a` or `b` missing or not a number",
            content = @Content(
                    mediaType = "application/problem+json",
                    schema = @Schema(implementation = ProblemDetail.class),
                    examples = @ExampleObject(value = VALIDATION_EXAMPLE)))
    @ApiResponse(
            responseCode = "404",
            description = "No such run",
            content = @Content(
                    mediaType = "application/problem+json",
                    schema = @Schema(implementation = ProblemDetail.class),
                    examples = @ExampleObject(value = NOT_FOUND_EXAMPLE)))
    @ApiResponse(
            responseCode = "409",
            description = "A run has not ended yet, or has no results",
            content = @Content(
                    mediaType = "application/problem+json",
                    schema = @Schema(implementation = ProblemDetail.class),
                    examples = @ExampleObject(value = CONFLICT_EXAMPLE)))
    RunComparison compare(
            @Parameter(description = "Id of the run to compare with (before)", example = "481") @RequestParam long a,
            @Parameter(description = "Id of the run that is compared (after)", example = "482") @RequestParam long b,
            @AuthenticationPrincipal AuthenticatedUser user) {
        return comparisons.compare(a, b, user.role());
    }
}
