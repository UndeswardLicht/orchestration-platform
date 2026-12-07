package dev.ltp.demo.verification;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.ExampleObject;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RestController;

/**
 * The ownership file (US-21): {@code GET /.well-known/ltp-verification/<token>} answers the token if it was
 * published, else 404. Public, like the file on any real web site; no simulated latency.
 */
@RestController
@Tag(name = "Verification", description = "Ownership file the load-testing platform checks (US-21)")
class VerificationController {

    static final String PATH = "/.well-known/ltp-verification/";

    private final VerificationTokens tokens;

    VerificationController(VerificationTokens tokens) {
        this.tokens = tokens;
    }

    @GetMapping(value = PATH + "{token}", produces = MediaType.TEXT_PLAIN_VALUE)
    @Operation(
            summary = "Verification file",
            description = "The token as plain text if it was published with POST /admin/verification-tokens. Also served on "
                    + "the verification port (80), which serves nothing else.")
    @ApiResponse(
            responseCode = "200",
            description = "Published",
            content = @Content(
                    mediaType = MediaType.TEXT_PLAIN_VALUE,
                    examples = @ExampleObject(value = "Hk3n0x8VtqgJ2W1bYc9sR4uZ7eQaLmPdFfE6iOw5TyU")))
    @ApiResponse(responseCode = "404", description = "Not published")
    ResponseEntity<String> file(
            @Parameter(example = "Hk3n0x8VtqgJ2W1bYc9sR4uZ7eQaLmPdFfE6iOw5TyU") @PathVariable String token) {
        return tokens.isPublished(token) ? ResponseEntity.ok(token) : ResponseEntity.notFound().build();
    }
}
