package dev.ltp.worker.runner;

import dev.ltp.common.protocol.WorkerProtocol.Assign;
import java.time.Duration;

/** Starts, waits for, stops and removes the k6 container of one segment ({@link K6ContainerRunner}). */
public interface SegmentRunner {

    /** Makes sure the k6 image is there; may take a while on the first call. */
    void prepare();

    K6Segment start(Assign assign, String script);

    /** Waits for k6 to exit and returns its exit code. */
    int awaitExit(K6Segment segment, Duration timeout) throws InterruptedException;

    /** Stops k6: SIGTERM, then SIGKILL after {@code grace}. */
    void stop(K6Segment segment, Duration grace);

    /** Removes the container and its files. Safe to call more than once. */
    void remove(K6Segment segment);
}
