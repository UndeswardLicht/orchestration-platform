package dev.ltp.demo.simulation;

import dev.ltp.demo.simulation.DemoTargetProperties.LogNormal;
import dev.ltp.demo.simulation.DemoTargetProperties.Profile;
import java.time.Duration;
import java.util.random.RandomGenerator;

/**
 * Draws response times (T-04): per endpoint a log-normal distribution plus a shared slow tail, all
 * multiplied by the regression factor. Multiplying keeps the shape, so a factor of 1.2 raises the
 * median, p95 and p99 by exactly 20 % (KPI-1 injects regressions this way).
 */
public class LatencyModel {

    /** No simulated request waits longer than this, whatever the settings. */
    static final Duration MAX_DELAY = Duration.ofSeconds(10);

    private final DemoTargetProperties properties;

    public LatencyModel(DemoTargetProperties properties) {
        this.properties = properties;
    }

    /** One response time and whether it came from the slow tail. */
    public record Draw(Duration delay, boolean tail) {}

    public Draw draw(Endpoint endpoint, double factor, RandomGenerator random) {
        Profile profile = properties.endpoints().of(endpoint);
        boolean tail = random.nextDouble() < profile.tailProbability();
        LogNormal distribution = tail ? properties.tail().latency() : profile.base();
        double millis = distribution.medianMs() * Math.exp(distribution.sigma() * random.nextGaussian()) * factor;
        long nanos = (long) Math.min(millis * 1_000_000, MAX_DELAY.toNanos());
        return new Draw(Duration.ofNanos(nanos), tail);
    }
}
