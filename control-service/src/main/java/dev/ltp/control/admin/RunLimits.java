package dev.ltp.control.admin;

/**
 * The limits every run must respect (US-22, NFR-06), set by an administrator in the {@code settings}
 * table. Defaults: 1 000 requests/s and 30 min.
 *
 * @param maxRps most HTTP requests per second of one run, over all its workers; k6 enforces it at run
 *     time ({@code --rps}), and an arrival-rate profile above it is refused before the start
 * @param maxDurationSec longest duration of one run in seconds
 */
public record RunLimits(int maxRps, int maxDurationSec) {

    public static final int MIN_RPS = 1;
    public static final int MAX_RPS = 100_000;
    public static final int MIN_DURATION_SEC = 10;
    public static final int MAX_DURATION_SEC = 86_400;

    public RunLimits {
        if (maxRps < MIN_RPS || maxRps > MAX_RPS) {
            throw new IllegalArgumentException("maxRps out of range: " + maxRps);
        }
        if (maxDurationSec < MIN_DURATION_SEC || maxDurationSec > MAX_DURATION_SEC) {
            throw new IllegalArgumentException("maxDurationSec out of range: " + maxDurationSec);
        }
    }
}
