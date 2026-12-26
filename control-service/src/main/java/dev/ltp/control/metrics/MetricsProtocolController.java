package dev.ltp.control.metrics;

import dev.ltp.common.protocol.WorkerProtocol;
import dev.ltp.common.protocol.WorkerProtocol.MetricsBatch;
import dev.ltp.common.protocol.WorkerProtocol.SecondMetrics;
import dev.ltp.control.config.OpenApiConfig;
import dev.ltp.control.worker.WorkerPrincipal;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.media.ArraySchema;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.ExampleObject;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.util.List;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

/**
 * The metrics part of the worker protocol (T-05): a worker sends the per-second metrics of its segment
 * about once per second. Workers only; the reverse proxy answers 404 for {@code /internal/*}.
 */
@RestController
@Tag(name = "Worker protocol (internal)")
class MetricsProtocolController {

    private static final String BATCH_EXAMPLE = """
            {"attempt": 1, "seconds": [
              {"epochSecond": 1796032807, "digest": "AAAAAkApAAAAAAAAQEQMzMzMzM1CyAAAANIEGgAEP4AAAEFIAAA/gAAAQZAAAD+AAABB+ZmaP4AAAEIgZmY=", "reqs": 412, "failed": 0, "vus": 100},
              {"epochSecond": 1796032808, "digest": "AAAAAkApAAAAAAAAQEQMzMzMzM1CyAAAANIEGgAEP4AAAEFIAAA/gAAAQZAAAD+AAABB+ZmaP4AAAEIgZmY=", "reqs": 398, "failed": 2, "vus": 100}]}""";

    @Schema(name = "MetricsBatch", description = "Seconds of one segment attempt, oldest first")
    record BatchBody(
            @Schema(example = "1", description = "Attempt from the ASSIGN command") @NotNull @Min(1) Integer attempt,
            @ArraySchema(
                            arraySchema = @Schema(description = "At most 600 seconds; a second already stored is kept as it is"),
                            schema = @Schema(implementation = SecondBody.class))
                    @NotNull
                    @Size(max = MetricsService.MAX_SECONDS, message = "must have at most {max} seconds")
                    List<@Valid @NotNull SecondBody> seconds) {

        MetricsBatch toBatch() {
            return new MetricsBatch(attempt, seconds.stream()
                    .map(s -> new SecondMetrics(s.epochSecond(), s.digest(), s.reqs(), s.failed(), s.vus()))
                    .toList());
        }
    }

    @Schema(name = "SecondMetrics", description = "One UTC second of one worker")
    record SecondBody(
            @Schema(example = "1796032807", description = "The whole UTC second (Unix time) the samples belong to")
                    @NotNull
                    Long epochSecond,
            @Schema(description = "Base64 t-digest of http_req_duration in ms (DigestCodec)") @NotBlank String digest,
            @Schema(example = "412", description = "Requests that ended in this second") @NotNull @Min(0) Long reqs,
            @Schema(example = "0", description = "Of those, the failed ones") @NotNull @Min(0) Long failed,
            @Schema(example = "100", description = "Most active VUs in this second") @NotNull @Min(0) Integer vus) {}

    private final MetricsService metrics;

    MetricsProtocolController(MetricsService metrics) {
        this.metrics = metrics;
    }

    @PostMapping(WorkerProtocol.BASE_PATH + "/segments/{segmentId}/metrics")
    @Operation(
            operationId = "sendSegmentMetrics",
            summary = "Send per-second metrics of a segment",
            description = "About once per second while k6 runs, and the rest right before the end is reported. "
                    + "Seconds are whole UTC seconds from k6's own timestamps, so the seconds of all workers line "
                    + "up. Resending is safe: a second that is already stored is kept. Accepted while the segment "
                    + "runs and up to 60 s after it ended. Also counts as a heartbeat.",
            security = @SecurityRequirement(name = OpenApiConfig.WORKER_SECRET_SCHEME),
            requestBody = @io.swagger.v3.oas.annotations.parameters.RequestBody(
                    content = @Content(examples = @ExampleObject(value = BATCH_EXAMPLE))))
    @ApiResponse(responseCode = "204", description = "Stored (seconds already there are left as they were)")
    @ApiResponse(
            responseCode = "400",
            description = "A second lies outside the segment's time (a worker clock off by more than 60 s), its digest "
                    + "is unreadable, a count is negative, or the batch has more than 600 seconds",
            content = @Content(
                    mediaType = "application/problem+json",
                    schema = @Schema(implementation = ProblemDetail.class),
                    examples = @ExampleObject(value = """
                            {"type": "about:blank", "title": "Bad Request", "status": 400, "detail": "Validation failed",
                             "instance": "/internal/v1/segments/7/metrics",
                             "correlationId": "4f6c1b2e-0d1a-4c9e-9a51-2f0e3c7d8b61",
                             "errors": [{"field": "seconds[0].digest", "message": "must be a base64 t-digest (DigestCodec), 1 byte to 64 KB"}]}""")))
    @ApiResponse(
            responseCode = "403",
            description = "The segment belongs to another worker",
            content = @Content(
                    mediaType = "application/problem+json",
                    schema = @Schema(implementation = ProblemDetail.class),
                    examples = @ExampleObject(value = """
                            {"type": "about:blank", "title": "Forbidden", "status": 403,
                             "detail": "Segment 7 belongs to another worker", "instance": "/internal/v1/segments/7/metrics",
                             "correlationId": "4f6c1b2e-0d1a-4c9e-9a51-2f0e3c7d8b61"}""")))
    @ApiResponse(
            responseCode = "404",
            description = "No such segment",
            content = @Content(
                    mediaType = "application/problem+json",
                    schema = @Schema(implementation = ProblemDetail.class),
                    examples = @ExampleObject(value = """
                            {"type": "about:blank", "title": "Not Found", "status": 404,
                             "detail": "No segment with id 7", "instance": "/internal/v1/segments/7/metrics",
                             "correlationId": "4f6c1b2e-0d1a-4c9e-9a51-2f0e3c7d8b61"}""")))
    @ApiResponse(
            responseCode = "409",
            description = "The attempt is outdated, or the segment ended more than 60 s ago; the worker stops sending",
            content = @Content(
                    mediaType = "application/problem+json",
                    schema = @Schema(implementation = ProblemDetail.class),
                    examples = @ExampleObject(value = """
                            {"type": "about:blank", "title": "Conflict", "status": 409,
                             "detail": "Segment 7 ended at 2026-11-30T10:02:03Z; its metrics are no longer accepted",
                             "instance": "/internal/v1/segments/7/metrics",
                             "correlationId": "4f6c1b2e-0d1a-4c9e-9a51-2f0e3c7d8b61"}""")))
    ResponseEntity<Void> metrics(
            @Parameter(description = "Segment id", example = "7") @PathVariable long segmentId,
            @AuthenticationPrincipal WorkerPrincipal worker,
            @Valid @RequestBody BatchBody body) {
        metrics.accept(worker.workerId(), segmentId, body.toBatch());
        return ResponseEntity.noContent().build();
    }
}
