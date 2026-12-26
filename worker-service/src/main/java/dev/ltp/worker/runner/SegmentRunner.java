package dev.ltp.worker.runner;

import dev.ltp.common.protocol.WorkerProtocol.Assign;
import java.time.Duration;
import java.util.OptionalInt;

/** Starts, waits for, stops and removes the k6 container of one segment ({@link K6ContainerRunner}). */
public interface SegmentRunner {

    /** Makes sure the k6 image is there; may take a while on the first call. */
    void prepare();

    K6Segment start(Assign assign, String script);

    /** Waits up to {@code timeout} for k6 to exit: its exit code, or empty if it still runs. */
    OptionalInt awaitExit(K6Segment segment, Duration timeout) throws InterruptedException;

    /** Stops k6: SIGTERM, then SIGKILL after {@code grace}. */
    void stop(K6Segment segment, Duration grace);

    /**
     * What k6 reported as errors, for the user (script line and message), or {@code null} if nothing. Call it before
     * {@link #remove}. Never fails: a log that cannot be read is no reason to change how the run ended.
     */
    String errorLines(K6Segment segment);

    /** Removes the container and its files. Safe to call more than once. */
    void remove(K6Segment segment);
}
