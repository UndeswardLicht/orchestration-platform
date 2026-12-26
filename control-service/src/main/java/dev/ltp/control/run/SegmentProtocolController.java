package dev.ltp.control.run;

import dev.ltp.common.protocol.WorkerProtocol;
import dev.ltp.common.protocol.WorkerProtocol.FinishRequest;
import dev.ltp.control.config.OpenApiConfig;
import dev.ltp.control.worker.WorkerPrincipal;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.ExampleObject;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import org.springframework.http.MediaType;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

/**
 * The run part of the worker protocol (US-03, 05-tech-stack.md §4): a worker loads the script of its
 * segment and reports when k6 ended. Workers only; the reverse proxy answers 404 for {@code /internal/*}.
 */
@RestController
@Tag(name = "Worker protocol (internal)")
class SegmentProtocolController {

    private static final String FORBIDDEN_EXAMPLE = """
            {"type": "about:blank", "title": "Forbidden", "status": 403,
             "detail": "No active segment of this worker uses scenario version 31",
             "instance": "/internal/v1/scenario-versions/31/script",
             "correlationId": "4f6c1b2e-0d1a-4c9e-9a51-2f0e3c7d8b61"}""";

    @Schema(name = "SegmentFinishRequest", description = "How k6 of the segment ended")
    record FinishBody(
            @Schema(example = "1", description = "Attempt from the ASSIGN command") @NotNull @Min(1) Integer attempt,
            @Schema(example = "0", description = "k6 exit code: 0 ok, 99 the script's thresholds failed (still a "
                            + "normal end), other values fail the run; -1 if k6 could not be started")
                    @NotNull
                    @Min(-1)
                    Integer exitCode,
            @Schema(nullable = true, description = "End-of-test summary of k6, if any") @Size(max = 65_536) String k6Summary,
            @Schema(
                            example = "Cannot start k6: Docker did not answer this worker",
                            nullable = true,
                            description = "Why the worker could not run the segment, or why it stopped k6")
                    @Size(max = 2000)
                    String error,
            @Schema(
                            example = "api.example.org",
                            nullable = true,
                            description = "The first host other than the ASSIGN command's `allowedHost` that k6 "
                                    + "sent a request to; the worker then stopped k6. Fails the run (egress "
                                    + "control)")
                    @Size(max = 253)
                    String foreignHost,
            @Schema(
                            example = "ReferenceError: settings is not defined\n  at script.js:2:11(11)",
                            nullable = true,
                            description = "What k6 logged as errors (script line and message), one below the other, "
                                    + "whatever the exit code; null if nothing")
                    @Size(max = WorkerProtocol.MAX_K6_ERRORS)
                    String k6Errors) {}

    private final RunCoordinator coordinator;

    SegmentProtocolController(RunCoordinator coordinator) {
        this.coordinator = coordinator;
    }

    @GetMapping(value = WorkerProtocol.BASE_PATH + "/scenario-versions/{id}/script", produces = MediaType.TEXT_PLAIN_VALUE)
    @Operation(
            operationId = "getScenarioScript",
            summary = "Load the script of a segment",
            description = "The k6 script of a scenario version, as plain text. Only for a worker that holds an "
                    + "ASSIGNED or RUNNING segment of a run of this version (`scriptRef` of the ASSIGN command).",
            security = @SecurityRequirement(name = OpenApiConfig.WORKER_SECRET_SCHEME))
    @ApiResponse(
            responseCode = "200",
            description = "The script",
            content = @Content(
                    mediaType = MediaType.TEXT_PLAIN_VALUE,
                    examples = @ExampleObject(value = "import http from 'k6/http';\nexport default function () {\n"
                            + "  http.get(__ENV.BASE_URL + '/');\n}\n")))
    @ApiResponse(
            responseCode = "403",
            description = "This worker runs no segment of this version",
            content = @Content(
                    mediaType = "application/problem+json",
                    schema = @Schema(implementation = ProblemDetail.class),
                    examples = @ExampleObject(value = FORBIDDEN_EXAMPLE)))
    String script(
            @Parameter(description = "Scenario version id", example = "31") @PathVariable long id,
            @AuthenticationPrincipal WorkerPrincipal worker) {
        return coordinator.script(worker.workerId(), id);
    }

    @PostMapping(WorkerProtocol.BASE_PATH + "/segments/{segmentId}/finish")
    @Operation(
            operationId = "finishSegment",
            summary = "Report the end of a segment",
            description = "Sent once k6 of the segment has exited (or could not start). A repeated report is "
                    + "ignored. A failing exit code fails the run with a reason naming the worker; when every "
                    + "segment has finished normally the run is COMPLETED. A `foreignHost` (k6 sent a request "
                    + "to a host other than the run's verified target) fails the run and is audited as "
                    + "`egress.violation`.",
            security = @SecurityRequirement(name = OpenApiConfig.WORKER_SECRET_SCHEME),
            requestBody = @io.swagger.v3.oas.annotations.parameters.RequestBody(
                    content = @Content(examples = {
                        @ExampleObject(name = "ended", value = "{\"attempt\": 1, \"exitCode\": 0}"),
                        @ExampleObject(
                                name = "script error",
                                value = "{\"attempt\": 1, \"exitCode\": 107, \"k6Errors\": \"ReferenceError: settings is "
                                        + "not defined\\n  at script.js:2:11(11)\"}"),
                        @ExampleObject(
                                name = "not started",
                                value = "{\"attempt\": 1, \"exitCode\": -1, \"error\": \"Cannot start k6: Docker did not answer this worker\"}"),
                        @ExampleObject(
                                name = "foreign host",
                                value = "{\"attempt\": 1, \"exitCode\": 105, \"error\": \"k6 sent a request to "
                                        + "'api.example.org', which is not the run's target host 'demo-target'\", "
                                        + "\"foreignHost\": \"api.example.org\"}")
                    })))
    @ApiResponse(responseCode = "204", description = "Recorded")
    @ApiResponse(
            responseCode = "403",
            description = "The segment belongs to another worker",
            content = @Content(
                    mediaType = "application/problem+json",
                    schema = @Schema(implementation = ProblemDetail.class),
                    examples = @ExampleObject(value = """
                            {"type": "about:blank", "title": "Forbidden", "status": 403,
                             "detail": "Segment 7 belongs to another worker", "instance": "/internal/v1/segments/7/finish",
                             "correlationId": "4f6c1b2e-0d1a-4c9e-9a51-2f0e3c7d8b61"}""")))
    @ApiResponse(
            responseCode = "404",
            description = "No such segment",
            content = @Content(
                    mediaType = "application/problem+json",
                    schema = @Schema(implementation = ProblemDetail.class),
                    examples = @ExampleObject(value = """
                            {"type": "about:blank", "title": "Not Found", "status": 404,
                             "detail": "No segment with id 7", "instance": "/internal/v1/segments/7/finish",
                             "correlationId": "4f6c1b2e-0d1a-4c9e-9a51-2f0e3c7d8b61"}""")))
    @ApiResponse(
            responseCode = "409",
            description = "The attempt is outdated (the segment was given to another worker)",
            content = @Content(
                    mediaType = "application/problem+json",
                    schema = @Schema(implementation = ProblemDetail.class),
                    examples = @ExampleObject(value = """
                            {"type": "about:blank", "title": "Conflict", "status": 409,
                             "detail": "Attempt 1 of segment 7 is outdated; the current attempt is 2",
                             "instance": "/internal/v1/segments/7/finish",
                             "correlationId": "4f6c1b2e-0d1a-4c9e-9a51-2f0e3c7d8b61"}""")))
    ResponseEntity<Void> finish(
            @Parameter(description = "Segment id", example = "7") @PathVariable long segmentId,
            @AuthenticationPrincipal WorkerPrincipal worker,
            @Valid @RequestBody FinishBody body) {
        coordinator.finish(
                worker.workerId(),
                segmentId,
                new FinishRequest(body.attempt(), body.exitCode(), body.k6Summary(), body.error(), body.foreignHost(),
                        body.k6Errors()));
        return ResponseEntity.noContent().build();
    }
}
