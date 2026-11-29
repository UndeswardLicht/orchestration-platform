package dev.ltp.worker.runner;

import static org.assertj.core.api.Assertions.assertThat;

import dev.ltp.worker.heartbeat.WorkerAgentRunner;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

/** US-08: when the sweeps run. What they remove is tested against Docker in {@link K6ContainerRunnerTest}. */
class ContainerSweeperTest {

    static final Instant NOW = Instant.parse("2026-11-30T10:00:00Z");

    @Test
    void startsBeforeTheWorkerAgentSoItsSweepCannotHitTheFirstSegment() {
        ContainerSweeper sweeper = new ContainerSweeper(new FakeRunner(0), Clock.fixed(NOW, ZoneOffset.UTC));

        assertThat(sweeper.getPhase()).isLessThan(new WorkerAgentRunner(null).getPhase());
    }

    @Test
    void removesItsOwnLeftoversBeforeStartReturns() {
        FakeRunner runner = new FakeRunner(0);
        ContainerSweeper sweeper = new ContainerSweeper(runner, Clock.fixed(NOW, ZoneOffset.UTC));

        sweeper.start();
        try {
            assertThat(runner.ownSweeps.get()).isEqualTo(1);
            assertThat(sweeper.isRunning()).isTrue();
        } finally {
            sweeper.stop();
        }
        assertThat(sweeper.isRunning()).isFalse();
    }

    @Test
    void waitsForDockerAtStartButNeverFailsTheStart() {
        FakeRunner slowDocker = new FakeRunner(2);
        new ContainerSweeper(slowDocker, Clock.fixed(NOW, ZoneOffset.UTC), Duration.ofMillis(1)).removeOwnLeftovers();
        assertThat(slowDocker.ownSweeps.get()).as("two failures, then it worked").isEqualTo(3);

        FakeRunner noDocker = new FakeRunner(Integer.MAX_VALUE);
        new ContainerSweeper(noDocker, Clock.fixed(NOW, ZoneOffset.UTC), Duration.ofMillis(1)).removeOwnLeftovers();
        assertThat(noDocker.ownSweeps.get()).isEqualTo(ContainerSweeper.START_ATTEMPTS);
    }

    @Test
    void theRegularSweepUsesTheClockAndTheAgeLimits() {
        FakeRunner runner = new FakeRunner(0);
        new ContainerSweeper(runner, Clock.fixed(NOW, ZoneOffset.UTC)).sweepOnce();

        assertThat(runner.staleSweeps).containsExactly(List.of(NOW, Duration.ofMinutes(10), Duration.ofMinutes(2)));
    }

    @Test
    void aFailingSweepIsOnlyLogged() {
        FakeRunner runner = new FakeRunner(0);
        runner.failStale = true;
        new ContainerSweeper(runner, Clock.fixed(NOW, ZoneOffset.UTC)).sweepOnce();

        assertThat(runner.staleSweeps).hasSize(1);
    }

    /** Counts the calls; the first {@code failures} own sweeps fail like an unreachable Docker. */
    static class FakeRunner extends K6ContainerRunner {

        final AtomicInteger ownSweeps = new AtomicInteger();
        final List<List<Object>> staleSweeps = new ArrayList<>();
        final int failures;
        boolean failStale;

        FakeRunner(int failures) {
            super(null, "worker-1", "grafana/k6:test", "/k6-io", Path.of("/k6-io"), "ltp-k6", 1.0, 512);
            this.failures = failures;
        }

        @Override
        public int removeOwnLeftovers() {
            if (ownSweeps.incrementAndGet() <= failures) {
                throw new IllegalStateException("Connection refused");
            }
            return 0;
        }

        @Override
        public List<String> removeStale(Instant now, Duration endedFor, Duration overdueBy) {
            staleSweeps.add(List.of(now, endedFor, overdueBy));
            if (failStale) {
                throw new IllegalStateException("Connection refused");
            }
            return List.of();
        }
    }
}
