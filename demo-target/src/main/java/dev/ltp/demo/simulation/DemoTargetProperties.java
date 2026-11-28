package dev.ltp.demo.simulation;

import jakarta.validation.Valid;
import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

/**
 * Settings of the Demo Target ({@code demo.*}, T-04). Defaults are in {@code application.yml}; every
 * value can be overridden with an environment variable (for example {@code DEMO_ERROR_RATE}).
 *
 * @param adminToken value of the {@code X-Admin-Token} header the admin endpoints require; blank switches
 *     them off
 * @param latencyFactor start value of the regression factor: every response time is multiplied by it
 * @param errorRate start value of the share of requests that answer 500
 * @param tail the slow tail every endpoint shares
 * @param endpoints the response-time profile of each endpoint
 */
@Validated
@ConfigurationProperties("demo")
public record DemoTargetProperties(
        String adminToken,
        @DecimalMin(Knobs.MIN_FACTOR) @DecimalMax(Knobs.MAX_FACTOR) double latencyFactor,
        @DecimalMin("0") @DecimalMax("1") double errorRate,
        @NotNull @Valid Tail tail,
        @NotNull @Valid Endpoints endpoints) {

    public DemoTargetProperties {
        adminToken = adminToken == null ? "" : adminToken.strip();
    }

    /**
     * Log-normal response time: {@code median × e^(sigma × Z)} with Z standard normal.
     *
     * @param medianMs half of the requests are faster than this
     * @param sigma spread; p95 = median × e^(1.645 × sigma)
     */
    public record LogNormal(@Positive double medianMs, @DecimalMin("0") @DecimalMax("3") double sigma) {}

    /**
     * One endpoint: most requests follow {@code base}, a share {@code tailProbability} follows the slow
     * tail instead.
     */
    public record Profile(@NotNull @Valid LogNormal base, @DecimalMin("0") @DecimalMax("1") double tailProbability) {}

    /** The slow tail (a second log-normal distribution), e.g. a cache miss or a slow database query. */
    public record Tail(@NotNull @Valid LogNormal latency) {}

    public record Endpoints(
            @NotNull @Valid Profile root,
            @NotNull @Valid Profile products,
            @NotNull @Valid Profile product,
            @NotNull @Valid Profile checkout) {

        public Profile of(Endpoint endpoint) {
            return switch (endpoint) {
                case ROOT -> root;
                case PRODUCTS -> products;
                case PRODUCT -> product;
                case CHECKOUT -> checkout;
            };
        }
    }
}
