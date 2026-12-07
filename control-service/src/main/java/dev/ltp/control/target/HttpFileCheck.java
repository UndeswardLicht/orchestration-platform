package dev.ltp.control.target;

import java.io.IOException;
import java.net.ConnectException;
import java.net.URI;
import java.net.UnknownHostException;
import java.net.http.HttpTimeoutException;
import java.nio.channels.UnresolvedAddressException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import javax.net.ssl.SSLException;
import org.springframework.stereotype.Component;

/**
 * The file method of US-21: {@code https://<host>/.well-known/ltp-verification/<token>} (port 443), and if
 * that fails {@code http://<host>/...} (port 80), must answer 200 with the token as its content (surrounding
 * white space ignored). Only the standard ports, so whoever controls the host's web server proves control
 * of the host, not just of some service on it.
 *
 * <p>The error says what came back for each scheme (status, redirect, wrong content, no connection) but
 * never repeats the content, so the check cannot be used to read pages of other hosts.
 */
@Component
class HttpFileCheck {

    private final WellKnownFetcher fetcher;

    HttpFileCheck(WellKnownFetcher fetcher) {
        this.fetcher = fetcher;
    }

    CheckResult check(String host, String token) {
        List<String> problems = new ArrayList<>();
        for (String scheme : List.of("https", "http")) {
            String problem = probe(URI.create(scheme + "://" + host + TargetToken.filePath(token)), token);
            if (problem == null) {
                return CheckResult.found(VerificationMethod.HTTP);
            }
            problems.add(scheme.toUpperCase(Locale.ROOT) + ": " + problem);
        }
        return CheckResult.notFound(String.join("; ", problems));
    }

    /** Null when the token was found, else what was found instead. */
    private String probe(URI uri, String token) {
        WellKnownFetcher.Response response;
        try {
            response = fetcher.get(uri);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return "check interrupted";
        } catch (IOException e) {
            return describe(e);
        }
        int status = response.status();
        if (status >= 300 && status < 400) {
            return "redirect (status " + status + ") not followed; serve the file at this address";
        }
        if (status != 200) {
            return "status " + status;
        }
        if (response.tooLarge()) {
            return "the file is longer than " + WellKnownFetcher.MAX_BODY + " bytes, so it is not the token";
        }
        if (!new String(response.body(), StandardCharsets.UTF_8).strip().equals(token)) {
            return "the file does not contain this target's token";
        }
        return null;
    }

    static String describe(IOException e) {
        for (Throwable cause = e; cause != null; cause = cause.getCause()) {
            if (cause instanceof HttpTimeoutException) {
                return "no answer within " + JdkWellKnownFetcher.TIMEOUT.toSeconds() + " s";
            }
            if (cause instanceof UnresolvedAddressException || cause instanceof UnknownHostException) {
                return "host name not found";
            }
            if (cause instanceof SSLException) {
                return "TLS failed (certificate not trusted or no HTTPS on port 443)";
            }
        }
        for (Throwable cause = e; cause != null; cause = cause.getCause()) {
            if (cause instanceof ConnectException) {
                return "connection refused or unreachable";
            }
        }
        return "connection failed";
    }
}
