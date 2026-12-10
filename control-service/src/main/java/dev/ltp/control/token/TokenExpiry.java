package dev.ltp.control.token;

import java.time.Duration;
import java.time.Instant;

/** How long a new API token lives: 30, 90 (the default) or 365 days, or until it is revoked. */
public enum TokenExpiry {
    DAYS_30(30),
    DAYS_90(90),
    DAYS_365(365),
    NEVER(0);

    private final int days;

    TokenExpiry(int days) {
        this.days = days;
    }

    /** When a token created at {@code createdAt} expires; null for {@link #NEVER}. */
    Instant expiresAt(Instant createdAt) {
        return this == NEVER ? null : createdAt.plus(Duration.ofDays(days));
    }
}
