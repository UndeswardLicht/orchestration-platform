package dev.ltp.control.run;

import dev.ltp.control.config.ApiException;
import java.net.URI;
import java.net.URISyntaxException;
import java.util.Locale;

/**
 * The base URL a run loads, passed to k6 as {@code BASE_URL} (US-03). Only {@code http} and {@code https},
 * no user name or password in the URL, no fragment. {@link #host()} is the lower-case host that the
 * ownership check works on (temporary allow-list now, verified targets with US-21).
 */
public record TargetUrl(String url, String host) {

    static final String FIELD = "targetUrl";
    static final int MAX_LENGTH = 2048;
    static final int MAX_HOST_LENGTH = 253;

    /** Parses and checks a URL from a request; a wrong one is a 400 that names the {@code targetUrl} field. */
    public static TargetUrl parse(String raw) {
        String url = raw == null ? "" : raw.strip();
        if (url.isEmpty()) {
            throw invalid("must not be blank");
        }
        if (url.length() > MAX_LENGTH) {
            throw invalid("must be at most " + MAX_LENGTH + " characters");
        }
        URI uri;
        try {
            uri = new URI(url);
        } catch (URISyntaxException e) {
            throw invalid("is not a valid URL");
        }
        String scheme = uri.getScheme() == null ? "" : uri.getScheme().toLowerCase(Locale.ROOT);
        if (!scheme.equals("http") && !scheme.equals("https")) {
            throw invalid("must start with http:// or https://");
        }
        if (uri.getHost() == null || uri.getHost().isEmpty()) {
            throw invalid("must name a host, for example http://demo-target:8090");
        }
        if (uri.getRawUserInfo() != null) {
            throw invalid("must not contain a user name or password");
        }
        if (uri.getRawFragment() != null) {
            throw invalid("must not contain a fragment (#...)");
        }
        String host = uri.getHost().toLowerCase(Locale.ROOT);
        if (host.length() > MAX_HOST_LENGTH) {
            throw invalid("host must be at most " + MAX_HOST_LENGTH + " characters");
        }
        // The scheme is stored in lower case, so the database check (^https?://) always holds
        return new TargetUrl(scheme + url.substring(scheme.length()), host);
    }

    private static ApiException invalid(String message) {
        return ApiException.badRequest(FIELD, message);
    }
}
