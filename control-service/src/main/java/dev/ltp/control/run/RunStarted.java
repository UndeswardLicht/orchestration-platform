package dev.ltp.control.run;

import io.swagger.v3.oas.annotations.media.Schema;

/** Answer to starting a run: its id and first status (the same contract the CI start uses, US-15). */
@Schema(description = "The accepted run")
public record RunStarted(
        @Schema(example = "481", requiredMode = Schema.RequiredMode.REQUIRED) long runId,
        @Schema(example = "QUEUED", requiredMode = Schema.RequiredMode.REQUIRED) RunStatus status) {}
