package dev.ltp.worker.heartbeat;

import dev.ltp.common.logging.Correlation;
import dev.ltp.common.protocol.WorkerProtocol.HeartbeatRequest;
import dev.ltp.common.protocol.WorkerProtocol.HeartbeatResponse;
import dev.ltp.common.protocol.WorkerProtocol.RegisterRequest;
import dev.ltp.common.protocol.WorkerProtocol.RegisterResponse;
import dev.ltp.worker.registration.ControlClient;
import dev.ltp.worker.registration.HostResources;
import dev.ltp.worker.registration.Registration;
import java.time.Duration;
import java.util.Optional;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.RestClientException;

/**
 * The worker's side of US-06: register with the registration token, then send a heartbeat every 2 s.
 * Each {@link #step()} does one call and says how long to wait before the next one; {@link
 * WorkerAgentRunner} runs the steps in a loop. Heartbeats report what the {@link SegmentWork} does and
 * hand it the commands of the answer (US-03); when its state changes (k6 started or ended), the next
 * heartbeat goes out at once.
 *
 * <ul>
 *   <li>Control Service not reachable: retry registering after 1, 2, 4, 5, 5, ... s, so a worker that
 *       started first is ONLINE within a few seconds of the Control Service.
 *   <li>Registration token refused (401): log an error, retry every 30 s.
 *   <li>Heartbeat refused (401/404: secret replaced, record gone): register again at once.
 *   <li>Other heartbeat errors: keep the registration and try again next interval; after 15 s without
 *       heartbeats the Control Service shows the worker LOST.
 * </ul>
 */
public class WorkerAgent {

    static final Duration WRONG_TOKEN_RETRY = Duration.ofSeconds(30);
    static final Duration MAX_RETRY = Duration.ofSeconds(5);

    private static final Logger log = LoggerFactory.getLogger(WorkerAgent.class);

    private final ControlClient control;
    private final String registrationToken;
    private final RegisterRequest identity;
    private final Duration heartbeatInterval;
    private final SegmentWork work;
    private final AtomicReference<Registration> registration = new AtomicReference<>();
    private final Semaphore wake = new Semaphore(0);
    private int failedAttempts;

    /** An agent that runs no segments (tests of registration and heartbeats). */
    public WorkerAgent(
            ControlClient control,
            String registrationToken,
            String name,
            String version,
            HostResources resources,
            Duration heartbeatInterval) {
        this(control, registrationToken, name, version, resources, heartbeatInterval, SegmentWork.NONE);
    }

    public WorkerAgent(
            ControlClient control,
            String registrationToken,
            String name,
            String version,
            HostResources resources,
            Duration heartbeatInterval,
            SegmentWork work) {
        this.control = control;
        this.registrationToken = registrationToken;
        this.identity = new RegisterRequest(name, version, resources.cpus(), resources.memMb());
        this.heartbeatInterval = heartbeatInterval;
        this.work = work;
        work.onStateChange(this::wakeUp);
    }

    /** Waits {@code pause}, or less if {@link #wakeUp()} is called meanwhile. */
    public void pause(Duration pause) throws InterruptedException {
        if (pause.isPositive()) {
            wake.tryAcquire(pause.toNanos(), TimeUnit.NANOSECONDS);
        }
        wake.drainPermits();
    }

    /** Sends the next heartbeat at once (the segment work changed). */
    public void wakeUp() {
        wake.release();
    }

    /** Pulls the k6 image and similar preparations; slow, so it runs off the heartbeat thread. */
    public void prepare() {
        work.prepare();
    }

    /**
     * One call to the Control Service; returns the pause before the next step. Each step is a unit of
     * work with its own correlation ID, which the call carries; a segment the heartbeat answer assigns
     * keeps it (SegmentExecutor).
     */
    public Duration step() {
        try (Correlation.Scope step = Correlation.begin()) {
            Registration current = registration.get();
            if (current == null) {
                return register();
            }
            try (Correlation.Scope worker = Correlation.put(Correlation.WORKER_ID, current.workerId())) {
                return heartbeat(current);
            }
        }
    }

    /** Tells the Control Service that this worker stops (OFFLINE). Never throws. */
    public void deregister() {
        Registration current = registration.getAndSet(null);
        if (current == null) {
            return;
        }
        try (Correlation.Scope step = Correlation.begin();
                Correlation.Scope worker = Correlation.put(Correlation.WORKER_ID, current.workerId())) {
            control.deregister(current);
            log.info("Deregistered worker {} from the Control Service", current.workerId());
        } catch (RestClientException e) {
            log.warn("Could not deregister worker {}: {}", current.workerId(), e.getMessage());
        }
    }

    public Optional<Registration> registration() {
        return Optional.ofNullable(registration.get());
    }

    private Duration register() {
        try {
            RegisterResponse response = control.register(identity, registrationToken);
            registration.set(new Registration(response.workerId(), response.workerSecret()));
            failedAttempts = 0;
            log.info(
                    "Registered as worker {} ('{}', {} CPUs, {} MB)",
                    response.workerId(),
                    identity.name(),
                    identity.cpus(),
                    identity.memMb());
            return heartbeatInterval;
        } catch (HttpClientErrorException.Unauthorized e) {
            log.error(
                    "The Control Service refused the registration token. Set LTP_WORKER_REGISTRATION_TOKEN to the "
                            + "value the Control Service uses. Trying again in {} s.",
                    WRONG_TOKEN_RETRY.toSeconds());
            return WRONG_TOKEN_RETRY;
        } catch (RestClientException e) {
            Duration retry = nextRetry();
            log.warn("Cannot register with the Control Service ({}). Trying again in {} s.", e.getMessage(), retry.toSeconds());
            return retry;
        }
    }

    private Duration heartbeat(Registration current) {
        try {
            SegmentWork.State state = work.state();
            HeartbeatResponse response =
                    control.heartbeat(current, new HeartbeatRequest(state.status(), state.activeSegment()));
            work.handle(response.commands(), current);
            return heartbeatInterval;
        } catch (HttpClientErrorException.Unauthorized | HttpClientErrorException.NotFound e) {
            log.warn("The Control Service no longer accepts worker {} ({}). Registering again.", current.workerId(), e.getStatusCode());
            registration.compareAndSet(current, null);
            return Duration.ZERO;
        } catch (RestClientException e) {
            log.warn("Heartbeat of worker {} failed: {}", current.workerId(), e.getMessage());
            return heartbeatInterval;
        }
    }

    private Duration nextRetry() {
        long seconds = 1L << Math.min(failedAttempts, 10);
        failedAttempts++;
        return Duration.ofSeconds(Math.min(seconds, MAX_RETRY.toSeconds()));
    }
}
