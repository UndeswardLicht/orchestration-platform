package dev.ltp.control.target;

import dev.ltp.control.config.ApiException;
import java.net.URI;
import java.net.URISyntaxException;
import java.util.Locale;
import java.util.regex.Pattern;

/**
 * The host a target stands for: a lower-case DNS name or IPv4 address, without scheme, port, path or user
 * info (US-21). Ownership is per exact host, so {@code api.example.com} and {@code www.api.example.com} are
 * two targets, while the port does not matter. A URL is accepted as input; only its host is kept.
 */
final class TargetHost {

    static final String FIELD = "host";
    static final int MAX_LENGTH = 253;

    /** Labels of 1–63 letters, digits and inner hyphens, separated by dots (RFC 1123). Stricter than the database check. */
    private static final Pattern HOST = Pattern.compile(
            "[a-z0-9]([a-z0-9-]{0,61}[a-z0-9])?(\\.[a-z0-9]([a-z0-9-]{0,61}[a-z0-9])?)*");

    private TargetHost() {}

    static String parse(String raw) {
        String text = raw == null ? "" : raw.strip();
        if (text.isEmpty()) {
            throw invalid("must not be blank");
        }
        if (text.contains("://")) {
            text = hostOfUrl(text);
        }
        String host = text.toLowerCase(Locale.ROOT);
        if (host.length() > MAX_LENGTH) {
            throw invalid("must be at most " + MAX_LENGTH + " characters");
        }
        if (host.startsWith("[") || host.indexOf(':') >= 0) {
            throw invalid("must be a host name or IPv4 address without port; IPv6 addresses are not supported");
        }
        if (!HOST.matcher(host).matches()) {
            throw invalid("must be a host name such as api.example.com or an IPv4 address, without scheme, port or path");
        }
        return host;
    }

    private static String hostOfUrl(String url) {
        try {
            URI uri = new URI(url);
            if (uri.getHost() == null || uri.getRawUserInfo() != null) {
                throw invalid("must be a host name such as api.example.com, or a URL with a host and no user name");
            }
            return uri.getHost();
        } catch (URISyntaxException e) {
            throw invalid("is not a valid host name or URL");
        }
    }

    private static ApiException invalid(String message) {
        return ApiException.badRequest(FIELD, message);
    }
}
