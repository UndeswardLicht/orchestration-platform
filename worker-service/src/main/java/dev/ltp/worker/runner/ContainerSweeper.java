package dev.ltp.worker.runner;

import java.time.Clock;
import java.time.Duration;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.SmartLifecycle;

/**
 * Keeps k6 containers from being left behind (US-08):
 *
 * <ul>
 *   <li>at start, before the worker takes its first segment: removes this worker's own leftovers
 *       ({@link K6ContainerRunner#removeOwnLeftovers}), e.g. k6 that still ran when the worker crashed;
 *   <li>every {@link #INTERVAL}: removes abandoned k6 containers of any worker on this Docker host
 *       ({@link K6ContainerRunner#removeStale}), e.g. of a worker that never came back.
 * </ul>
 *
 * Starts before the worker agent ({@link #getPhase}), so the start-up sweep cannot remove a container of
 * this worker's first segment.
 */
public class ContainerSweeper implements SmartLifecycle {

    static final Duration INTERVAL = Duration.ofMinutes(1);

    /** Its own worker removes an ended container within seconds; this long after, nobody will. */
    static final Duration ENDED_FOR = Duration.ofMinutes(10);

    /** Its own worker stops k6 at the deadline; this long after, the worker is gone. */
    static final Duration OVERDUE_BY = Duration.ofMinutes(2);

    /** Attempts of the start-up sweep while Docker (the socket proxy) is not reachable yet. */
    static final int START_ATTEMPTS = 5;

    static final Duration START_RETRY = Duration.ofSeconds(2);

    /** Before the worker agent, which runs in the default (last) phase. */
    static final int PHASE = SmartLifecycle.DEFAULT_PHASE - 1;

    private static final Logger log = LoggerFactory.getLogger(ContainerSweeper.class);

    private final K6ContainerRunner runner;
    private final Clock clock;
    private final Duration startRetry;
    private volatile Thread thread;

    public ContainerSweeper(K6ContainerRunner runner, Clock clock) {
        this(runner, clock, START_RETRY);
    }

    ContainerSweeper(K6ContainerRunner runner, Clock clock, Duration startRetry) {
        this.runner = runner;
        this.clock = clock;
        this.startRetry = startRetry;
    }

    @Override
    public synchronized void start() {
        if (thread != null) {
            return;
        }
        removeOwnLeftovers();
        thread = Thread.ofVirtual().name("k6-container-sweeper").start(this::loop);
    }

    @Override
    public synchronized void stop() {
        Thread running = thread;
        thread = null;
        if (running != null) {
            running.interrupt();
        }
    }

    @Override
    public boolean isRunning() {
        return thread != null;
    }

    @Override
    public int getPhase() {
        return PHASE;
    }

    /** Never fails the start: a worker without Docker reports every segment as "Cannot start k6". */
    void removeOwnLeftovers() {
        for (int attempt = 1; ; attempt++) {
            try {
                int removed = runner.removeOwnLeftovers();
                if (removed > 0) {
                    log.warn("Removed {} k6 container(s) left over from an earlier start of this worker", removed);
                }
                return;
            } catch (RuntimeException e) {
                if (attempt >= START_ATTEMPTS) {
                    log.warn("Could not look for leftover k6 containers ({}); the regular sweep will remove them "
                            + "once they are stale", e.getMessage());
                    return;
                }
                try {
                    Thread.sleep(startRetry);
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    return;
                }
            }
        }
    }

    void sweepOnce() {
        try {
            runner.removeStale(clock.instant(), ENDED_FOR, OVERDUE_BY);
        } catch (RuntimeException e) {
            log.warn("Could not sweep k6 containers: {}", e.getMessage());
        }
    }

    private void loop() {
        while (!Thread.currentThread().isInterrupted()) {
            try {
                Thread.sleep(INTERVAL);
            } catch (InterruptedException e) {
                return;
            }
            sweepOnce();
        }
    }
}
