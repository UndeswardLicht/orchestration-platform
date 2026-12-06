package dev.ltp.control.live;

import dev.ltp.control.auth.Role;
import dev.ltp.control.config.ApiException;
import java.time.Duration;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import org.springframework.context.SmartLifecycle;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

/**
 * Serving layer of the live view (US-09): the open streams of this instance, per run and for the overview.
 * The processor publishes once; every subscriber gets the event in its own queue, rendered for its role.
 *
 * <p>Limits: at most {@value #MAX_SUBSCRIBERS} open streams per instance (503 beyond, so the browser falls
 * back to reading); a stream lasts at most {@link #STREAM_TIMEOUT} and is then reopened by the browser with
 * {@code Last-Event-ID}. A comment line every 15 s keeps proxies from closing idle streams. On shutdown every
 * stream is closed first, so graceful shutdown does not wait for them.
 */
@Component
class LiveHub implements SmartLifecycle {

    static final int MAX_SUBSCRIBERS = 1000;

    static final Duration STREAM_TIMEOUT = Duration.ofMinutes(30);

    private final Map<Long, Set<Subscriber>> runs = new ConcurrentHashMap<>();
    private final Set<Subscriber> overview = ConcurrentHashMap.newKeySet();
    private final AtomicInteger open = new AtomicInteger();
    private volatile boolean running;

    /** A new stream of the run's events; events queue until {@link Subscriber#start}. */
    Subscriber openRun(long runId, Role role) {
        reserve();
        Subscriber subscriber = new Subscriber(new SseEmitter(STREAM_TIMEOUT.toMillis()), role, s -> remove(runId, s));
        runs.computeIfAbsent(runId, k -> ConcurrentHashMap.newKeySet()).add(subscriber);
        return subscriber;
    }

    /** A new stream of overview snapshots; events queue until {@link Subscriber#start}. */
    Subscriber openOverview(Role role) {
        reserve();
        Subscriber subscriber = new Subscriber(new SseEmitter(STREAM_TIMEOUT.toMillis()), role, this::removeOverview);
        overview.add(subscriber);
        return subscriber;
    }

    void publishRun(long runId, LiveEvent event) {
        runs.getOrDefault(runId, Set.of()).forEach(subscriber -> subscriber.offer(event));
    }

    /** Ends every stream of the run once its queued events are written (the run ended, its summary is out). */
    void completeRun(long runId) {
        runs.getOrDefault(runId, Set.of()).forEach(Subscriber::complete);
    }

    void publishOverview(LiveEvent event) {
        overview.forEach(subscriber -> subscriber.offer(event));
    }

    boolean hasRunSubscribers(long runId) {
        return !runs.getOrDefault(runId, Set.of()).isEmpty();
    }

    boolean hasOverviewSubscribers() {
        return !overview.isEmpty();
    }

    int openStreams() {
        return open.get();
    }

    /** Takes the stream off the hub; called when it ends for any reason. */
    void remove(long runId, Subscriber subscriber) {
        Set<Subscriber> subscribers = runs.get(runId);
        if (subscribers != null && subscribers.remove(subscriber)) {
            open.decrementAndGet();
            runs.computeIfPresent(runId, (k, set) -> set.isEmpty() ? null : set);
        }
    }

    void removeOverview(Subscriber subscriber) {
        if (overview.remove(subscriber)) {
            open.decrementAndGet();
        }
    }

    @Scheduled(fixedRate = 15_000, initialDelay = 15_000)
    void ping() {
        runs.values().forEach(set -> set.forEach(Subscriber::ping));
        overview.forEach(Subscriber::ping);
    }

    private void reserve() {
        if (open.incrementAndGet() > MAX_SUBSCRIBERS) {
            open.decrementAndGet();
            throw ApiException.unavailable("Too many live streams are open (at most " + MAX_SUBSCRIBERS
                    + "). Reload the page later; until then it shows the values as they were read.");
        }
    }

    @Override
    public void start() {
        running = true;
    }

    /** Closes every stream before the web server's graceful shutdown waits for open requests. */
    @Override
    public void stop() {
        running = false;
        runs.values().forEach(set -> set.forEach(Subscriber::close));
        overview.forEach(Subscriber::close);
    }

    @Override
    public boolean isRunning() {
        return running;
    }
}
