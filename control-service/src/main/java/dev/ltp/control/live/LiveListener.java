package dev.ltp.control.live;

import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Duration;
import javax.sql.DataSource;
import org.postgresql.PGConnection;
import org.postgresql.PGNotification;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.SmartLifecycle;
import org.springframework.stereotype.Component;

/**
 * Ingestion of the live bus (US-09): one database connection per Control Service instance listens on
 * {@value LiveBus#CHANNEL} and hands every signal to the {@link LiveProcessor}.
 *
 * <p>If the connection breaks (database restart, network), it reconnects with a back-off of 1, 2, 4 … at
 * most 10 s. Signals sent meanwhile are lost to this instance, so after every (re)connect the processor
 * re-reads the state of all active runs ({@link LiveProcessor#resync}); clients that lost their stream
 * replay from {@code Last-Event-ID}.
 */
@Component
class LiveListener implements SmartLifecycle {

    static final Duration POLL = Duration.ofMillis(500);
    static final Duration MAX_BACKOFF = Duration.ofSeconds(10);

    private static final Logger log = LoggerFactory.getLogger(LiveListener.class);

    private final DataSource dataSource;
    private final LiveProcessor processor;

    private volatile boolean running;
    private volatile boolean connected;
    private volatile Thread thread;

    LiveListener(DataSource dataSource, LiveProcessor processor) {
        this.dataSource = dataSource;
        this.processor = processor;
    }

    /** Whether this instance currently hears the bus. */
    boolean connected() {
        return connected;
    }

    @Override
    public void start() {
        running = true;
        thread = Thread.ofVirtual().name("live-listener").start(this::listen);
    }

    @Override
    public void stop() {
        running = false;
        Thread current = thread;
        if (current != null) {
            current.interrupt();
        }
    }

    @Override
    public boolean isRunning() {
        return running;
    }

    /** Starts after the processor, so no signal arrives before it can take it. */
    @Override
    public int getPhase() {
        return LiveProcessor.PHASE + 1;
    }

    private void listen() {
        Duration backoff = Duration.ofSeconds(1);
        while (running) {
            try (Connection connection = dataSource.getConnection()) {
                PGConnection postgres = connection.unwrap(PGConnection.class);
                try (Statement statement = connection.createStatement()) {
                    statement.execute("LISTEN " + LiveBus.CHANNEL);
                }
                connected = true;
                backoff = Duration.ofSeconds(1);
                log.info("Listening for live signals on '{}'", LiveBus.CHANNEL);
                processor.resync();
                while (running) {
                    PGNotification[] notifications = postgres.getNotifications((int) POLL.toMillis());
                    if (notifications != null) {
                        for (PGNotification notification : notifications) {
                            LiveSignal.decode(notification.getParameter()).ifPresentOrElse(
                                    processor::accept,
                                    () -> log.debug("Ignoring unknown live signal '{}'", notification.getParameter()));
                        }
                    }
                }
            } catch (SQLException | RuntimeException e) {
                connected = false;
                if (!running) {
                    break;
                }
                log.warn("Live signals: connection lost ({}); reconnecting in {} s", e.getMessage(), backoff.toSeconds());
                if (!sleep(backoff)) {
                    break;
                }
                backoff = backoff.multipliedBy(2).compareTo(MAX_BACKOFF) > 0 ? MAX_BACKOFF : backoff.multipliedBy(2);
            }
        }
        connected = false;
    }

    private boolean sleep(Duration duration) {
        try {
            Thread.sleep(duration);
            return true;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return false;
        }
    }
}
