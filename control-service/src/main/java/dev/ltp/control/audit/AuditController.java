package dev.ltp.control.audit;

import dev.ltp.control.config.OpenApiConfig;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import dev.ltp.control.auth.Role;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.media.ArraySchema;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.ExampleObject;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.tags.Tag;
import java.time.Instant;
import java.util.List;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.ProblemDetail;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** The audit log for admins (NFR-06): who did what, when and from where. Read-only. */
@RestController
@SecurityRequirement(name = OpenApiConfig.SESSION_SCHEME)
@RequestMapping("/api/v1/admin/audit")
@PreAuthorize(Role.IS_ADMIN)
@Tag(name = "Audit log", description = "Run starts and refusals, setting and user changes, failed sign-ins (admins only)")
class AuditController {

    private static final String PAGE_EXAMPLE = """
            {"items": [
              {"id": 812, "at": "2026-12-03T10:15:30.123456Z", "action": "run.refused", "actorKind": "USER",
               "actor": "dana", "ip": "203.0.113.7", "details": {"reason": "max_rps", "requested": 2000, "limit": 1000}},
              {"id": 811, "at": "2026-12-03T10:14:02.5Z", "action": "auth.sign_in_failed", "actorKind": "ANONYMOUS",
               "actor": "dnaa", "ip": "203.0.113.7", "details": {"reason": "bad_credentials"}}],
             "page": 0, "size": 50, "total": 2}""";

    private static final String FORBIDDEN_EXAMPLE = """
            {"type": "about:blank", "title": "Forbidden", "status": 403,
             "detail": "Your role does not allow this action.", "instance": "/api/v1/admin/audit",
             "correlationId": "4f6c1b2e-0d1a-4c9e-9a51-2f0e3c7d8b61"}""";

    private final AuditQuery query;

    AuditController(AuditQuery query) {
        this.query = query;
    }

    @GetMapping
    @Operation(
            operationId = "listAuditEntries",
            summary = "List audit log entries",
            description = "Newest first, optionally filtered by action, login and time. Entries are kept for "
                    + "ltp.audit.retention (90 days by default). Admins only.")
    @ApiResponse(
            responseCode = "200",
            description = "One page of entries",
            content = @Content(
                    schema = @Schema(implementation = AuditPage.class),
                    examples = @ExampleObject(value = PAGE_EXAMPLE)))
    @ApiResponse(
            responseCode = "400",
            description = "page/size out of range, a time that is not ISO-8601, or 'to' not after 'from'",
            content = @Content(
                    mediaType = "application/problem+json",
                    schema = @Schema(implementation = ProblemDetail.class),
                    examples = @ExampleObject(value = """
                            {"type": "about:blank", "title": "Bad Request", "status": 400, "detail": "Validation failed",
                             "instance": "/api/v1/admin/audit",
                             "correlationId": "4f6c1b2e-0d1a-4c9e-9a51-2f0e3c7d8b61", "errors": [{"field": "size", "message": "must be between 1 and 200"}]}""")))
    @ApiResponse(
            responseCode = "403",
            description = "Not an admin",
            content = @Content(
                    mediaType = "application/problem+json",
                    schema = @Schema(implementation = ProblemDetail.class),
                    examples = @ExampleObject(value = FORBIDDEN_EXAMPLE)))
    AuditPage list(
            @Parameter(description = "Only this action", example = "run.refused") @RequestParam(required = false)
                    String action,
            @Parameter(description = "Only this login (exact, ignoring case)", example = "dana")
                    @RequestParam(required = false)
                    String actor,
            @Parameter(description = "Entries at or after this time (ISO-8601)", example = "2026-12-01T00:00:00Z")
                    @RequestParam(required = false)
                    @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME)
                    Instant from,
            @Parameter(description = "Entries before this time (ISO-8601)", example = "2026-12-04T00:00:00Z")
                    @RequestParam(required = false)
                    @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME)
                    Instant to,
            @Parameter(description = "0-based page", example = "0") @RequestParam(defaultValue = "0") int page,
            @Parameter(description = "Entries per page, 1 to 200", example = "50") @RequestParam(defaultValue = "50")
                    int size) {
        return query.list(new AuditQuery.Filter(action, actor, from, to), page, size);
    }

    @GetMapping("/actions")
    @Operation(
            operationId = "listAuditActions",
            summary = "List the actions in the audit log",
            description = "Every action that has at least one entry, alphabetically; for the action filter. Admins only.")
    @ApiResponse(
            responseCode = "200",
            description = "The actions",
            content = @Content(
                    array = @ArraySchema(schema = @Schema(implementation = String.class)),
                    examples = @ExampleObject(value = """
                            ["auth.sign_in_failed", "limits.changed", "run.refused", "run.started", "user.created"]""")))
    @ApiResponse(
            responseCode = "403",
            description = "Not an admin",
            content = @Content(
                    mediaType = "application/problem+json",
                    schema = @Schema(implementation = ProblemDetail.class),
                    examples = @ExampleObject(value = FORBIDDEN_EXAMPLE)))
    List<String> actions() {
        return query.actions();
    }
}
