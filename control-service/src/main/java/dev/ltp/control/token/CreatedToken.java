package dev.ltp.control.token;

import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.media.Schema.RequiredMode;

/** The answer to creating a token: the only time the token itself is shown (US-24). */
@Schema(description = "A new API token. Copy `value` now: it is not stored and cannot be shown again")
public record CreatedToken(
        @Schema(
                        description = "The token: send it as `Authorization: Bearer <value>`. Shown only in this answer",
                        example = "ltp_4fQ9xZ2bK7mN1pR8sT3vW6yA0cE5gH2jL9nQ4rU7wXz",
                        requiredMode = RequiredMode.REQUIRED)
                String value,
        @Schema(description = "The token as the list shows it", requiredMode = RequiredMode.REQUIRED) TokenView token) {}
