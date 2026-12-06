package dev.ltp.control.live;

import static org.assertj.core.api.Assertions.assertThat;

import dev.ltp.control.auth.Role;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

/** One open stream (US-09): a client that cannot keep up is let go, so it never holds up the others. */
class SubscriberTest {

    @Test
    void aClientThatFallsAQueueBehindIsDisconnected() {
        AtomicInteger closed = new AtomicInteger();
        Subscriber subscriber = new Subscriber(new SseEmitter(), Role.VIEWER, s -> closed.incrementAndGet());

        // Never started: nothing is written, as with a client that reads nothing
        for (int i = 0; i < Subscriber.QUEUE; i++) {
            subscriber.offer(LiveEvent.of("second", Integer.toString(i), i));
        }
        assertThat(closed).as("a full queue is still fine").hasValue(0);

        subscriber.offer(LiveEvent.of("second", "overflow", 0));
        subscriber.offer(LiveEvent.of("second", "more", 0));
        assertThat(closed).as("disconnected once").hasValue(1);
    }

    @Test
    void eventsAreRenderedForTheSubscribersRole() {
        LiveEvent event = new LiveEvent("status", null, role -> role == Role.VIEWER ? "masked" : "plain");
        assertThat(event.data().apply(Role.VIEWER)).isEqualTo("masked");
        assertThat(event.data().apply(Role.ADMIN)).isEqualTo("plain");
    }
}
