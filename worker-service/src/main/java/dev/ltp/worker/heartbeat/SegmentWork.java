package dev.ltp.worker.heartbeat;

import dev.ltp.common.protocol.WorkerProtocol.Command;
import dev.ltp.common.protocol.WorkerProtocol.WorkerStatus;
import dev.ltp.worker.registration.Registration;
import java.util.List;
import org.slf4j.LoggerFactory;

/**
 * What the worker is doing, as reported in every heartbeat, and what it does with the commands in the
 * answer (US-03). {@link dev.ltp.worker.runner.SegmentExecutor} runs k6 segments.
 */
public interface SegmentWork {

    /** What a heartbeat reports: ONLINE without a segment, or BUSY with the segment whose k6 runs. */
    record State(WorkerStatus status, Long activeSegment) {

        public static final State IDLE = new State(WorkerStatus.ONLINE, null);
    }

    State state();

    /** Handles the commands of one heartbeat answer; never blocks for long. */
    void handle(List<Command> commands, Registration registration);

    /** Called once at start-up, off the heartbeat thread (for example to pull the k6 image). */
    default void prepare() {}

    /** {@code listener} runs whenever {@link #state()} changes, so the next heartbeat goes out at once. */
    default void onStateChange(Runnable listener) {}

    /** Runs nothing and ignores commands; for tests of registration and heartbeats only. */
    SegmentWork NONE = new SegmentWork() {
        @Override
        public State state() {
            return State.IDLE;
        }

        @Override
        public void handle(List<Command> commands, Registration registration) {
            if (!commands.isEmpty()) {
                LoggerFactory.getLogger(SegmentWork.class).warn("Ignoring {} command(s)", commands.size());
            }
        }
    };
}
