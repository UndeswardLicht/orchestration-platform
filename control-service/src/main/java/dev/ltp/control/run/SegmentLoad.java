package dev.ltp.control.run;

import com.fasterxml.jackson.annotation.JsonSubTypes;
import com.fasterxml.jackson.annotation.JsonTypeInfo;
import dev.ltp.common.segment.SegmentMath;
import io.swagger.v3.oas.annotations.media.DiscriminatorMapping;
import io.swagger.v3.oas.annotations.media.Schema;

/**
 * The part of a run's {@link LoadProfile} that one worker generates (US-05). Not stored: it follows from
 * the stored profile, the number of workers and the segment's position, by the rule k6 itself uses
 * ({@link SegmentMath}).
 */
@JsonTypeInfo(use = JsonTypeInfo.Id.NAME, property = "type")
@JsonSubTypes({
    @JsonSubTypes.Type(value = SegmentLoad.ConstantVus.class, name = LoadProfile.CONSTANT_VUS),
    @JsonSubTypes.Type(value = SegmentLoad.ConstantArrivalRate.class, name = LoadProfile.CONSTANT_ARRIVAL_RATE)
})
@Schema(
        description = "What this worker runs of the run's load profile; `type` is the profile's",
        oneOf = {SegmentLoad.ConstantVus.class, SegmentLoad.ConstantArrivalRate.class},
        discriminatorProperty = "type",
        discriminatorMapping = {
            @DiscriminatorMapping(value = LoadProfile.CONSTANT_VUS, schema = SegmentLoad.ConstantVus.class),
            @DiscriminatorMapping(value = LoadProfile.CONSTANT_ARRIVAL_RATE, schema = SegmentLoad.ConstantArrivalRate.class)
        })
public sealed interface SegmentLoad permits SegmentLoad.ConstantVus, SegmentLoad.ConstantArrivalRate {

    @Schema(name = "ConstantVusSegmentLoad", description = "The VUs of the run that this worker runs")
    record ConstantVus(
            @Schema(example = "100", description = "VUs of this worker: the run's VUs / workers, the first workers one more",
                            requiredMode = Schema.RequiredMode.REQUIRED)
                    int vus)
            implements SegmentLoad {}

    @Schema(name = "ConstantArrivalRateSegmentLoad", description = "The part of the run's arrival rate that this worker starts")
    record ConstantArrivalRate(
            @Schema(example = "100.0", description = "Iterations per second of this worker on average: the run's rate / workers",
                            requiredMode = Schema.RequiredMode.REQUIRED)
                    double rate,
            @Schema(description = "VUs this worker starts with: its share of the run's preAllocatedVus", example = "25", requiredMode = Schema.RequiredMode.REQUIRED) int preAllocatedVus,
            @Schema(description = "Most VUs this worker may use: its share of the run's maxVus", example = "50", requiredMode = Schema.RequiredMode.REQUIRED) int maxVus)
            implements SegmentLoad {}

    /** The load of segment {@code index} of {@code workers} when the whole run has {@code profile}. */
    static SegmentLoad of(LoadProfile profile, int index, int workers) {
        return switch (profile) {
            case LoadProfile.ConstantVus p -> new ConstantVus(SegmentMath.share(p.vus(), index, workers));
            case LoadProfile.ConstantArrivalRate p ->
                new ConstantArrivalRate(
                        (double) p.rate() / workers,
                        SegmentMath.share(p.preAllocatedVus(), index, workers),
                        SegmentMath.share(p.effectiveMaxVus(), index, workers));
        };
    }
}
