package dev.ltp.control.regression;

/**
 * The result of comparing a run with its scenario's baseline (US-13), one enum for the run, the verdict and
 * the quality gate (overview §10.1). {@link #PENDING} is only the run's state before its verdict is stored; the
 * stored verdict is one of the others and never changes (decision D-2 of 11 Dec).
 */
public enum Verdict {
    /** The run is going, or ended a moment ago and its verdict is being computed. */
    PENDING,
    /** Every threshold rule was kept. */
    PASS,
    /** A rule was broken but not yet on enough consecutive runs (US-14); not produced before US-14. */
    WARN,
    /** A threshold rule was broken. */
    FAIL,
    /** The scenario has no baseline, so there was nothing to compare with. */
    NO_BASELINE,
    /** The run did not COMPLETE, or it could not be compared (no requests measured, a value missing). */
    ERROR;

    /** Whether the verdict is the result of a comparison with the baseline, so it has rule results. */
    public boolean compared() {
        return this == PASS || this == WARN || this == FAIL;
    }
}
