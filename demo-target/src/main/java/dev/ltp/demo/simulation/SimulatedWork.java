package dev.ltp.demo.simulation;

import java.time.Duration;
import java.util.concurrent.ThreadLocalRandom;
import java.util.function.Supplier;
import java.util.random.RandomGenerator;

/**
 * What every endpoint under load does before answering: wait for a drawn response time, then fail with
 * the configured probability. The wait is a sleep on a virtual thread, so thousands of open requests
 * cost almost no CPU and the target does not become the bottleneck (KPI-3).
 */
public class SimulatedWork {

    /** Waits; tests replace it so they do not really sleep. */
    @FunctionalInterface
    public interface Sleeper {
        void sleep(Duration duration) throws InterruptedException;
    }

    /** The request was picked to fail (error rate); the API answers 500. */
    public static class SimulatedFailure extends RuntimeException {
        SimulatedFailure() {
            super("Simulated failure (error rate)");
        }
    }

    private final LatencyModel model;
    private final Knobs knobs;
    private final Sleeper sleeper;
    private final Supplier<RandomGenerator> random;

    public SimulatedWork(LatencyModel model, Knobs knobs, Sleeper sleeper) {
        this(model, knobs, sleeper, ThreadLocalRandom::current);
    }

    public SimulatedWork(LatencyModel model, Knobs knobs, Sleeper sleeper, Supplier<RandomGenerator> random) {
        this.model = model;
        this.knobs = knobs;
        this.sleeper = sleeper;
        this.random = random;
    }

    /**
     * Waits like {@code endpoint} would, then throws {@link SimulatedFailure} for the configured share of
     * requests. Returns the time waited.
     */
    public Duration perform(Endpoint endpoint) {
        Knobs.Values values = knobs.current();
        RandomGenerator generator = random.get();
        Duration delay = model.draw(endpoint, values.latencyFactor(), generator).delay();
        try {
            sleeper.sleep(delay);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Interrupted while simulating work", e);
        }
        if (generator.nextDouble() < values.errorRate()) {
            throw new SimulatedFailure();
        }
        return delay;
    }
}
