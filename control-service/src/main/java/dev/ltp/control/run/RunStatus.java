package dev.ltp.control.run;

/**
 * Run states (US-03). QUEUED: saved, segments assigned, not every worker has started k6 yet; RUNNING:
 * every segment has started; COMPLETED: every segment finished normally; FAILED: something went wrong,
 * the run names the reason. Allowed changes: {@link RunTransitions}. Cancel states arrive with US-04.
 */
public enum RunStatus {
    QUEUED,
    RUNNING,
    COMPLETED,
    FAILED;

    /** The run still occupies its workers. */
    public boolean isActive() {
        return this == QUEUED || this == RUNNING;
    }
}
