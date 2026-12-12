package dev.ltp.control.regression;

/** How a run did against one threshold rule (US-13). */
public enum RuleStatus {
    /** The run's value is within the limit. */
    PASS,
    /** Outside the limit, but not yet on enough consecutive runs to fail (US-14); not produced before US-14. */
    WARN,
    /** Outside the limit. */
    FAIL
}
