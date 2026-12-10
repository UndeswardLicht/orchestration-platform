package dev.ltp.control.audit;

import io.swagger.v3.oas.annotations.media.Schema;
import java.time.Instant;
import java.util.Map;

/** One audit log entry. */
@Schema(description = "One audit log entry")
public record AuditEntry(
        @Schema(description = "Id of the entry", example = "812", requiredMode = Schema.RequiredMode.REQUIRED) long id,
        @Schema(description = "When the action happened (microseconds)", example = "2026-12-03T10:15:30.123456Z", requiredMode = Schema.RequiredMode.REQUIRED) Instant at,
        @Schema(example = "run.refused", description = "What happened, as `area.verb`", requiredMode = Schema.RequiredMode.REQUIRED)
                String action,
        @Schema(
                        example = "USER",
                        description = "USER: a signed-in user; ANONYMOUS: someone not signed in (failed sign-in); "
                                + "SYSTEM: the platform itself; TOKEN: a user through an API token (the token prefix is in details)",
                        requiredMode = Schema.RequiredMode.REQUIRED)
                Audit.ActorKind actorKind,
        @Schema(
                        example = "dana",
                        nullable = true,
                        description = "Login as it was then (for ANONYMOUS the login that was tried); null for SYSTEM")
                String actor,
        @Schema(example = "203.0.113.7", nullable = true, description = "Client address; null for actions without a request")
                String ip,
        @Schema(
                        type = "object",
                        additionalProperties = Schema.AdditionalPropertiesValue.TRUE,
                        example = "{\"reason\": \"max_rps\", \"requested\": 2000, \"limit\": 1000}",
                        description = "Facts of the action, in the order they were written; values are strings, "
                                + "numbers or booleans",
                        requiredMode = Schema.RequiredMode.REQUIRED)
                Map<String, Object> details) {}
