package dev.ltp.control.run;

import io.swagger.v3.oas.annotations.media.Schema;
import java.util.List;

/** One page of the run list, newest first. */
@Schema(description = "One page of runs, newest first")
public record RunPage(
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED) List<RunSummary> items,
        @Schema(example = "0", description = "0-based page number", requiredMode = Schema.RequiredMode.REQUIRED) int page,
        @Schema(example = "20", requiredMode = Schema.RequiredMode.REQUIRED) int size,
        @Schema(example = "57", description = "Runs on all pages", requiredMode = Schema.RequiredMode.REQUIRED) long total) {}
