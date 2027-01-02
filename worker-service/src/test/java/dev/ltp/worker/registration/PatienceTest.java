package dev.ltp.worker.registration;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import org.junit.jupiter.api.Test;

class PatienceTest {

    @Test
    void lastsAsLongAsTheControlServiceWaitsForTheEndOfARun() {
        assertThat(Patience.DEFAULT.giveUpAfter()).isEqualTo(Duration.ofMinutes(2));
        assertThat(Patience.DEFAULT.maxPause()).isEqualTo(Duration.ofSeconds(5));
    }

    @Test
    void triesAgainUntilTheTimeIsUp() {
        Patience.Tries tries = new Patience(Duration.ofMillis(200), Duration.ofMillis(20)).tries();
        long start = System.nanoTime();
        int again = 0;
        while (tries.again()) {
            again++;
        }
        assertThat(again).isBetween(2, 10);
        assertThat(Duration.ofNanos(System.nanoTime() - start)).isLessThanOrEqualTo(Duration.ofMillis(400));
    }

    @Test
    void withoutPatienceThereIsOneTry() {
        assertThat(Patience.NONE.tries().again()).isFalse();
    }

    @Test
    void anInterruptEndsTheWaitingAndIsKept() {
        Thread.currentThread().interrupt();
        assertThat(Patience.DEFAULT.tries().again()).isFalse();
        assertThat(Thread.interrupted()).isTrue();
    }
}
