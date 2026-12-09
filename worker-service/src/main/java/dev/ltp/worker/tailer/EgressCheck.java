package dev.ltp.worker.tailer;

import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Tells whether a request that k6 reported went to the run's verified target host (T-06).
 *
 * <p>k6 tags every request point with the {@code url} it called (system tag {@code url}). This class reads
 * the host from that value and compares it with the host the Control Service allowed for the run. Same
 * host on another port or scheme is allowed; a sub-domain, the IP address of the host, or a redirect to
 * another host is not.
 *
 * <p>Checked metrics: {@code http_reqs} (one point per HTTP request, redirects included), {@code
 * ws_sessions} (one per WebSocket connection) and {@code grpc_req_duration} (one per gRPC call, whose url
 * is {@code host:port/package.Service/Method} without a scheme).
 *
 * <p>Known gap (accepted, URL-only decision): when the script sets a request's {@code name} tag, k6 writes
 * that name into {@code url} too. A name that is not an absolute URL cannot be checked and is let through,
 * and a name can claim the verified host for a request that went elsewhere. The {@code hosts} option
 * changes where a host name resolves without changing the url. Both need the remote IP to detect, which
 * this check does not use.
 */
public final class EgressCheck {

    static final String HTTP_REQS = "http_reqs";
    static final String WS_SESSIONS = "ws_sessions";
    static final String GRPC_REQ_DURATION = "grpc_req_duration";

    /** Metrics with one point per request or connection, whose {@code url} tag says where it went. */
    public static final Set<String> REQUEST_METRICS = Set.of(HTTP_REQS, WS_SESSIONS, GRPC_REQ_DURATION);

    /**
     * Longest host reported: a DNS name has at most 253 characters, and the Control Service refuses longer
     * values. A {@code name} tag can be any text, so a longer one is cut.
     */
    static final int MAX_HOST = 253;

    /** {@code scheme://authority…}; the authority ends at the first {@code /}, {@code ?} or {@code #}. */
    private static final Pattern ABSOLUTE_URL = Pattern.compile("^[A-Za-z][A-Za-z0-9+.-]*://([^/?#]*)");

    private final String allowedHost;

    /** @param allowedHost the run's verified host, e.g. {@code demo-target} or {@code 203.0.113.10} */
    public EgressCheck(String allowedHost) {
        this.allowedHost = normalize(allowedHost);
    }

    public String allowedHost() {
        return allowedHost;
    }

    /**
     * The host of a request that did not go to the allowed host, or empty if it did or if the url tells no
     * host (a {@code name} tag that is not a URL).
     */
    public Optional<String> foreignHost(String metric, String url) {
        return host(metric, url).filter(host -> !host.equals(allowedHost));
    }

    /** The lower-case host of a k6 {@code url} tag, without user-info, port or trailing dot. */
    static Optional<String> host(String metric, String url) {
        if (url == null || url.isBlank()) {
            return Optional.empty();
        }
        String authority;
        Matcher absolute = ABSOLUTE_URL.matcher(url);
        if (absolute.find()) {
            authority = absolute.group(1);
        } else if (GRPC_REQ_DURATION.equals(metric)) {
            int slash = url.indexOf('/');
            authority = slash < 0 ? url : url.substring(0, slash);
        } else {
            return Optional.empty();
        }
        // k6 writes user-info as ****:****@
        authority = authority.substring(authority.lastIndexOf('@') + 1);
        String host;
        if (authority.startsWith("[")) {
            int end = authority.indexOf(']');
            host = end < 0 ? authority.substring(1) : authority.substring(1, end);
        } else {
            int colon = authority.lastIndexOf(':');
            host = colon < 0 ? authority : authority.substring(0, colon);
        }
        host = normalize(host);
        if (host.length() > MAX_HOST) {
            host = host.substring(0, MAX_HOST);
        }
        return host.isEmpty() ? Optional.empty() : Optional.of(host);
    }

    private static String normalize(String host) {
        String lower = host.strip().toLowerCase(Locale.ROOT);
        return lower.endsWith(".") ? lower.substring(0, lower.length() - 1) : lower;
    }
}
