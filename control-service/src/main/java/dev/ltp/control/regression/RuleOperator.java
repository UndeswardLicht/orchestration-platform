package dev.ltp.control.regression;

/** Which side of the limit a run's value must be on (US-12). */
public enum RuleOperator {
    /** At most the limit; the limit is the baseline plus the tolerance. */
    LTE("<="),
    /** At least the limit; the limit is the baseline minus the tolerance. */
    GTE(">=");

    private final String symbol;

    RuleOperator(String symbol) {
        this.symbol = symbol;
    }

    /** {@code <=} or {@code >=}, as written in a condition. */
    public String symbol() {
        return symbol;
    }
}
