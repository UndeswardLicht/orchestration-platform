package dev.ltp.demo.simulation;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;
import static org.assertj.core.data.Percentage.withPercentage;

import dev.ltp.demo.simulation.DemoTargetProperties.Endpoints;
import dev.ltp.demo.simulation.DemoTargetProperties.LogNormal;
import dev.ltp.demo.simulation.DemoTargetProperties.Profile;
import dev.ltp.demo.simulation.DemoTargetProperties.Tail;
import java.util.Arrays;
import java.util.SplittableRandom;
import org.junit.jupiter.api.Test;

/**
 * The response-time distribution of T-04, checked on 200 000 draws with a fixed seed. The expected
 * values come from the mixture {@code 0.98 × LogNormal(40 ms, 0.35) + 0.02 × LogNormal(300 ms, 0.3)} of
 * {@code /products}: p50 ≈ 40.4 ms, p95 ≈ 77.0 ms, p99 ≈ 300 ms (the 2 % tail starts there).
 */
class LatencyModelTest {

    static final int DRAWS = 200_000;
    static final long SEED = 42;

    final LatencyModel model = new LatencyModel(DefaultProfiles.properties());

    @Test
    void productsFollowTheLogNormalWithA2PercentSlowTail() {
        double[] millis = draw(Endpoint.PRODUCTS, 1.0);

        assertThat(percentile(millis, 50)).isCloseTo(40.4, withPercentage(2));
        assertThat(percentile(millis, 95)).isCloseTo(77.0, withPercentage(2));
        assertThat(percentile(millis, 99)).isCloseTo(300, withPercentage(5));
    }

    @Test
    void aboutTwoPercentOfProductRequestsComeFromTheSlowTail() {
        SplittableRandom random = new SplittableRandom(SEED);
        long tail = 0;
        for (int i = 0; i < DRAWS; i++) {
            if (model.draw(Endpoint.PRODUCTS, 1.0, random).tail()) {
                tail++;
            }
        }

        assertThat(tail / (double) DRAWS).isCloseTo(0.02, within(0.002));
    }

    // KPI-1 injects regressions as "+X % latency": the factor must move every percentile by exactly X %
    @Test
    void aFactorOf1Point2RaisesMedianP95AndP99ByExactly20Percent() {
        double[] normal = draw(Endpoint.PRODUCTS, 1.0);
        double[] slower = draw(Endpoint.PRODUCTS, 1.2);

        for (int p : new int[] {50, 95, 99}) {
            assertThat(percentile(slower, p) / percentile(normal, p)).as("p%d", p).isCloseTo(1.2, within(0.001));
        }
    }

    @Test
    void endpointsDifferAsDocumented() {
        double root = percentile(draw(Endpoint.ROOT, 1.0), 50);
        double product = percentile(draw(Endpoint.PRODUCT, 1.0), 50);
        double products = percentile(draw(Endpoint.PRODUCTS, 1.0), 50);
        double checkout = percentile(draw(Endpoint.CHECKOUT, 1.0), 50);

        assertThat(root).isCloseTo(15, withPercentage(3));
        assertThat(product).isCloseTo(30, withPercentage(3));
        assertThat(checkout).isCloseTo(120, withPercentage(5));
        assertThat(root).isLessThan(product);
        assertThat(product).isLessThan(products);
        assertThat(products).isLessThan(checkout);
    }

    @Test
    void checkoutHasMoreSlowRequestsThanProducts() {
        double products = share(draw(Endpoint.PRODUCTS, 1.0), 200);
        double checkout = share(draw(Endpoint.CHECKOUT, 1.0), 200);

        assertThat(checkout).isGreaterThan(2 * products);
    }

    @Test
    void noRequestWaitsLongerThan10Seconds() {
        DemoTargetProperties extreme = new DemoTargetProperties(
                "",
                10,
                0,
                new Tail(new LogNormal(5_000, 3)),
                new Endpoints(
                        new Profile(new LogNormal(5_000, 3), 1),
                        new Profile(new LogNormal(5_000, 3), 1),
                        new Profile(new LogNormal(5_000, 3), 1),
                        new Profile(new LogNormal(5_000, 3), 1)));
        LatencyModel slow = new LatencyModel(extreme);
        SplittableRandom random = new SplittableRandom(SEED);

        for (int i = 0; i < 10_000; i++) {
            assertThat(slow.draw(Endpoint.ROOT, 10, random).delay()).isLessThanOrEqualTo(LatencyModel.MAX_DELAY);
        }
    }

    double[] draw(Endpoint endpoint, double factor) {
        SplittableRandom random = new SplittableRandom(SEED);
        double[] millis = new double[DRAWS];
        for (int i = 0; i < DRAWS; i++) {
            millis[i] = model.draw(endpoint, factor, random).delay().toNanos() / 1e6;
        }
        Arrays.sort(millis);
        return millis;
    }

    /** Nearest-rank percentile of sorted values. */
    static double percentile(double[] sorted, int p) {
        int rank = (int) Math.ceil(p / 100.0 * sorted.length);
        return sorted[Math.max(0, rank - 1)];
    }

    static double share(double[] values, double aboveMs) {
        return Arrays.stream(values).filter(v -> v > aboveMs).count() / (double) values.length;
    }
}
