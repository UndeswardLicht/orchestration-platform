package dev.ltp.control.history;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.ExampleObject;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import org.springframework.http.ProblemDetail;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** How the p95 of a scenario changed over its last runs (US-20). Every role reads the same answer. */
@RestController
class TrendController {

    private static final String TREND_EXAMPLE = """
            {"scenarioId": 12, "baseline": {"runId": 481, "p95": 77.4}, "referenceRunId": 481, "points": [
              {"runId": 481, "createdAt": "2026-12-01T10:00:00Z", "scenarioVersion": 3, "status": "COMPLETED",
               "verdict": "NO_BASELINE", "p95": 77.4, "partial": false, "differsIn": []},
              {"runId": 482, "createdAt": "2026-12-02T10:00:00Z", "scenarioVersion": 3, "status": "COMPLETED",
               "verdict": "FAIL", "p95": 88.9, "partial": false, "differsIn": []},
              {"runId": 485, "createdAt": "2026-12-03T10:00:00Z", "scenarioVersion": 4, "status": "CANCELLED",
               "verdict": "ERROR", "p95": 141.3, "partial": true, "differsIn": ["LOAD", "WORKERS"]}]}""";

    private static final String EMPTY_EXAMPLE = """
            {"scenarioId": 12, "points": [], "baseline": null, "referenceRunId": null}""";

    private static final String VALIDATION_EXAMPLE = """
            {"type": "about:blank", "title": "Bad Request", "status": 400, "detail": "Validation failed",
             "instance": "/api/v1/scenarios/12/trend", "correlationId": "4f6c1b2e-0d1a-4c9e-9a51-2f0e3c7d8b61",
             "errors": [{"field": "last", "message": "must be between 1 and 100"}]}""";

    private static final String NOT_FOUND_EXAMPLE = """
            {"type": "about:blank", "title": "Not Found", "status": 404, "detail": "No scenario with id 12",
             "instance": "/api/v1/scenarios/12/trend", "correlationId": "4f6c1b2e-0d1a-4c9e-9a51-2f0e3c7d8b61"}""";

    private final TrendService trends;

    TrendController(TrendService trends) {
        this.trends = trends;
    }

    @GetMapping("/api/v1/scenarios/{id}/trend")
    @Operation(
            tags = "Runs",
            operationId = "getTrend",
            summary = "Get a scenario's p95 trend",
            description = "The p95 of the scenario's last runs, of every version, oldest first, and its active baseline "
                    + "(US-20), so that slow degradation shows even if no single run fails. Each p95 is the run's own summary "
                    + "(merged t-digests, never averaged).\n\n"
                    + "Every ended run that measured response times is a point. `partial` marks one that was cancelled or "
                    + "failed. `differsIn` names what was set up differently from the baseline's run (without a baseline: from "
                    + "the newest point): load, duration, number of workers or target. Such a run may be slower for that reason "
                    + "alone.\n\n"
                    + "The answer holds no logins and no target URLs; it is the same for every role.")
    @ApiResponse(
            responseCode = "200",
            description = "The points and the baseline",
            content = @Content(
                    schema = @Schema(implementation = Trend.class),
                    examples = {
                        @ExampleObject(name = "trend", summary = "Three runs, the first is the baseline", value = TREND_EXAMPLE),
                        @ExampleObject(name = "empty", summary = "No run with results yet", value = EMPTY_EXAMPLE)
                    }))
    @ApiResponse(
            responseCode = "400",
            description = "`last` is out of range or not a number",
            content = @Content(
                    mediaType = "application/problem+json",
                    schema = @Schema(implementation = ProblemDetail.class),
                    examples = @ExampleObject(value = VALIDATION_EXAMPLE)))
    @ApiResponse(
            responseCode = "404",
            description = "No such scenario",
            content = @Content(
                    mediaType = "application/problem+json",
                    schema = @Schema(implementation = ProblemDetail.class),
                    examples = @ExampleObject(value = NOT_FOUND_EXAMPLE)))
    Trend trend(
            @Parameter(description = "Scenario id", example = "12") @PathVariable long id,
            @Parameter(description = "How many runs at most, the newest ones; 1 to 100", example = "20")
                    @RequestParam(defaultValue = "20")
                    int last) {
        return trends.trend(id, last);
    }
}
