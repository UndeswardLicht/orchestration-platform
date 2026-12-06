package dev.ltp.control.live;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** The payload format of the live bus (US-09). */
class LiveSignalTest {

    @Test
    void everyKindSurvivesTheBus() {
        Instant second = Instant.parse("2026-11-30T10:00:15Z");
        for (LiveSignal signal : new LiveSignal[] {
            LiveSignal.second(481, second),
            LiveSignal.secondUpdated(481, second),
            LiveSignal.run(481),
            LiveSignal.summary(481),
            LiveSignal.workers()
        }) {
            assertThat(LiveSignal.decode(signal.encode())).contains(signal);
        }
    }

    @Test
    void thePayloadIsShortText() {
        assertThat(LiveSignal.second(481, Instant.ofEpochSecond(1764496815)).encode()).isEqualTo("second:481:1764496815");
        assertThat(LiveSignal.secondUpdated(481, Instant.ofEpochSecond(1764496815)).encode())
                .isEqualTo("second-updated:481:1764496815");
        assertThat(LiveSignal.run(481).encode()).isEqualTo("run:481");
        assertThat(LiveSignal.summary(481).encode()).isEqualTo("summary:481");
        assertThat(LiveSignal.workers().encode()).isEqualTo("workers");
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "nonsense", "second:481", "second:x:1", "run:-1", "run:0", "run:1:2", "workers:1", "Second:1:2"})
    void anUnknownOrBrokenPayloadIsIgnored(String payload) {
        assertThat(LiveSignal.decode(payload)).isEmpty();
    }

    @Test
    void noPayloadIsIgnored() {
        assertThat(LiveSignal.decode(null)).isEmpty();
    }
}
