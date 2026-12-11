package dev.ltp.control.baseline;

import dev.ltp.control.auth.AuthenticatedUser;
import dev.ltp.control.auth.Role;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.media.ArraySchema;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.ExampleObject;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.tags.Tag;
import java.util.List;
import org.springframework.http.ProblemDetail;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Baselines (US-11): mark a finished run as the known good result of its scenario, and read a scenario's
 * baselines. Every role reads (logins masked for a VIEWER); DEVELOPER and ADMIN set them, also with an API
 * token. The run itself shows whether it is the baseline, and the scenario's baseline, in
 * {@code GET /api/v1/runs/{id}}.
 */
@RestController
@Tag(name = "Baselines", description = "The known good run of a scenario, which later runs are compared with")
class BaselineController {

    static final String ACTIVE_EXAMPLE = """
            {"id": 7, "scenarioId": 12, "runId": 481, "scenarioVersion": 3, "active": true, "setBy": "dana",
             "setAt": "2026-12-11T09:30:00Z", "replacedAt": null, "p95": 77.4, "p99": 301.9, "rps": 48.7,
             "errorRate": 0.004}""";

    static final String REPLACED_EXAMPLE = """
            {"id": 4, "scenarioId": 12, "runId": 455, "scenarioVersion": 2, "active": false, "setBy": "omar",
             "setAt": "2026-12-02T16:00:00Z", "replacedAt": "2026-12-11T09:30:00Z", "p95": 81.0, "p99": 290.2,
             "rps": 49.1, "errorRate": 0.0}""";

    private static final String FORBIDDEN_EXAMPLE = """
            {"type": "about:blank", "title": "Forbidden", "status": 403,
             "detail": "Your role does not allow this action.", "instance": "/api/v1/runs/481/baseline",
             "correlationId": "4f6c1b2e-0d1a-4c9e-9a51-2f0e3c7d8b61"}""";

    private static final String RUN_NOT_FOUND_EXAMPLE = """
            {"type": "about:blank", "title": "Not Found", "status": 404, "detail": "No run with id 481",
             "instance": "/api/v1/runs/481/baseline", "correlationId": "4f6c1b2e-0d1a-4c9e-9a51-2f0e3c7d8b61"}""";

    private static final String NOT_COMPLETED_EXAMPLE = """
            {"type": "about:blank", "title": "Conflict", "status": 409,
             "detail": "Run 481 is FAILED; only a COMPLETED run can be the baseline.",
             "instance": "/api/v1/runs/481/baseline", "correlationId": "4f6c1b2e-0d1a-4c9e-9a51-2f0e3c7d8b61"}""";

    private static final String NO_RESULTS_EXAMPLE = """
            {"type": "about:blank", "title": "Conflict", "status": 409,
             "detail": "Run 481 has no final results yet (they are stored a few seconds after the run ends, and a run that measured nothing has none), so it cannot be the baseline.",
             "instance": "/api/v1/runs/481/baseline", "correlationId": "4f6c1b2e-0d1a-4c9e-9a51-2f0e3c7d8b61"}""";

    private static final String SCENARIO_NOT_FOUND_EXAMPLE = """
            {"type": "about:blank", "title": "Not Found", "status": 404, "detail": "No scenario with id 12",
             "instance": "/api/v1/scenarios/12/baselines", "correlationId": "4f6c1b2e-0d1a-4c9e-9a51-2f0e3c7d8b61"}""";

    private final BaselineService baselines;

    BaselineController(BaselineService baselines) {
        this.baselines = baselines;
    }

    @PostMapping("/api/v1/runs/{id}/baseline")
    @PreAuthorize(Role.IS_DEVELOPER)
    @Operation(
            operationId = "setBaseline",
            summary = "Make a run the baseline of its scenario",
            description = "Marks a COMPLETED run with complete results as the scenario's baseline (US-11): later runs "
                    + "of the scenario, of any version, are compared with it. The scenario's previous baseline is "
                    + "replaced and stays in its history (`GET /api/v1/scenarios/{id}/baselines`); a scenario has at "
                    + "most one active baseline and never goes back to none. Setting the current baseline again "
                    + "changes nothing. DEVELOPER or ADMIN, also with an API token; audited as `baseline.set`. Pages "
                    + "of the scenario's running runs get the new baseline through their live stream.")
    @ApiResponse(
            responseCode = "200",
            description = "The run is the scenario's baseline",
            content = @Content(schema = @Schema(implementation = BaselineView.class), examples = @ExampleObject(value = ACTIVE_EXAMPLE)))
    @ApiResponse(
            responseCode = "403",
            description = "Viewers cannot set baselines; nothing changes",
            content = @Content(
                    mediaType = "application/problem+json",
                    schema = @Schema(implementation = ProblemDetail.class),
                    examples = @ExampleObject(value = FORBIDDEN_EXAMPLE)))
    @ApiResponse(
            responseCode = "404",
            description = "No such run",
            content = @Content(
                    mediaType = "application/problem+json",
                    schema = @Schema(implementation = ProblemDetail.class),
                    examples = @ExampleObject(value = RUN_NOT_FOUND_EXAMPLE)))
    @ApiResponse(
            responseCode = "409",
            description = "The run is not COMPLETED, or its results are missing or partial; the baseline stays as it was",
            content = @Content(
                    mediaType = "application/problem+json",
                    schema = @Schema(implementation = ProblemDetail.class),
                    examples = {
                        @ExampleObject(name = "not-completed", summary = "The run failed", value = NOT_COMPLETED_EXAMPLE),
                        @ExampleObject(name = "no-results", summary = "No stored results", value = NO_RESULTS_EXAMPLE)
                    }))
    BaselineView set(
            @Parameter(description = "Run id", example = "481") @PathVariable long id,
            @AuthenticationPrincipal AuthenticatedUser user) {
        return baselines.set(id, user).shownTo(user.role());
    }

    @GetMapping("/api/v1/scenarios/{id}/baselines")
    @Operation(
            operationId = "listBaselines",
            summary = "List a scenario's baselines",
            description = "The scenario's active baseline first, then the ones it replaced, newest first; empty if it "
                    + "never had one. Every role may read; for a VIEWER, logins are masked (`d***`).")
    @ApiResponse(
            responseCode = "200",
            description = "The baselines",
            content = @Content(
                    array = @ArraySchema(schema = @Schema(implementation = BaselineView.class)),
                    examples = @ExampleObject(value = "[" + ACTIVE_EXAMPLE + ", " + REPLACED_EXAMPLE + "]")))
    @ApiResponse(
            responseCode = "404",
            description = "No such scenario",
            content = @Content(
                    mediaType = "application/problem+json",
                    schema = @Schema(implementation = ProblemDetail.class),
                    examples = @ExampleObject(value = SCENARIO_NOT_FOUND_EXAMPLE)))
    List<BaselineView> history(
            @Parameter(description = "Scenario id", example = "12") @PathVariable long id,
            @AuthenticationPrincipal AuthenticatedUser user) {
        return baselines.history(id).stream().map(baseline -> baseline.shownTo(user.role())).toList();
    }
}
