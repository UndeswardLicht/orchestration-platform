package dev.ltp.control.live;

import dev.ltp.control.run.RunResults;
import io.swagger.v3.oas.annotations.media.Schema;
import java.time.Instant;
import java.util.List;

/**
 * Data of a {@code second} or {@code second-updated} event of a run's live stream (US-09): one cluster
 * second, merged from the workers' t-digests (never averaged percentiles), with what each segment sent and
 * the times that measure the live delay (NFR-01: {@code receivedAt − workerReportedAt} ≤ 2 s for 95 % of
 * the events).
 */
@Schema(description = "One cluster second of a run as it is pushed live")
public record LiveSecond(
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED, description = "The same values as in GET /api/v1/runs/{id}/metrics")
                RunResults.Second metrics,
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED, description = "Requests per segment in this second")
                List<SegmentShare> segments,
        @Schema(
                        example = "2026-11-30T10:00:16.310Z",
                        nullable = true,
                        description = "When the first worker's report of this second reached the Control Service")
                Instant workerReportedAt,
        @Schema(example = "2026-11-30T10:00:16.912Z", requiredMode = Schema.RequiredMode.REQUIRED,
                        description = "When the cluster second was written")
                Instant closedAt,
        @Schema(example = "2026-11-30T10:00:16.925Z", requiredMode = Schema.RequiredMode.REQUIRED,
                        description = "When the event left the Control Service")
                Instant emittedAt,
        @Schema(nullable = true, description = "The run's 10 seconds up to this one: requests/s, error rate, and p95 "
                        + "from their merged digests; null for seconds older than two minutes")
                OverviewSnapshot.Window last10s) {

    @Schema(name = "LiveSegmentShare", description = "What one segment's workers sent in the second")
    public record SegmentShare(
            @Schema(description = "0-based segment position", example = "0", requiredMode = Schema.RequiredMode.REQUIRED) int index,
            @Schema(description = "Requests of this segment that ended in the second", example = "101", requiredMode = Schema.RequiredMode.REQUIRED) long requests,
            @Schema(description = "Of those, the failed ones", example = "0", requiredMode = Schema.RequiredMode.REQUIRED) long failed) {}
}
