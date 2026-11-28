package dev.ltp.demo.simulation;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.within;

import dev.ltp.demo.simulation.SimulatedWork.SimulatedFailure;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.SplittableRandom;
import org.junit.jupiter.api.Test;

class SimulatedWorkTest {

    final List<Duration> slept = new ArrayList<>();
    final SimulatedWork.Sleeper recording = slept::add;

    SimulatedWork work(Knobs knobs) {
        SplittableRandom random = new SplittableRandom(7);
        return new SimulatedWork(new LatencyModel(DefaultProfiles.properties()), knobs, recording, () -> random);
    }

    @Test
    void waitsForTheDrawnResponseTimeBeforeAnswering() {
        Duration waited = work(new Knobs(DefaultProfiles.properties())).perform(Endpoint.PRODUCTS);

        assertThat(slept).containsExactly(waited);
        assertThat(waited).isPositive();
    }

    @Test
    void failsTheConfiguredShareOfRequests() {
        Knobs knobs = new Knobs(DefaultProfiles.properties());
        knobs.setErrorRate(0.05);
        SimulatedWork work = work(knobs);

        int failures = 0;
        int requests = 20_000;
        for (int i = 0; i < requests; i++) {
            try {
                work.perform(Endpoint.ROOT);
            } catch (SimulatedFailure e) {
                failures++;
            }
        }

        assertThat(failures / (double) requests).isCloseTo(0.05, within(0.006));
        // A failing request still takes its response time, like a real timeout or server error would
        assertThat(slept).hasSize(requests);
    }

    @Test
    void errorRate0NeverFailsAnd1AlwaysFails() {
        Knobs knobs = new Knobs(DefaultProfiles.properties());
        SimulatedWork work = work(knobs);
        for (int i = 0; i < 1_000; i++) {
            work.perform(Endpoint.ROOT);
        }

        knobs.setErrorRate(1);
        for (int i = 0; i < 100; i++) {
            assertThatThrownBy(() -> work.perform(Endpoint.ROOT)).isInstanceOf(SimulatedFailure.class);
        }
    }

    @Test
    void aChangedFactorAppliesToTheNextRequest() {
        Knobs knobs = new Knobs(DefaultProfiles.properties());
        SplittableRandom first = new SplittableRandom(7);
        SplittableRandom second = new SplittableRandom(7);
        LatencyModel model = new LatencyModel(DefaultProfiles.properties());
        Duration normal = new SimulatedWork(model, knobs, recording, () -> first).perform(Endpoint.PRODUCTS);

        knobs.setLatencyFactor(2);
        Duration doubled = new SimulatedWork(model, knobs, recording, () -> second).perform(Endpoint.PRODUCTS);

        assertThat(doubled.toNanos()).isCloseTo(normal.toNanos() * 2, within(2L));
    }

    @Test
    void reallySleepsWithTheProductionSleeper() {
        SimulatedWork work = new SimulatedWork(
                new LatencyModel(DefaultProfiles.properties()), new Knobs(DefaultProfiles.properties()), Thread::sleep);

        long start = System.nanoTime();
        Duration waited = work.perform(Endpoint.ROOT);
        long elapsed = System.nanoTime() - start;

        assertThat(elapsed).isGreaterThanOrEqualTo(waited.toNanos() - Duration.ofMillis(1).toNanos());
    }

    @Test
    void knobsStartAtTheConfiguredValuesAndResetToThem() {
        Knobs knobs = new Knobs(DefaultProfiles.properties(1.5, 0.1));
        assertThat(knobs.current()).isEqualTo(new Knobs.Values(1.5, 0.1));

        knobs.setLatencyFactor(3);
        knobs.setErrorRate(0.5);
        assertThat(knobs.current()).isEqualTo(new Knobs.Values(3, 0.5));

        assertThat(knobs.reset()).isEqualTo(new Knobs.Values(1.5, 0.1));
        assertThat(knobs.current()).isEqualTo(new Knobs.Values(1.5, 0.1));
    }
}
