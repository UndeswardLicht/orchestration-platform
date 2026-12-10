package dev.ltp.control.token;

import dev.ltp.control.config.OpenApiConfig;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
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
import java.util.List;
import org.springframework.http.HttpStatus;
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
import org.springframework.web.bind.annotation.RestController;

/**
 * API tokens for CI pipelines (US-24). DEVELOPERs and ADMINs manage their own tokens, signed in with their
 * password; nobody sees another user's tokens.
 */
@RestController
@SecurityRequirement(name = OpenApiConfig.SESSION_SCHEME)
@RequestMapping("/api/v1/tokens")
@Tag(name = "API tokens", description = "Tokens for scripts and CI pipelines: `Authorization: Bearer ltp_...` instead of a password")
class TokenController {

    static final String ACTIVE_EXAMPLE = """
            {"id": 12, "name": "GitHub Actions: checkout-service", "prefix": "ltp_4fQ9xZ2b", "status": "ACTIVE",
             "createdAt": "2026-12-10T09:00:00Z", "expiresAt": "2027-03-10T09:00:00Z",
             "lastUsedAt": "2026-12-10T09:42:00Z", "revokedAt": null}""";

    static final String REVOKED_EXAMPLE = """
            {"id": 9, "name": "old laptop script", "prefix": "ltp_Tk2m8QvA", "status": "REVOKED",
             "createdAt": "2026-11-20T15:00:00Z", "expiresAt": null,
             "lastUsedAt": "2026-12-01T08:10:00Z", "revokedAt": "2026-12-09T17:30:00Z"}""";

    static final String EXPIRED_EXAMPLE = """
            {"id": 5, "name": "nightly smoke", "prefix": "ltp_0aB3cD4e", "status": "EXPIRED",
             "createdAt": "2026-09-01T06:00:00Z", "expiresAt": "2026-10-01T06:00:00Z",
             "lastUsedAt": "2026-09-30T06:00:00Z", "revokedAt": null}""";

    static final String CREATED_EXAMPLE = """
            {"value": "ltp_4fQ9xZ2bK7mN1pR8sT3vW6yA0cE5gH2jL9nQ4rU7wXz",
             "token": {"id": 12, "name": "GitHub Actions: checkout-service", "prefix": "ltp_4fQ9xZ2b", "status": "ACTIVE",
                       "createdAt": "2026-12-10T09:00:00Z", "expiresAt": "2027-03-10T09:00:00Z",
                       "lastUsedAt": null, "revokedAt": null}}""";

    static final String VALIDATION_EXAMPLE = """
            {"type": "about:blank", "title": "Bad Request", "status": 400, "detail": "Validation failed",
             "instance": "/api/v1/tokens", "correlationId": "4f6c1b2e-0d1a-4c9e-9a51-2f0e3c7d8b61",
             "errors": [{"field": "name", "message": "must not be blank"}]}""";

    static final String FORBIDDEN_ROLE_EXAMPLE = """
            {"type": "about:blank", "title": "Forbidden", "status": 403,
             "detail": "Your role does not allow this action.", "instance": "/api/v1/tokens",
             "correlationId": "4f6c1b2e-0d1a-4c9e-9a51-2f0e3c7d8b61"}""";

    static final String FORBIDDEN_TOKEN_EXAMPLE = """
            {"type": "about:blank", "title": "Forbidden", "status": 403,
             "detail": "API tokens cannot create API tokens. Sign in with your password.", "instance": "/api/v1/tokens",
             "correlationId": "4f6c1b2e-0d1a-4c9e-9a51-2f0e3c7d8b61"}""";

    static final String NOT_FOUND_EXAMPLE = """
            {"type": "about:blank", "title": "Not Found", "status": 404,
             "detail": "No API token of yours with id 12", "instance": "/api/v1/tokens/12",
             "correlationId": "4f6c1b2e-0d1a-4c9e-9a51-2f0e3c7d8b61"}""";

    @Schema(description = "A new API token")
    record CreateTokenRequest(
            @Schema(
                            example = "GitHub Actions: checkout-service",
                            description = "What the token is for, so you recognise it in the list; 1–100 characters")
                    @NotBlank
                    @Size(max = ApiToken.MAX_NAME)
                    String name,
            @Schema(
                            example = "DAYS_90",
                            defaultValue = "DAYS_90",
                            nullable = true,
                            description = "How long it works: 30, 90 or 365 days, or NEVER (until revoked). DAYS_90 when left out")
                    TokenExpiry expiry) {}

    private final TokenService tokenService;

    TokenController(TokenService tokenService) {
        this.tokenService = tokenService;
    }

    @GetMapping
    @PreAuthorize(Role.IS_DEVELOPER)
    @Operation(
            operationId = "listTokens",
            summary = "List your API tokens",
            description = "Your tokens, newest first, including expired and revoked ones; never the tokens themselves. "
                    + "Needs the DEVELOPER or ADMIN role and a password sign-in (not an API token).")
    @ApiResponse(
            responseCode = "200",
            description = "Your tokens",
            content = @Content(
                    array = @ArraySchema(schema = @Schema(implementation = TokenView.class)),
                    examples = {
                        @ExampleObject(name = "active, expired and revoked", value = "[" + ACTIVE_EXAMPLE + ", " + EXPIRED_EXAMPLE + ", " + REVOKED_EXAMPLE + "]"),
                        @ExampleObject(name = "none yet", value = "[]")
                    }))
    @ApiResponse(
            responseCode = "403",
            description = "Viewers have no tokens; an API token cannot list tokens",
            content = @Content(
                    mediaType = "application/problem+json",
                    schema = @Schema(implementation = ProblemDetail.class),
                    examples = {
                        @ExampleObject(name = "viewer", value = FORBIDDEN_ROLE_EXAMPLE),
                        @ExampleObject(
                                name = "called with a token",
                                value = """
                                        {"type": "about:blank", "title": "Forbidden", "status": 403,
                                         "detail": "API tokens cannot list API tokens. Sign in with your password.",
                                         "instance": "/api/v1/tokens", "correlationId": "4f6c1b2e-0d1a-4c9e-9a51-2f0e3c7d8b61"}""")
                    }))
    List<TokenView> list(@AuthenticationPrincipal AuthenticatedUser user) {
        return tokenService.list(user);
    }

    @PostMapping
    @PreAuthorize(Role.IS_DEVELOPER)
    @Operation(
            operationId = "createToken",
            summary = "Create an API token",
            description = "Creates a token for scripts and CI. The answer's `value` is the token: copy it now, it is "
                    + "stored only as a hash and never shown again. Send it as `Authorization: Bearer <value>`. The token "
                    + "acts as you with DEVELOPER rights at most (no user management, limits or audit log), and stops "
                    + "working when you revoke it, when it expires, or when your role becomes VIEWER. Needs the DEVELOPER "
                    + "or ADMIN role and a password sign-in.",
            requestBody = @io.swagger.v3.oas.annotations.parameters.RequestBody(
                    content = @Content(
                            examples = {
                                @ExampleObject(name = "90 days", value = "{\"name\": \"GitHub Actions: checkout-service\", \"expiry\": \"DAYS_90\"}"),
                                @ExampleObject(name = "never expires", value = "{\"name\": \"nightly smoke\", \"expiry\": \"NEVER\"}")
                            })))
    @ApiResponse(
            responseCode = "201",
            description = "Created; copy `value` now",
            content = @Content(
                    schema = @Schema(implementation = CreatedToken.class),
                    examples = @ExampleObject(value = CREATED_EXAMPLE)))
    @ApiResponse(
            responseCode = "400",
            description = "Blank or too long name, or an unknown expiry; `errors` names the field",
            content = @Content(
                    mediaType = "application/problem+json",
                    schema = @Schema(implementation = ProblemDetail.class),
                    examples = @ExampleObject(value = VALIDATION_EXAMPLE)))
    @ApiResponse(
            responseCode = "403",
            description = "Viewers cannot create tokens; an API token cannot create tokens",
            content = @Content(
                    mediaType = "application/problem+json",
                    schema = @Schema(implementation = ProblemDetail.class),
                    examples = {
                        @ExampleObject(name = "viewer", value = FORBIDDEN_ROLE_EXAMPLE),
                        @ExampleObject(name = "called with a token", value = FORBIDDEN_TOKEN_EXAMPLE)
                    }))
    ResponseEntity<CreatedToken> create(
            @Valid @RequestBody CreateTokenRequest body, @AuthenticationPrincipal AuthenticatedUser user) {
        CreatedToken created = tokenService.create(body.name(), body.expiry(), user);
        return ResponseEntity.status(HttpStatus.CREATED).body(created);
    }

    @DeleteMapping("/{id}")
    @PreAuthorize(Role.IS_DEVELOPER)
    @Operation(
            operationId = "revokeToken",
            summary = "Revoke an API token",
            description = "The next call with this token gets 401. The token stays in your list as REVOKED; revoking it "
                    + "again changes nothing. Only your own tokens; needs a password sign-in.")
    @ApiResponse(responseCode = "204", description = "Revoked (or it already was)")
    @ApiResponse(
            responseCode = "403",
            description = "Viewers have no tokens; an API token cannot revoke tokens",
            content = @Content(
                    mediaType = "application/problem+json",
                    schema = @Schema(implementation = ProblemDetail.class),
                    examples = {
                        @ExampleObject(name = "viewer", value = """
                                {"type": "about:blank", "title": "Forbidden", "status": 403,
                                 "detail": "Your role does not allow this action.", "instance": "/api/v1/tokens/12",
                                 "correlationId": "4f6c1b2e-0d1a-4c9e-9a51-2f0e3c7d8b61"}"""),
                        @ExampleObject(name = "called with a token", value = """
                                {"type": "about:blank", "title": "Forbidden", "status": 403,
                                 "detail": "API tokens cannot revoke API tokens. Sign in with your password.",
                                 "instance": "/api/v1/tokens/12", "correlationId": "4f6c1b2e-0d1a-4c9e-9a51-2f0e3c7d8b61"}""")
                    }))
    @ApiResponse(
            responseCode = "404",
            description = "No token of yours with this id (another user's token is not found either)",
            content = @Content(
                    mediaType = "application/problem+json",
                    schema = @Schema(implementation = ProblemDetail.class),
                    examples = @ExampleObject(value = NOT_FOUND_EXAMPLE)))
    ResponseEntity<Void> revoke(
            @Parameter(description = "Token id", example = "12") @PathVariable long id,
            @AuthenticationPrincipal AuthenticatedUser user) {
        tokenService.revoke(id, user);
        return ResponseEntity.noContent().build();
    }
}
