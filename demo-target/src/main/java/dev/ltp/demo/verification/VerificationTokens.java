package dev.ltp.demo.verification;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.SequencedSet;
import java.util.regex.Pattern;

/**
 * The verification tokens the Demo Target publishes (US-21). Its operator (the smoke test, the QA script, a
 * person) adds the token the platform issued for {@code demo-target} through the admin API, as the owner of a
 * real host would upload the file. Kept in memory: after a restart the target is still verified on the
 * platform (verification does not expire), and a re-check needs the token published again.
 *
 * <p>Several tokens may be published (a host deleted and added again gets a new token); the oldest is
 * dropped beyond {@value #MAX}.
 */
public class VerificationTokens {

    static final int MAX = 16;

    /** The platform's tokens: 43 base64url characters. */
    static final Pattern TOKEN = Pattern.compile("[A-Za-z0-9_-]{43}");

    private final SequencedSet<String> tokens = new LinkedHashSet<>();

    public static boolean isWellFormed(String token) {
        return token != null && TOKEN.matcher(token).matches();
    }

    public synchronized void publish(String token) {
        if (!isWellFormed(token)) {
            throw new IllegalArgumentException("not a verification token");
        }
        tokens.remove(token);
        tokens.addLast(token);
        while (tokens.size() > MAX) {
            tokens.removeFirst();
        }
    }

    public synchronized boolean isPublished(String token) {
        return tokens.contains(token);
    }

    public synchronized List<String> all() {
        return new ArrayList<>(tokens);
    }

    public synchronized void clear() {
        tokens.clear();
    }
}
