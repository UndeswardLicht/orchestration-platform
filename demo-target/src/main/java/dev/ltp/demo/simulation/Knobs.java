package dev.ltp.demo.simulation;

import java.util.concurrent.atomic.AtomicReference;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * The two values the admin endpoints change at run time: the regression factor and the error rate.
 * They start at the configured values; {@link #reset()} returns to them. Every change is logged, so an
 * experiment log shows when a regression was injected.
 */
public class Knobs {

    public static final String MIN_FACTOR = "0.1";
    public static final String MAX_FACTOR = "10";

    private static final Logger log = LoggerFactory.getLogger(Knobs.class);

    /** Current values, replaced as a whole so a request never sees half of a change. */
    public record Values(double latencyFactor, double errorRate) {}

    private final Values initial;
    private final AtomicReference<Values> current;

    public Knobs(DemoTargetProperties properties) {
        this.initial = new Values(properties.latencyFactor(), properties.errorRate());
        this.current = new AtomicReference<>(initial);
    }

    public Values current() {
        return current.get();
    }

    public Values setLatencyFactor(double factor) {
        Values changed = current.updateAndGet(values -> new Values(factor, values.errorRate()));
        log.info("Latency factor set to {}", factor);
        return changed;
    }

    public Values setErrorRate(double rate) {
        Values changed = current.updateAndGet(values -> new Values(values.latencyFactor(), rate));
        log.info("Error rate set to {}", rate);
        return changed;
    }

    public Values reset() {
        current.set(initial);
        log.info("Settings reset: latency factor {}, error rate {}", initial.latencyFactor(), initial.errorRate());
        return initial;
    }
}
