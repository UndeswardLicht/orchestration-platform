package dev.ltp.control.regression;

/**
 * The numbers of a run's stored summary that threshold rules check (US-12, US-13), in the summary's units:
 * ms for the percentiles and the mean, requests per second, and the error rate as a share from 0 to 1. A
 * value is {@code null} when the run measured nothing it could come from.
 *
 * @param requests requests that ended in the run's steady window
 */
public record Measured(Double p95, Double p99, Double mean, Double rps, Double errorRate, long requests) {

    /** A run without a stored summary. */
    public static final Measured NONE = new Measured(null, null, null, null, null, 0);

    /** The value a rule on {@code metric} checks, or {@code null}. */
    public Double value(RuleMetric metric) {
        return switch (metric) {
            case P95 -> p95;
            case P99 -> p99;
            case AVG -> mean;
            case ERROR_RATE -> errorRate;
            case RPS -> rps;
        };
    }
}
