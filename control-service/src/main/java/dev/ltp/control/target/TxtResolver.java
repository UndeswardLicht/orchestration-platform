package dev.ltp.control.target;

import java.util.List;

/**
 * Reads DNS TXT records (US-21). The real implementation is {@link JndiTxtResolver}; tests replace it.
 */
public interface TxtResolver {

    /** Thrown when the lookup itself failed (no answer from the DNS server), as opposed to "no record". */
    final class LookupFailed extends Exception {

        public LookupFailed(String message, Throwable cause) {
            super(message, cause);
        }
    }

    /** The TXT values at {@code name}, each with its character strings joined; empty when there are none. */
    List<String> txt(String name) throws LookupFailed;
}
