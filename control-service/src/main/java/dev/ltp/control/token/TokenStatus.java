package dev.ltp.control.token;

/** Whether an API token still signs in: only {@link #ACTIVE} ones do. */
public enum TokenStatus {
    ACTIVE,
    EXPIRED,
    REVOKED
}
