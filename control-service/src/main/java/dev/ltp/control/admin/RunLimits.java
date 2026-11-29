package dev.ltp.control.admin;

import java.math.BigDecimal;
import java.util.Objects;

/**
 * The limits every run must respect (US-22, NFR-06) and the resources of each of its k6 containers
 * (US-08, NFR-05), set by an administrator in the {@code settings} table. Defaults: 1 000 requests/s,
 * 30 min, 1 CPU and 512 MB.
 *
 * @param maxRps most HTTP requests per second of one run, over all its workers; k6 enforces it at run
 *     time ({@code --rps}), and an arrival-rate profile above it is refused before the start
 * @param maxDurationSec longest duration of one run in seconds
 * @param k6Cpus CPUs of each k6 container (Docker {@code NanoCpus}), at most two decimals
 * @param k6MemoryMb memory of each k6 container in MB, swap included
 */
public record RunLimits(int maxRps, int maxDurationSec, BigDecimal k6Cpus, int k6MemoryMb) {

    public static final int MIN_RPS = 1;
    public static final int MAX_RPS = 100_000;
    public static final int MIN_DURATION_SEC = 10;
    public static final int MAX_DURATION_SEC = 86_400;
    public static final String MIN_K6_CPUS = "0.1";
    public static final String MAX_K6_CPUS = "16";
    public static final int MIN_K6_MEMORY_MB = 128;
    public static final int MAX_K6_MEMORY_MB = 65_536;

    public RunLimits {
        if (maxRps < MIN_RPS || maxRps > MAX_RPS) {
            throw new IllegalArgumentException("maxRps out of range: " + maxRps);
        }
        if (maxDurationSec < MIN_DURATION_SEC || maxDurationSec > MAX_DURATION_SEC) {
            throw new IllegalArgumentException("maxDurationSec out of range: " + maxDurationSec);
        }
        Objects.requireNonNull(k6Cpus, "k6Cpus");
        if (k6Cpus.compareTo(new BigDecimal(MIN_K6_CPUS)) < 0
                || k6Cpus.compareTo(new BigDecimal(MAX_K6_CPUS)) > 0
                || k6Cpus.stripTrailingZeros().scale() > 2) {
            throw new IllegalArgumentException("k6Cpus out of range: " + k6Cpus);
        }
        if (k6MemoryMb < MIN_K6_MEMORY_MB || k6MemoryMb > MAX_K6_MEMORY_MB) {
            throw new IllegalArgumentException("k6MemoryMb out of range: " + k6MemoryMb);
        }
        // 1.50 and 1.5 are the same limit; keep one form so equals and the stored text agree
        k6Cpus = k6Cpus.stripTrailingZeros();
        if (k6Cpus.scale() < 0) {
            k6Cpus = k6Cpus.setScale(0);
        }
    }
}
