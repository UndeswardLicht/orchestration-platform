package dev.ltp.control.run;

/**
 * States of one segment (US-03, US-04, US-07). ASSIGNED: given to a worker, which has not started k6 yet;
 * RUNNING: k6 runs; FINISHED: k6 ended normally; FAILED: k6 failed, could not start, the worker was lost,
 * or the run failed for another reason; CANCELLED: the run was cancelled and the worker stopped k6 (or
 * did not confirm in time); LOST: its worker was lost so close to the run's planned end that it was not
 * reissued (US-07), so this part of the load ended early. A segment of a CANCELLING run stays ASSIGNED or RUNNING until its worker
 * confirms, so the worker gets no other run while its container is still being stopped. Allowed
 * changes: {@link RunTransitions}.
 */
public enum SegmentStatus {
    ASSIGNED,
    RUNNING,
    FINISHED,
    FAILED,
    CANCELLED,
    LOST;

    /** The segment still occupies its worker. */
    public boolean isActive() {
        return this == ASSIGNED || this == RUNNING;
    }
}
