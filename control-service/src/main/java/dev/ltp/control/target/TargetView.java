package dev.ltp.control.target;

import dev.ltp.control.auth.AuthenticatedUser;
import dev.ltp.control.auth.LoginMasking;
import dev.ltp.control.auth.Role;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.media.Schema.RequiredMode;
import java.time.Instant;

/**
 * A target as the API shows it to one user (US-21). The token and the instructions ({@link Proof}) are shown
 * only to whoever may verify the target (its creator and admins); a VIEWER sees the creator's login masked,
 * like everywhere else.
 */
@Schema(description = "A host whose owner proves control of it; runs may target it once it is VERIFIED")
public record TargetView(
        @Schema(description = "Id of the target", example = "7", requiredMode = RequiredMode.REQUIRED) long id,
        @Schema(
                        example = "api.example.com",
                        requiredMode = RequiredMode.REQUIRED,
                        description = "Exact host; a sub-domain is another target, the port does not matter")
                String host,
        @Schema(
                        requiredMode = RequiredMode.REQUIRED,
                        description = "PENDING: never checked; FAILED: checked, token not found; VERIFIED: runs allowed (never expires)")
                Status status,
        @Schema(example = "dana", requiredMode = RequiredMode.REQUIRED, description = "Who added it (masked for viewers)") String createdBy,
        @Schema(description = "When it was added", requiredMode = RequiredMode.REQUIRED) Instant createdAt,
        @Schema(description = "When it was verified; null until then", nullable = true) Instant verifiedAt,
        @Schema(nullable = true, description = "How it was verified") VerificationMethod verifiedBy,
        @Schema(description = "When it was last checked; null if never", nullable = true) Instant lastCheckAt,
        @Schema(
                        nullable = true,
                        example = "HTTPS: connection refused or unreachable; HTTP: status 404; DNS: no TXT record at _ltp-challenge.api.example.com",
                        description = "Why the latest check failed; a verified target stays verified")
                String lastError,
        @Schema(requiredMode = RequiredMode.REQUIRED, description = "Whether you may verify and delete it (its creator or an admin)")
                boolean canManage,
        @Schema(nullable = true, description = "The token and where to publish it; only if you may verify it")
                Proof proof) {

    public enum Status {
        PENDING,
        FAILED,
        VERIFIED
    }

    @Schema(description = "Publish one of the two; the token is fixed for this target")
    public record Proof(
            @Schema(description = "Random token that proves control of the host", example = "Hk3n0x8VtqgJ2W1bYc9sR4uZ7eQaLmPdFfE6iOw5TyU", requiredMode = RequiredMode.REQUIRED) String token,
            @Schema(
                            example = "/.well-known/ltp-verification/Hk3n0x8VtqgJ2W1bYc9sR4uZ7eQaLmPdFfE6iOw5TyU",
                            requiredMode = RequiredMode.REQUIRED,
                            description = "Serve the token as the content of this path on port 443 (HTTPS) or 80 (HTTP); redirects are not followed")
                    String filePath,
            @Schema(example = "_ltp-challenge.api.example.com", requiredMode = RequiredMode.REQUIRED, description = "Or: a TXT record with this name")
                    String dnsName,
            @Schema(
                            example = "ltp-verify=Hk3n0x8VtqgJ2W1bYc9sR4uZ7eQaLmPdFfE6iOw5TyU",
                            requiredMode = RequiredMode.REQUIRED,
                            description = "… and this value")
                    String dnsValue) {}

    static boolean mayManage(Target target, AuthenticatedUser user) {
        return user.role() == Role.ADMIN
                || user.role() == Role.DEVELOPER && target.getCreatedBy().getId() == user.id();
    }

    static TargetView of(Target target, AuthenticatedUser viewer) {
        boolean manage = mayManage(target, viewer);
        Status status = target.isVerified() ? Status.VERIFIED : target.getLastCheckAt() == null ? Status.PENDING : Status.FAILED;
        Proof proof = manage
                ? new Proof(
                        target.getToken(),
                        TargetToken.filePath(target.getToken()),
                        TargetToken.dnsName(target.getHost()),
                        TargetToken.txtValue(target.getToken()))
                : null;
        return new TargetView(
                target.getId(),
                target.getHost(),
                status,
                LoginMasking.shown(target.getCreatedBy().getLogin(), viewer.role()),
                target.getCreatedAt(),
                target.getVerifiedAt(),
                target.getVerifiedByMethod(),
                target.getLastCheckAt(),
                target.getLastError(),
                manage,
                proof);
    }
}
