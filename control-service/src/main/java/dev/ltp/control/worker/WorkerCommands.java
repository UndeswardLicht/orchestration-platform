package dev.ltp.control.worker;

import dev.ltp.common.protocol.WorkerProtocol.Command;
import java.util.List;

/**
 * Decides which commands a heartbeat answer carries (ASSIGN, CANCEL). Implemented by the run package
 * (US-03), so this package does not depend on runs.
 */
public interface WorkerCommands {

    /**
     * Called for every heartbeat, after the heartbeat itself was recorded.
     *
     * @param reported what the worker says it is (ONLINE or BUSY)
     * @param activeSegment the segment whose k6 container the worker runs, or {@code null}
     */
    List<Command> onHeartbeat(long workerId, WorkerStatus reported, Long activeSegment);
}
