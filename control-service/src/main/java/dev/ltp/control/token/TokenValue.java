package dev.ltp.control.token;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.util.HexFormat;
import java.util.regex.Pattern;

/**
 * The text of an API token (US-24): {@code ltp_} and 32 random bytes in base62, always 43 characters, so a
 * token is 47 characters long, easy to spot in a leaked file and safe in a shell or a URL. The database keeps
 * only its SHA-256 (32 random bytes need no slow, salted hash) and its prefix, {@code ltp_} and the first 8
 * characters, which is the only part that may appear in a log, the audit or the token list.
 */
final class TokenValue {

    static final String START = "ltp_";

    /** Characters of the random part after {@value #START}: 62^43 > 2^256. */
    static final int RANDOM_LENGTH = 43;

    /** {@value #START} and 8 characters. */
    static final int PREFIX_LENGTH = START.length() + 8;

    static final Pattern FORMAT = Pattern.compile("^ltp_[0-9A-Za-z]{43}$");

    private static final char[] BASE62 = "0123456789ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz".toCharArray();

    private static final SecureRandom RANDOM = new SecureRandom();

    private TokenValue() {}

    static String generate() {
        byte[] bytes = new byte[32];
        RANDOM.nextBytes(bytes);
        return START + base62(bytes);
    }

    /** True when the text has a token's shape; anything else is refused without a database lookup. */
    static boolean looksLikeToken(String text) {
        return text != null && FORMAT.matcher(text).matches();
    }

    /** Lower-case hex SHA-256 of the UTF-8 bytes: what {@code api_tokens.token_hash} stores. */
    static String hash(String token) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(token.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 is part of every JDK", e);
        }
    }

    static String prefix(String token) {
        return token.substring(0, PREFIX_LENGTH);
    }

    /** The 32 bytes as an unsigned number in base62, left-padded with '0' to {@value #RANDOM_LENGTH} characters. */
    static String base62(byte[] bytes) {
        byte[] number = bytes.clone();
        char[] out = new char[RANDOM_LENGTH];
        for (int position = RANDOM_LENGTH - 1; position >= 0; position--) {
            // Long division of the big-endian number by 62; the remainder is the next digit from the right
            int remainder = 0;
            for (int i = 0; i < number.length; i++) {
                int value = (remainder << 8) | (number[i] & 0xff);
                number[i] = (byte) (value / 62);
                remainder = value % 62;
            }
            out[position] = BASE62[remainder];
        }
        return new String(out);
    }
}
