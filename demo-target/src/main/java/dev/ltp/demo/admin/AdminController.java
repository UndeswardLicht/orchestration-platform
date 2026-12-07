package dev.ltp.demo.admin;

import dev.ltp.demo.simulation.DemoTargetProperties;
import dev.ltp.demo.simulation.Knobs;
import dev.ltp.demo.verification.VerificationTokens;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.ExampleObject;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.List;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

/**
 * Changes the behaviour of the Demo Target while it runs (T-04): inject a regression (KPI-1: "+X %
 * latency"), errors, or go back to the configured values; and publish the ownership token the load-testing
 * platform issued for this host (US-21). Every call needs the admin token; without a
 * configured token the admin endpoints are switched off, so nobody can change an experiment unseen.
 */
@RestController
@RequestMapping("/admin")
@Tag(name = "Admin", description = "Change response times and errors while the target runs. Needs X-Admin-Token.")
@SecurityRequirement(name = AdminController.ADMIN_TOKEN_SCHEME)
class AdminController {

    static final String ADMIN_TOKEN_HEADER = "X-Admin-Token";
    static final String ADMIN_TOKEN_SCHEME = "adminToken";

    private static final String SETTINGS_EXAMPLE = """
            {"latencyFactor": 1.2, "errorRate": 0.0,
             "endpoints": {
               "root": {"base": {"medianMs": 15, "sigma": 0.3}, "tailProbability": 0.01},
               "products": {"base": {"medianMs": 40, "sigma": 0.35}, "tailProbability": 0.02},
               "product": {"base": {"medianMs": 30, "sigma": 0.35}, "tailProbability": 0.02},
               "checkout": {"base": {"medianMs": 120, "sigma": 0.4}, "tailProbability": 0.05}},
             "tail": {"latency": {"medianMs": 300, "sigma": 0.3}}}""";

    private static final String UNAUTHORIZED_EXAMPLE = """
            {"type": "about:blank", "title": "Unauthorized", "status": 401,
             "detail": "Missing or wrong X-Admin-Token header", "instance": "/admin/latency"}""";

    @Schema(description = "Current settings: the two values that can be changed, and the configured response-time profiles")
    record Settings(
            @Schema(example = "1.2", description = "Every response time is multiplied by this") double latencyFactor,
            @Schema(example = "0.0", description = "Share of requests that answer 500") double errorRate,
            DemoTargetProperties.Endpoints endpoints,
            DemoTargetProperties.Tail tail) {}

    private final Knobs knobs;
    private final DemoTargetProperties properties;
    private final VerificationTokens verificationTokens;

    AdminController(Knobs knobs, DemoTargetProperties properties, VerificationTokens verificationTokens) {
        this.knobs = knobs;
        this.properties = properties;
        this.verificationTokens = verificationTokens;
    }

    @GetMapping("/settings")
    @Operation(summary = "Show the settings")
    @ApiResponse(responseCode = "200", description = "Current settings", content = @Content(
            schema = @Schema(implementation = Settings.class), examples = @ExampleObject(value = SETTINGS_EXAMPLE)))
    @ApiResponse(responseCode = "401", description = "Missing or wrong token", content = @Content(
            schema = @Schema(implementation = ProblemDetail.class), examples = @ExampleObject(value = UNAUTHORIZED_EXAMPLE)))
    @ApiResponse(responseCode = "403", description = "Admin endpoints are switched off (no DEMO_ADMIN_TOKEN)")
    Settings settings(@Parameter(hidden = true) @RequestHeader(name = ADMIN_TOKEN_HEADER, required = false) String token) {
        authorize(token);
        return settings(knobs.current());
    }

    @PostMapping("/latency")
    @Operation(
            summary = "Inject a latency regression",
            description = "Multiplies every response time by `factor`: 1.2 means +20 % on the median, p95 and p99. "
                    + "1 is normal. Applies to the next requests at once.")
    @ApiResponse(responseCode = "200", description = "New settings", content = @Content(
            schema = @Schema(implementation = Settings.class), examples = @ExampleObject(value = SETTINGS_EXAMPLE)))
    @ApiResponse(responseCode = "400", description = "Factor outside 0.1–10", content = @Content(
            schema = @Schema(implementation = ProblemDetail.class), examples = @ExampleObject(value = """
                    {"type": "about:blank", "title": "Bad Request", "status": 400,
                     "detail": "factor: must be between 0.1 and 10", "instance": "/admin/latency"}""")))
    @ApiResponse(responseCode = "401", description = "Missing or wrong token", content = @Content(
            schema = @Schema(implementation = ProblemDetail.class), examples = @ExampleObject(value = UNAUTHORIZED_EXAMPLE)))
    @ApiResponse(responseCode = "403", description = "Admin endpoints are switched off (no DEMO_ADMIN_TOKEN)")
    Settings latency(
            @Parameter(hidden = true) @RequestHeader(name = ADMIN_TOKEN_HEADER, required = false) String token,
            @Parameter(example = "1.2", description = "0.1 to 10")
                    @RequestParam
                    @DecimalMin(value = Knobs.MIN_FACTOR, message = "must be between 0.1 and 10")
                    @DecimalMax(value = Knobs.MAX_FACTOR, message = "must be between 0.1 and 10")
                    double factor) {
        authorize(token);
        return settings(knobs.setLatencyFactor(factor));
    }

    @PostMapping("/errors")
    @Operation(summary = "Set the error rate", description = "Share of requests that answer 500 after their response time, 0 to 1.")
    @ApiResponse(responseCode = "200", description = "New settings", content = @Content(
            schema = @Schema(implementation = Settings.class), examples = @ExampleObject(value = SETTINGS_EXAMPLE)))
    @ApiResponse(responseCode = "400", description = "Rate outside 0–1", content = @Content(
            schema = @Schema(implementation = ProblemDetail.class), examples = @ExampleObject(value = """
                    {"type": "about:blank", "title": "Bad Request", "status": 400,
                     "detail": "rate: must be between 0 and 1", "instance": "/admin/errors"}""")))
    @ApiResponse(responseCode = "401", description = "Missing or wrong token", content = @Content(
            schema = @Schema(implementation = ProblemDetail.class), examples = @ExampleObject(value = UNAUTHORIZED_EXAMPLE)))
    @ApiResponse(responseCode = "403", description = "Admin endpoints are switched off (no DEMO_ADMIN_TOKEN)")
    Settings errors(
            @Parameter(hidden = true) @RequestHeader(name = ADMIN_TOKEN_HEADER, required = false) String token,
            @Parameter(example = "0.05", description = "0 to 1")
                    @RequestParam
                    @DecimalMin(value = "0", message = "must be between 0 and 1")
                    @DecimalMax(value = "1", message = "must be between 0 and 1")
                    double rate) {
        authorize(token);
        return settings(knobs.setErrorRate(rate));
    }

    @PostMapping("/reset")
    @Operation(summary = "Back to the configured values", description = "Latency factor and error rate as configured at start.")
    @ApiResponse(responseCode = "200", description = "Settings after the reset", content = @Content(
            schema = @Schema(implementation = Settings.class), examples = @ExampleObject(value = SETTINGS_EXAMPLE)))
    @ApiResponse(responseCode = "401", description = "Missing or wrong token", content = @Content(
            schema = @Schema(implementation = ProblemDetail.class), examples = @ExampleObject(value = UNAUTHORIZED_EXAMPLE)))
    @ApiResponse(responseCode = "403", description = "Admin endpoints are switched off (no DEMO_ADMIN_TOKEN)")
    Settings reset(@Parameter(hidden = true) @RequestHeader(name = ADMIN_TOKEN_HEADER, required = false) String token) {
        authorize(token);
        return settings(knobs.reset());
    }

    @PostMapping("/verification-tokens")
    @Operation(
            summary = "Publish a verification token",
            description = "Serves `/.well-known/ltp-verification/<token>` with the token as content, on the verification "
                    + "port (80) and the main port, so the load-testing platform can verify this host (US-21). Up to 16 "
                    + "tokens; kept until the restart.")
    @ApiResponse(responseCode = "200", description = "The published tokens, newest last", content = @Content(
            examples = @ExampleObject(value = "[\"Hk3n0x8VtqgJ2W1bYc9sR4uZ7eQaLmPdFfE6iOw5TyU\"]")))
    @ApiResponse(responseCode = "400", description = "Not a platform token (43 base64url characters)", content = @Content(
            schema = @Schema(implementation = ProblemDetail.class), examples = @ExampleObject(value = """
                    {"type": "about:blank", "title": "Bad Request", "status": 400,
                     "detail": "token must be 43 base64url characters", "instance": "/admin/verification-tokens"}""")))
    @ApiResponse(responseCode = "401", description = "Missing or wrong token", content = @Content(
            schema = @Schema(implementation = ProblemDetail.class), examples = @ExampleObject(value = UNAUTHORIZED_EXAMPLE)))
    @ApiResponse(responseCode = "403", description = "Admin endpoints are switched off (no DEMO_ADMIN_TOKEN)")
    List<String> publishVerificationToken(
            @Parameter(hidden = true) @RequestHeader(name = ADMIN_TOKEN_HEADER, required = false) String token,
            @Parameter(example = "Hk3n0x8VtqgJ2W1bYc9sR4uZ7eQaLmPdFfE6iOw5TyU", description = "The token the platform issued")
                    @RequestParam("token")
                    String verificationToken) {
        authorize(token);
        if (!VerificationTokens.isWellFormed(verificationToken)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "token must be 43 base64url characters");
        }
        verificationTokens.publish(verificationToken);
        return verificationTokens.all();
    }

    @DeleteMapping("/verification-tokens")
    @Operation(summary = "Withdraw all verification tokens", description = "A later check by the platform then fails.")
    @ApiResponse(responseCode = "200", description = "Withdrawn: no token is published", content = @Content(
            examples = @ExampleObject(value = "[]")))
    @ApiResponse(responseCode = "401", description = "Missing or wrong token", content = @Content(
            schema = @Schema(implementation = ProblemDetail.class), examples = @ExampleObject(value = UNAUTHORIZED_EXAMPLE)))
    @ApiResponse(responseCode = "403", description = "Admin endpoints are switched off (no DEMO_ADMIN_TOKEN)")
    List<String> withdrawVerificationTokens(
            @Parameter(hidden = true) @RequestHeader(name = ADMIN_TOKEN_HEADER, required = false) String token) {
        authorize(token);
        verificationTokens.clear();
        return verificationTokens.all();
    }

    private Settings settings(Knobs.Values values) {
        return new Settings(values.latencyFactor(), values.errorRate(), properties.endpoints(), properties.tail());
    }

    private void authorize(String token) {
        if (properties.adminToken().isEmpty()) {
            throw new ResponseStatusException(
                    HttpStatus.FORBIDDEN, "Admin endpoints are switched off: set DEMO_ADMIN_TOKEN to use them");
        }
        if (token == null || !MessageDigest.isEqual(sha256(token), sha256(properties.adminToken()))) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Missing or wrong " + ADMIN_TOKEN_HEADER + " header");
        }
    }

    /** Hashing first makes the comparison constant-time also for tokens of different length. */
    private static byte[] sha256(String value) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 is part of every JDK", e);
        }
    }
}
