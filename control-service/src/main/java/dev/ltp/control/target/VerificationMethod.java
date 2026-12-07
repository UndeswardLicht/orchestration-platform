package dev.ltp.control.target;

/** How a target's owner proved control of the host (US-21). Stored as text in {@code targets.verified_by_method}. */
public enum VerificationMethod {
    /** The token as a file at {@code /.well-known/ltp-verification/<token>}, over HTTPS (443) or HTTP (80). */
    HTTP,
    /** The TXT record {@code _ltp-challenge.<host>} = {@code ltp-verify=<token>}. */
    DNS
}
