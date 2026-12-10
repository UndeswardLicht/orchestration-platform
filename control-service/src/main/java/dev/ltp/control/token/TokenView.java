package dev.ltp.control.token;

import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.media.Schema.RequiredMode;
import java.time.Instant;

/** An API token as its owner sees it in the list (US-24): never the token itself, only its prefix. */
@Schema(description = "An API token of yours; the token itself is shown only once, when it is created")
public record TokenView(
        @Schema(description = "Id of the token", example = "12", requiredMode = RequiredMode.REQUIRED) long id,
        @Schema(description = "What the token is for", example = "GitHub Actions: checkout-service", requiredMode = RequiredMode.REQUIRED)
                String name,
        @Schema(
                        description = "`ltp_` and the first 8 characters: how to recognise the token in your CI settings",
                        example = "ltp_4fQ9xZ2b",
                        requiredMode = RequiredMode.REQUIRED)
                String prefix,
        @Schema(
                        requiredMode = RequiredMode.REQUIRED,
                        description = "ACTIVE: signs in; EXPIRED: past `expiresAt`; REVOKED: revoked by you, or when your role became VIEWER")
                TokenStatus status,
        @Schema(description = "When it was created", example = "2026-12-10T09:00:00Z", requiredMode = RequiredMode.REQUIRED)
                Instant createdAt,
        @Schema(description = "When it stops working; null: never", example = "2027-03-10T09:00:00Z", nullable = true)
                Instant expiresAt,
        @Schema(description = "Last call made with it (updated at most once a minute); null: never used", nullable = true)
                Instant lastUsedAt,
        @Schema(description = "When it was revoked; null: not revoked", nullable = true) Instant revokedAt) {

    static TokenView of(ApiToken token, Instant now) {
        return new TokenView(
                token.getId(),
                token.getName(),
                token.getPrefix(),
                token.status(now),
                token.getCreatedAt(),
                token.getExpiresAt(),
                token.getLastUsedAt(),
                token.getRevokedAt());
    }
}
