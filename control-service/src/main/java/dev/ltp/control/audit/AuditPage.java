package dev.ltp.control.audit;

import io.swagger.v3.oas.annotations.media.Schema;
import java.util.List;

/** One page of audit entries, newest first. */
@Schema(description = "One page of audit entries, newest first")
public record AuditPage(
        @Schema(description = "Entries of this page, newest first", requiredMode = Schema.RequiredMode.REQUIRED) List<AuditEntry> items,
        @Schema(example = "0", description = "0-based page number", requiredMode = Schema.RequiredMode.REQUIRED) int page,
        @Schema(description = "Page size that was asked for", example = "50", requiredMode = Schema.RequiredMode.REQUIRED) int size,
        @Schema(example = "312", description = "Entries on all pages", requiredMode = Schema.RequiredMode.REQUIRED) long total) {}
