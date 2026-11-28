package dev.ltp.control.run;

/**
 * States of one segment (US-03). ASSIGNED: given to a worker, which has not started k6 yet; RUNNING:
 * k6 runs; FINISHED: k6 ended normally; FAILED: k6 failed, could not start, the worker was lost, or the
 * run failed for another reason. Allowed changes: {@link RunTransitions}.
 */
public enum SegmentStatus {
    ASSIGNED,
    RUNNING,
    FINISHED,
    FAILED;

    /** The segment still occupies its worker. */
    public boolean isActive() {
        return this == ASSIGNED || this == RUNNING;
    }
}
