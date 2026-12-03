package dev.ltp.control.run;

/**
 * Run states (US-03, US-04). QUEUED: saved, segments assigned, not every worker has started k6 yet;
 * RUNNING: every segment has started; CANCELLING: a user pressed Cancel, the workers are stopping k6;
 * COMPLETED: every segment finished normally; FAILED: something went wrong, the run names the reason;
 * CANCELLED: every worker stopped k6 after Cancel (or did not confirm in time, which the run names).
 * Allowed changes: {@link RunTransitions}.
 */
public enum RunStatus {
    QUEUED,
    RUNNING,
    CANCELLING,
    COMPLETED,
    FAILED,
    CANCELLED;

    /** The run still occupies its workers. */
    public boolean isActive() {
        return this == QUEUED || this == RUNNING || this == CANCELLING;
    }
}
