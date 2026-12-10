package dev.ltp.control.admin;

import dev.ltp.control.config.OpenApiConfig;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import dev.ltp.control.auth.AuthenticatedUser;
import dev.ltp.control.auth.Role;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.ExampleObject;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import java.math.BigDecimal;
import java.time.Instant;
import org.springframework.http.ProblemDetail;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Run limits (US-22) and k6 container resources (US-08): every signed-in user reads them, only an admin
 * changes them.
 */
@RestController
@RequestMapping("/api/v1/settings/limits")
@Tag(name = "Settings", description = "Platform settings: run limits (US-22) and k6 container resources (US-08)")
class LimitsController {

    private static final String LIMITS_EXAMPLE = """
            {"maxRps": 1000, "maxDurationSec": 1800, "k6Cpus": 1.0, "k6MemoryMb": 512, "warmupSec": 10,
             "updatedAt": "2026-11-29T09:15:00Z", "updatedBy": "admin"}""";

    private static final String VALIDATION_EXAMPLE = """
            {"type": "about:blank", "title": "Bad Request", "status": 400, "detail": "Validation failed",
             "instance": "/api/v1/settings/limits", "correlationId": "4f6c1b2e-0d1a-4c9e-9a51-2f0e3c7d8b61",
             "errors": [{"field": "maxRps", "message": "must be less than or equal to 100000"}]}""";

    private static final String FORBIDDEN_EXAMPLE = """
            {"type": "about:blank", "title": "Forbidden", "status": 403,
             "detail": "Your role does not allow this action.", "instance": "/api/v1/settings/limits",
             "correlationId": "4f6c1b2e-0d1a-4c9e-9a51-2f0e3c7d8b61"}""";

    @Schema(description = "New run limits, k6 container resources and warm-up; all five are required")
    record UpdateLimitsRequest(
            @Schema(example = "1000", description = "Most HTTP requests per second of one run, over all its workers")
                    @NotNull
                    @Min(RunLimits.MIN_RPS)
                    @Max(RunLimits.MAX_RPS)
                    Integer maxRps,
            @Schema(example = "1800", description = "Longest duration of one run in seconds (10 s to 24 h)")
                    @NotNull
                    @Min(RunLimits.MIN_DURATION_SEC)
                    @Max(RunLimits.MAX_DURATION_SEC)
                    Integer maxDurationSec,
            @Schema(example = "1.0", description = "CPUs of each k6 container (0.1 to 16, at most two decimals)")
                    @NotNull
                    @DecimalMin(RunLimits.MIN_K6_CPUS)
                    @DecimalMax(RunLimits.MAX_K6_CPUS)
                    @Digits(integer = 2, fraction = 2)
                    BigDecimal k6Cpus,
            @Schema(example = "512", description = "Memory of each k6 container in MB, swap included (128 MB to 64 GB)")
                    @NotNull
                    @Min(RunLimits.MIN_K6_MEMORY_MB)
                    @Max(RunLimits.MAX_K6_MEMORY_MB)
                    Integer k6MemoryMb,
            @Schema(example = "10", description = "Seconds after every worker started that the run summary leaves out (0 to 600)")
                    @NotNull
                    @Min(RunLimits.MIN_WARMUP_SEC)
                    @Max(RunLimits.MAX_WARMUP_SEC)
                    Integer warmupSec) {}

    @Schema(description = "The run limits and k6 container resources in force")
    record LimitsResponse(
            @Schema(
                            example = "1000",
                            description = "Most HTTP requests per second of one run, over all its workers",
                            requiredMode = Schema.RequiredMode.REQUIRED)
                    int maxRps,
            @Schema(example = "1800", description = "Longest duration of one run in seconds", requiredMode = Schema.RequiredMode.REQUIRED)
                    int maxDurationSec,
            @Schema(example = "1.0", description = "CPUs of each k6 container", requiredMode = Schema.RequiredMode.REQUIRED)
                    BigDecimal k6Cpus,
            @Schema(example = "512", description = "Memory of each k6 container in MB, swap included",
                            requiredMode = Schema.RequiredMode.REQUIRED)
                    int k6MemoryMb,
            @Schema(example = "10", description = "Seconds after every worker started that the run summary leaves out",
                            requiredMode = Schema.RequiredMode.REQUIRED)
                    int warmupSec,
            @Schema(example = "2026-11-29T09:15:00Z", description = "Last change", requiredMode = Schema.RequiredMode.REQUIRED)
                    Instant updatedAt,
            @Schema(example = "admin", nullable = true, description = "Who changed them last; null = the defaults")
                    String updatedBy) {

        static LimitsResponse of(LimitsService.LimitsView view) {
            RunLimits limits = view.limits();
            return new LimitsResponse(
                    limits.maxRps(), limits.maxDurationSec(), limits.k6Cpus(), limits.k6MemoryMb(), limits.warmupSec(),
                    view.updatedAt(), view.updatedBy());
        }
    }

    private final LimitsService limits;

    LimitsController(LimitsService limits) {
        this.limits = limits;
    }

    @GetMapping
    @Operation(
            operationId = "getRunLimits",
            summary = "Get the run limits",
            description = "Maximum request rate and duration of one run, and the CPU and memory each of its k6 "
                    + "containers gets. Every signed-in role may read them.")
    @ApiResponse(
            responseCode = "200",
            description = "The limits",
            content = @Content(
                    schema = @Schema(implementation = LimitsResponse.class),
                    examples = @ExampleObject(value = LIMITS_EXAMPLE)))
    LimitsResponse get() {
        return LimitsResponse.of(limits.view());
    }

    @PutMapping
    @PreAuthorize(Role.IS_ADMIN)
    @SecurityRequirement(name = OpenApiConfig.SESSION_SCHEME)
    @Operation(
            operationId = "updateRunLimits",
            summary = "Change the run limits and k6 container resources",
            description = "Applies to runs started afterwards; running runs keep the limits they started with. "
                    + "Every change is written to the audit log. Admins only.",
            requestBody = @io.swagger.v3.oas.annotations.parameters.RequestBody(
                    content = @Content(examples = @ExampleObject(value = """
                            {"maxRps": 500, "maxDurationSec": 900, "k6Cpus": 2.0, "k6MemoryMb": 1024, "warmupSec": 15}"""))))
    @ApiResponse(
            responseCode = "200",
            description = "The new limits",
            content = @Content(
                    schema = @Schema(implementation = LimitsResponse.class),
                    examples = @ExampleObject(value = """
                            {"maxRps": 500, "maxDurationSec": 900, "k6Cpus": 2.0, "k6MemoryMb": 1024, "warmupSec": 15,
                             "updatedAt": "2026-11-29T09:15:00Z", "updatedBy": "admin"}""")))
    @ApiResponse(
            responseCode = "400",
            description = "A value is missing or out of range; `errors` names it",
            content = @Content(
                    mediaType = "application/problem+json",
                    schema = @Schema(implementation = ProblemDetail.class),
                    examples = @ExampleObject(value = VALIDATION_EXAMPLE)))
    @ApiResponse(
            responseCode = "403",
            description = "Not an admin; nothing is changed",
            content = @Content(
                    mediaType = "application/problem+json",
                    schema = @Schema(implementation = ProblemDetail.class),
                    examples = @ExampleObject(value = FORBIDDEN_EXAMPLE)))
    LimitsResponse update(@Valid @RequestBody UpdateLimitsRequest body, @AuthenticationPrincipal AuthenticatedUser user) {
        RunLimits requested =
                new RunLimits(body.maxRps(), body.maxDurationSec(), body.k6Cpus(), body.k6MemoryMb(), body.warmupSec());
        return LimitsResponse.of(limits.update(requested, user.id()));
    }
}
