package dev.ltp.control.worker;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import dev.ltp.control.live.LiveBus;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;

/** DEF-17: after a restart of the Control Service, workers get the heartbeat timeout to be heard again. */
class HeartbeatMonitorTest {

    static final Instant START = Instant.parse("2027-01-01T10:00:00Z");
    static final Duration TIMEOUT = Duration.ofSeconds(13);

    final WorkerRepository workers = mock(WorkerRepository.class);
    final WorkerProperties properties = mock(WorkerProperties.class);
    final Clock clock = mock(Clock.class);
    final HeartbeatMonitor monitor = new HeartbeatMonitor(workers, properties, clock, mock(LiveBus.class));

    @Test
    void marksNoWorkerLostBeforeItListenedForTheWholeTimeout() {
        when(properties.heartbeatTimeout()).thenReturn(TIMEOUT);
        when(workers.findSilentSince(any())).thenReturn(List.of());

        for (long ms = 0; ms < TIMEOUT.toMillis(); ms += 1000) {
            tickAt(START.plusMillis(ms));
        }
        verify(workers, never()).findSilentSince(any());

        tickAt(START.plus(TIMEOUT));
        verify(workers).findSilentSince(START);
    }

    private void tickAt(Instant now) {
        when(clock.instant()).thenReturn(now);
        monitor.tick();
    }
}
