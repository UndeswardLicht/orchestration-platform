package dev.ltp.control.target;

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
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import java.net.URI;
import java.util.List;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * Targets: hosts whose owner proved control of them (US-21). A run may load a host only once it is a
 * verified target. Everyone signed in may read the list; DEVELOPERs and ADMINs add hosts; only the creator
 * of a target and admins verify or delete it (decision D12).
 */
@RestController
@RequestMapping("/api/v1/targets")
@Tag(name = "Targets", description = "Hosts whose ownership was proven; runs may target only these")
class TargetController {

    private static final String PENDING_EXAMPLE = """
            {"id": 7, "host": "api.example.com", "status": "PENDING", "createdBy": "dana",
             "createdAt": "2026-12-06T09:00:00Z", "verifiedAt": null, "verifiedBy": null, "lastCheckAt": null,
             "lastError": null, "canManage": true,
             "proof": {"token": "Hk3n0x8VtqgJ2W1bYc9sR4uZ7eQaLmPdFfE6iOw5TyU", "filePath": "/.well-known/ltp-verification/Hk3n0x8VtqgJ2W1bYc9sR4uZ7eQaLmPdFfE6iOw5TyU",
                       "dnsName": "_ltp-challenge.api.example.com", "dnsValue": "ltp-verify=Hk3n0x8VtqgJ2W1bYc9sR4uZ7eQaLmPdFfE6iOw5TyU"}}""";

    private static final String VERIFIED_EXAMPLE = """
            {"id": 7, "host": "api.example.com", "status": "VERIFIED", "createdBy": "dana",
             "createdAt": "2026-12-06T09:00:00Z", "verifiedAt": "2026-12-06T09:04:12Z", "verifiedBy": "HTTP",
             "lastCheckAt": "2026-12-06T09:04:12Z", "lastError": null, "canManage": true,
             "proof": {"token": "Hk3n0x8VtqgJ2W1bYc9sR4uZ7eQaLmPdFfE6iOw5TyU", "filePath": "/.well-known/ltp-verification/Hk3n0x8VtqgJ2W1bYc9sR4uZ7eQaLmPdFfE6iOw5TyU",
                       "dnsName": "_ltp-challenge.api.example.com", "dnsValue": "ltp-verify=Hk3n0x8VtqgJ2W1bYc9sR4uZ7eQaLmPdFfE6iOw5TyU"}}""";

    private static final String FAILED_EXAMPLE = """
            {"id": 7, "host": "api.example.com", "status": "FAILED", "createdBy": "dana",
             "createdAt": "2026-12-06T09:00:00Z", "verifiedAt": null, "verifiedBy": null,
             "lastCheckAt": "2026-12-06T09:02:40Z",
             "lastError": "HTTPS: connection refused or unreachable; HTTP: the file does not contain this target's token; DNS: no TXT record at _ltp-challenge.api.example.com",
             "canManage": true,
             "proof": {"token": "Hk3n0x8VtqgJ2W1bYc9sR4uZ7eQaLmPdFfE6iOw5TyU", "filePath": "/.well-known/ltp-verification/Hk3n0x8VtqgJ2W1bYc9sR4uZ7eQaLmPdFfE6iOw5TyU",
                       "dnsName": "_ltp-challenge.api.example.com", "dnsValue": "ltp-verify=Hk3n0x8VtqgJ2W1bYc9sR4uZ7eQaLmPdFfE6iOw5TyU"}}""";

    private static final String VIEWER_EXAMPLE = """
            {"id": 7, "host": "api.example.com", "status": "VERIFIED", "createdBy": "d***",
             "createdAt": "2026-12-06T09:00:00Z", "verifiedAt": "2026-12-06T09:04:12Z", "verifiedBy": "HTTP",
             "lastCheckAt": "2026-12-06T09:04:12Z", "lastError": null, "canManage": false, "proof": null}""";

    private static final String VALIDATION_EXAMPLE = """
            {"type": "about:blank", "title": "Bad Request", "status": 400, "detail": "Validation failed",
             "instance": "/api/v1/targets", "correlationId": "4f6c1b2e-0d1a-4c9e-9a51-2f0e3c7d8b61",
             "errors": [{"field": "host", "message": "must be a host name or IPv4 address without port; IPv6 addresses are not supported"}]}""";

    private static final String FORBIDDEN_EXAMPLE = """
            {"type": "about:blank", "title": "Forbidden", "status": 403,
             "detail": "Only the user who added host 'api.example.com', or an administrator, may verify it.",
             "instance": "/api/v1/targets/7/verify", "correlationId": "4f6c1b2e-0d1a-4c9e-9a51-2f0e3c7d8b61"}""";

    private static final String CONFLICT_EXAMPLE = """
            {"type": "about:blank", "title": "Conflict", "status": 409,
             "detail": "Host 'api.example.com' is already added (target 7). Verify it there, or ask the user who added it or an administrator.",
             "instance": "/api/v1/targets", "correlationId": "4f6c1b2e-0d1a-4c9e-9a51-2f0e3c7d8b61"}""";

    private static final String NOT_FOUND_EXAMPLE = """
            {"type": "about:blank", "title": "Not Found", "status": 404,
             "detail": "No target with id 7", "instance": "/api/v1/targets/7",
             "correlationId": "4f6c1b2e-0d1a-4c9e-9a51-2f0e3c7d8b61"}""";

    @Schema(description = "A host to prove ownership of")
    record CreateTargetRequest(
            @Schema(
                            example = "api.example.com",
                            description = "Host name or IPv4 address. A URL is accepted; only its host is kept. "
                                    + "Exact host: a sub-domain needs a target of its own; the port does not matter.")
                    @NotBlank
                    @Size(max = 2048)
                    String host) {}

    private final TargetService targetService;

    TargetController(TargetService targetService) {
        this.targetService = targetService;
    }

    @GetMapping
    @Operation(
            operationId = "listTargets",
            summary = "List targets",
            description = "Live (not deleted) targets ordered by host. Token and instructions only for targets you may "
                    + "verify; for viewers the creator's login is masked.")
    @ApiResponse(
            responseCode = "200",
            description = "Targets",
            content = @Content(
                    array = @ArraySchema(schema = @Schema(implementation = TargetView.class)),
                    examples = {
                        @ExampleObject(name = "creator", value = "[" + VERIFIED_EXAMPLE + "]"),
                        @ExampleObject(name = "viewer", value = "[" + VIEWER_EXAMPLE + "]")
                    }))
    List<TargetView> list(@AuthenticationPrincipal AuthenticatedUser user) {
        return targetService.list(user);
    }

    @PostMapping
    @PreAuthorize(Role.IS_DEVELOPER)
    @Operation(
            operationId = "createTarget",
            summary = "Add a target",
            description = "Issues a random token for the host. Publish it as the file `filePath` on the host (HTTPS on "
                    + "port 443 or HTTP on port 80, content = the token) or as the TXT record `dnsName` = `dnsValue`, "
                    + "then call verify. Needs the DEVELOPER or ADMIN role.",
            requestBody = @io.swagger.v3.oas.annotations.parameters.RequestBody(
                    content = @Content(examples = @ExampleObject(name = "api", value = "{\"host\": \"api.example.com\"}"))))
    @ApiResponse(
            responseCode = "201",
            description = "Added; not verified yet",
            content = @Content(
                    schema = @Schema(implementation = TargetView.class),
                    examples = @ExampleObject(value = PENDING_EXAMPLE)))
    @ApiResponse(
            responseCode = "400",
            description = "Not a host name or IPv4 address; `errors` names the field",
            content = @Content(
                    mediaType = "application/problem+json",
                    schema = @Schema(implementation = ProblemDetail.class),
                    examples = @ExampleObject(value = VALIDATION_EXAMPLE)))
    @ApiResponse(
            responseCode = "403",
            description = "Viewers cannot add targets",
            content = @Content(
                    mediaType = "application/problem+json",
                    schema = @Schema(implementation = ProblemDetail.class),
                    examples = @ExampleObject(value = """
                            {"type": "about:blank", "title": "Forbidden", "status": 403,
                             "detail": "Your role does not allow this action.", "instance": "/api/v1/targets",
                             "correlationId": "4f6c1b2e-0d1a-4c9e-9a51-2f0e3c7d8b61"}""")))
    @ApiResponse(
            responseCode = "409",
            description = "The host already has a target",
            content = @Content(
                    mediaType = "application/problem+json",
                    schema = @Schema(implementation = ProblemDetail.class),
                    examples = @ExampleObject(value = CONFLICT_EXAMPLE)))
    ResponseEntity<TargetView> create(
            @Valid @RequestBody CreateTargetRequest body, @AuthenticationPrincipal AuthenticatedUser user) {
        TargetView created = targetService.create(body.host(), user);
        return ResponseEntity.created(URI.create("/api/v1/targets/" + created.id())).body(created);
    }

    @GetMapping("/{id}")
    @Operation(
            operationId = "getTarget",
            summary = "Get a target",
            description = "One target with its verification state. Visible to every signed-in user; the proof "
                    + "(token and where to publish it) only to its creator and admins.")
    @ApiResponse(
            responseCode = "200",
            description = "The target",
            content = @Content(
                    schema = @Schema(implementation = TargetView.class),
                    examples = @ExampleObject(value = VERIFIED_EXAMPLE)))
    @ApiResponse(
            responseCode = "404",
            description = "No such target, or it was deleted",
            content = @Content(
                    mediaType = "application/problem+json",
                    schema = @Schema(implementation = ProblemDetail.class),
                    examples = @ExampleObject(value = NOT_FOUND_EXAMPLE)))
    TargetView get(
            @Parameter(description = "Target id", example = "7") @PathVariable long id,
            @AuthenticationPrincipal AuthenticatedUser user) {
        return targetService.get(id, user);
    }

    @PostMapping("/{id}/verify")
    @PreAuthorize(Role.IS_DEVELOPER)
    @Operation(
            operationId = "verifyTarget",
            summary = "Check the token now",
            description = "Looks for the token: the file over HTTPS (443), then HTTP (80), then the DNS TXT record, or "
                    + "only the method given. Redirects are not followed; each try has 5 s. The first success verifies "
                    + "the target for good; a failure is stored in `lastError` (a verified target stays verified). "
                    + "Answers 200 with the target either way: look at `status`. Only the target's creator or an admin.")
    @ApiResponse(
            responseCode = "200",
            description = "Checked; `status` says whether it is verified",
            content = @Content(
                    schema = @Schema(implementation = TargetView.class),
                    examples = {
                        @ExampleObject(name = "verified", value = VERIFIED_EXAMPLE),
                        @ExampleObject(name = "token not found", value = FAILED_EXAMPLE)
                    }))
    @ApiResponse(
            responseCode = "403",
            description = "Not the target's creator or an admin",
            content = @Content(
                    mediaType = "application/problem+json",
                    schema = @Schema(implementation = ProblemDetail.class),
                    examples = @ExampleObject(value = FORBIDDEN_EXAMPLE)))
    @ApiResponse(
            responseCode = "404",
            description = "No such target, or it was deleted",
            content = @Content(
                    mediaType = "application/problem+json",
                    schema = @Schema(implementation = ProblemDetail.class),
                    examples = @ExampleObject(value = NOT_FOUND_EXAMPLE)))
    TargetView verify(
            @Parameter(description = "Target id", example = "7") @PathVariable long id,
            @Parameter(description = "Only this method; both when left out", example = "HTTP") @RequestParam(required = false)
                    VerificationMethod method,
            @AuthenticationPrincipal AuthenticatedUser user) {
        return targetService.verify(id, method, user);
    }

    @DeleteMapping("/{id}")
    @PreAuthorize(Role.IS_DEVELOPER)
    @Operation(
            operationId = "deleteTarget",
            summary = "Delete a target",
            description = "Runs can no longer target the host. Runs that are QUEUED or RUNNING against it, whoever "
                    + "started them, are cancelled at once: k6 stops within about 10 s, and their details say "
                    + "`cancelledWithTarget`. Ended runs keep their results and reference. Adding the host again "
                    + "issues a new token. Only the target's creator or an admin.")
    @ApiResponse(responseCode = "204", description = "Deleted; its active runs are CANCELLING")
    @ApiResponse(
            responseCode = "403",
            description = "Not the target's creator or an admin",
            content = @Content(
                    mediaType = "application/problem+json",
                    schema = @Schema(implementation = ProblemDetail.class),
                    examples = @ExampleObject(value = """
                            {"type": "about:blank", "title": "Forbidden", "status": 403,
                             "detail": "Only the user who added host 'api.example.com', or an administrator, may delete it.",
                             "instance": "/api/v1/targets/7",
                             "correlationId": "4f6c1b2e-0d1a-4c9e-9a51-2f0e3c7d8b61"}""")))
    @ApiResponse(
            responseCode = "404",
            description = "No such target, or it was deleted",
            content = @Content(
                    mediaType = "application/problem+json",
                    schema = @Schema(implementation = ProblemDetail.class),
                    examples = @ExampleObject(value = NOT_FOUND_EXAMPLE)))
    ResponseEntity<Void> delete(
            @Parameter(description = "Target id", example = "7") @PathVariable long id,
            @AuthenticationPrincipal AuthenticatedUser user) {
        targetService.delete(id, user);
        return ResponseEntity.noContent().build();
    }
}
