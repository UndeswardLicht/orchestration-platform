package dev.ltp.control.run;

import io.swagger.v3.oas.annotations.media.Schema;

/** Answer to starting a run: its id and first status (the same contract the CI start uses, US-15). */
@Schema(description = "The accepted run")
public record RunStarted(
        @Schema(description = "Id of the new run", example = "481", requiredMode = Schema.RequiredMode.REQUIRED) long runId,
        @Schema(description = "Status of the new run: QUEUED until its workers have started k6", example = "QUEUED", requiredMode = Schema.RequiredMode.REQUIRED) RunStatus status) {}
