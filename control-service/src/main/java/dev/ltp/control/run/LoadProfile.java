package dev.ltp.control.run;

import com.fasterxml.jackson.annotation.JsonSubTypes;
import com.fasterxml.jackson.annotation.JsonTypeInfo;
import io.swagger.v3.oas.annotations.media.DiscriminatorMapping;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import java.util.OptionalInt;

/**
 * How much load a run generates (US-03), for the whole cluster; k6 execution segments split it across
 * the workers (US-05). In JSON the kind is named in {@code "type"}.
 *
 * <p>Both kinds reach k6 as a generated entry script that sets {@code options.scenarios} and keeps the
 * script's other options ({@link K6Entry}).
 */
@JsonTypeInfo(use = JsonTypeInfo.Id.NAME, property = "type")
@JsonSubTypes({
    @JsonSubTypes.Type(value = LoadProfile.ConstantVus.class, name = LoadProfile.CONSTANT_VUS),
    @JsonSubTypes.Type(value = LoadProfile.ConstantArrivalRate.class, name = LoadProfile.CONSTANT_ARRIVAL_RATE)
})
@Schema(
        description = "Load profile; `type` picks the kind",
        oneOf = {LoadProfile.ConstantVus.class, LoadProfile.ConstantArrivalRate.class},
        discriminatorProperty = "type",
        discriminatorMapping = {
            @DiscriminatorMapping(value = LoadProfile.CONSTANT_VUS, schema = LoadProfile.ConstantVus.class),
            @DiscriminatorMapping(value = LoadProfile.CONSTANT_ARRIVAL_RATE, schema = LoadProfile.ConstantArrivalRate.class)
        })
public sealed interface LoadProfile permits LoadProfile.ConstantVus, LoadProfile.ConstantArrivalRate {

    String CONSTANT_VUS = "constant-vus";
    String CONSTANT_ARRIVAL_RATE = "constant-arrival-rate";

    /** Upper bound against typos and overflow; the real limits are the admin settings (US-22). */
    int MAX_VALUE = 100_000;

    /** The {@code type} value of this profile. */
    String typeName();

    /** The fewest VUs this profile has, so each worker gets at least one. */
    int minVus();

    /** Iterations per second of the whole run, if the profile fixes them (US-22 compares them with the RPS limit). */
    default OptionalInt requestedRate() {
        return OptionalInt.empty();
    }

    @Schema(name = "ConstantVusProfile", description = "A fixed number of virtual users loop the script for the whole duration")
    record ConstantVus(
            @Schema(example = "200", description = "Virtual users of the whole run, at least one per worker")
                    @NotNull
                    @Min(1)
                    @Max(MAX_VALUE)
                    Integer vus)
            implements LoadProfile {

        @Override
        public String typeName() {
            return CONSTANT_VUS;
        }

        @Override
        public int minVus() {
            return vus;
        }
    }

    @Schema(
            name = "ConstantArrivalRateProfile",
            description = "Starts a fixed number of script iterations per second, whatever the response times")
    record ConstantArrivalRate(
            @Schema(example = "400", description = "Iterations per second of the whole run") @NotNull @Min(1) @Max(MAX_VALUE)
                    Integer rate,
            @Schema(example = "100", description = "VUs prepared before the start, at least one per worker")
                    @NotNull
                    @Min(1)
                    @Max(MAX_VALUE)
                    Integer preAllocatedVus,
            @Schema(
                            example = "200",
                            nullable = true,
                            description = "Most VUs k6 may use when responses slow down; at least preAllocatedVus. "
                                    + "Default: preAllocatedVus")
                    @Min(1)
                    @Max(MAX_VALUE)
                    Integer maxVus)
            implements LoadProfile {

        @Override
        public String typeName() {
            return CONSTANT_ARRIVAL_RATE;
        }

        @Override
        public int minVus() {
            return preAllocatedVus;
        }

        @Override
        public OptionalInt requestedRate() {
            return OptionalInt.of(rate);
        }

        /** {@link #maxVus} with its default. */
        public int effectiveMaxVus() {
            return maxVus == null ? preAllocatedVus : maxVus;
        }
    }
}
