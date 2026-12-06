package dev.ltp.control.live;

import dev.ltp.control.auth.Role;
import java.io.IOException;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.BlockingQueue;
import java.util.function.Consumer;
import org.springframework.http.MediaType;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

/**
 * One open stream. Events wait in a bounded queue and one virtual thread writes them, so a slow client
 * never holds up the processor or other clients. A client that falls {@value #QUEUE} events behind is
 * disconnected: its browser reconnects and replays what it missed from the stored seconds.
 */
final class Subscriber {

    static final int QUEUE = 1024;

    /** How long a browser waits before it reconnects (the SSE {@code retry} field). */
    static final long RECONNECT_MILLIS = 2000;

    private static final Object PING = new Object();
    private static final Object COMPLETE = new Object();

    private final SseEmitter emitter;
    private final Role role;
    private final BlockingQueue<Object> queue = new ArrayBlockingQueue<>(QUEUE);
    private final Consumer<Subscriber> onClose;
    private volatile boolean closed;
    private boolean first = true;

    Subscriber(SseEmitter emitter, Role role, Consumer<Subscriber> onClose) {
        this.emitter = emitter;
        this.role = role;
        this.onClose = onClose;
        emitter.onCompletion(this::closed);
        emitter.onTimeout(this::closed);
        emitter.onError(e -> closed());
    }

    SseEmitter emitter() {
        return emitter;
    }

    Role role() {
        return role;
    }

    /** Sends at once, on the caller's thread; only before {@link #start} (the replay). */
    void sendNow(LiveEvent event) throws IOException {
        write(event);
    }

    /** Starts writing what was queued meanwhile, then every new event. */
    void start() {
        Thread.ofVirtual().name("live-subscriber").start(this::drain);
    }

    void offer(LiveEvent event) {
        enqueue(event);
    }

    void ping() {
        enqueue(PING);
    }

    /** Ends the stream after what is queued (the run ended). */
    void complete() {
        if (!closed && !queue.offer(COMPLETE)) {
            emitter.complete();
        }
    }

    /** Ends the stream now, dropping what is queued. */
    void close() {
        queue.clear();
        queue.offer(COMPLETE);
    }

    private void enqueue(Object item) {
        if (closed) {
            return;
        }
        if (!queue.offer(item)) {
            // Too slow: drop it; the browser reconnects and replays
            closed();
            emitter.complete();
        }
    }

    private void drain() {
        try {
            while (!closed) {
                Object item = queue.take();
                if (item == COMPLETE) {
                    emitter.complete();
                    break;
                }
                if (item == PING) {
                    emitter.send(SseEmitter.event().comment("ping"));
                } else {
                    write((LiveEvent) item);
                }
            }
        } catch (IOException | IllegalStateException e) {
            // The client went away; the emitter's callbacks clean up
            emitter.completeWithError(e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            emitter.complete();
        } finally {
            closed();
        }
    }

    private void write(LiveEvent event) throws IOException {
        SseEmitter.SseEventBuilder builder = SseEmitter.event().name(event.name());
        if (event.id() != null) {
            builder.id(event.id());
        }
        if (first) {
            builder.reconnectTime(RECONNECT_MILLIS);
            first = false;
        }
        emitter.send(builder.data(event.data().apply(role), MediaType.APPLICATION_JSON));
    }

    private void closed() {
        if (!closed) {
            closed = true;
            onClose.accept(this);
        }
    }
}
