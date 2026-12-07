package dev.ltp.control.target;

import java.io.IOException;
import java.net.URI;

/**
 * Fetches the verification file from a host (US-21). The real implementation is {@link JdkWellKnownFetcher};
 * tests replace it, so they never depend on the network.
 */
public interface WellKnownFetcher {

    /** The longest content read; a longer file is not the token. */
    int MAX_BODY = 1024;

    /**
     * What came back: the status, and at most {@code MAX_BODY + 1} bytes of the content, so a longer file
     * shows as longer without being read whole.
     */
    record Response(int status, byte[] body) {

        boolean tooLarge() {
            return body.length > MAX_BODY;
        }
    }

    /**
     * One GET of {@code uri}, redirects not followed. Throws {@link java.net.http.HttpTimeoutException} when
     * there is no complete answer in time, and other {@link IOException}s when the host cannot be reached.
     */
    Response get(URI uri) throws IOException, InterruptedException;
}
