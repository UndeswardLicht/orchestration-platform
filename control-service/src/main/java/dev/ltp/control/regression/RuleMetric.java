package dev.ltp.control.regression;

/**
 * The numbers of a run's summary a threshold rule can check (US-12). Percentiles come from the merged
 * t-digest of every worker, never from averaged percentiles; the warm-up seconds are left out of all of them.
 */
public enum RuleMetric {
    /** 95th percentile of the response time, ms. */
    P95("p95", "ms"),
    /** 99th percentile of the response time, ms. */
    P99("p99", "ms"),
    /** Mean response time, ms. */
    AVG("avg", "ms"),
    /** Share of failed requests; tolerances are in percentage points. */
    ERROR_RATE("error rate", "pp"),
    /** Requests per second. */
    RPS("rps", "req/s");

    private final String label;
    private final String absoluteUnit;

    RuleMetric(String label, String absoluteUnit) {
        this.label = label;
        this.absoluteUnit = absoluteUnit;
    }

    /** How the metric reads in a condition, e.g. {@code p95} or {@code error rate}. */
    public String label() {
        return label;
    }

    /** Unit of an {@link ToleranceType#ABSOLUTE} tolerance: {@code ms}, {@code req/s} or {@code pp}. */
    public String absoluteUnit() {
        return absoluteUnit;
    }
}
