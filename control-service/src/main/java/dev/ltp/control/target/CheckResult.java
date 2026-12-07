package dev.ltp.control.target;

/**
 * The outcome of one ownership check (US-21): the method that found the token, or what was found instead.
 * The error never contains content read from the host, only what kind of answer came back.
 */
record CheckResult(VerificationMethod foundBy, String error) {

    static CheckResult found(VerificationMethod method) {
        return new CheckResult(method, null);
    }

    static CheckResult notFound(String error) {
        return new CheckResult(null, error);
    }

    boolean isFound() {
        return foundBy != null;
    }
}
