package dev.ltp.control.regression;

/** How a rule's tolerance is read (US-12). */
public enum ToleranceType {
    /** Percent of the baseline value. */
    PERCENT,
    /** In the metric's own unit: ms, requests per second, or percentage points for the error rate. */
    ABSOLUTE
}
