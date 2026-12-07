package dev.ltp.control.target;

import java.security.SecureRandom;
import java.util.Base64;

/**
 * The proof of ownership the platform issues for a target (US-21): 32 random bytes as 43 base64url
 * characters, and where the owner publishes them.
 */
final class TargetToken {

    /** The file: {@code http(s)://<host>/.well-known/ltp-verification/<token>}, its content the token. */
    static final String FILE_PATH = "/.well-known/ltp-verification/";

    /** The DNS name of the TXT record: {@code _ltp-challenge.<host>}. */
    static final String DNS_PREFIX = "_ltp-challenge.";

    /** The TXT record's value: {@code ltp-verify=<token>}. */
    static final String TXT_PREFIX = "ltp-verify=";

    private static final SecureRandom RANDOM = new SecureRandom();

    private TargetToken() {}

    static String generate() {
        byte[] bytes = new byte[32];
        RANDOM.nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    static String filePath(String token) {
        return FILE_PATH + token;
    }

    static String dnsName(String host) {
        return DNS_PREFIX + host;
    }

    static String txtValue(String token) {
        return TXT_PREFIX + token;
    }
}
