package dev.ltp.worker.runner;

import com.github.dockerjava.api.exception.DockerException;
import java.io.IOException;
import java.io.UncheckedIOException;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;

/**
 * Why the worker could not run a segment, in words for the user who started the run (T-15, R-3): what happened and
 * what to do, never a class name or a connection's address. The exception itself is in the worker's log, under
 * the run's id.
 */
final class PlainReasons {

    static final String TRY_AGAIN =
            "The script is not the cause: start the run again. If it repeats, ask an administrator to check this worker";

    private PlainReasons() {}

    /** The script did not arrive from the Control Service. */
    static String cannotLoadScript(RestClientException e) {
        return "Cannot load the script: the Control Service "
                + (e instanceof RestClientResponseException refused
                        ? "refused it (HTTP " + refused.getStatusCode().value() + ")"
                        : "did not answer this worker")
                + ". " + TRY_AGAIN;
    }

    /** k6 did not start. */
    static String cannotStart(RuntimeException e) {
        return "Cannot start k6: " + cause(e) + ". " + TRY_AGAIN;
    }

    /** k6 started, but the worker could not follow it any more. */
    static String lostTrack(RuntimeException e) {
        return "The worker could not follow k6 to its end: " + cause(e) + ". " + TRY_AGAIN;
    }

    /**
     * Seconds k6 measured that never reached the Control Service (DEF-17); {@code null} if none is missing.
     *
     * @param seconds how many
     */
    static String missingSeconds(long seconds) {
        if (seconds == 0) {
            return null;
        }
        return "k6 ran to its end, but " + (seconds == 1 ? "1 second" : seconds + " seconds")
                + " of its results did not reach the Control Service, so the results are not complete. Start the run again";
    }

    private static String cause(RuntimeException e) {
        if (e instanceof K6ImageException) {
            return e.getMessage();
        }
        if (e instanceof UncheckedIOException) {
            return "the worker could not write the script to its disk, which may be full";
        }
        for (Throwable t = e; t != null; t = t.getCause()) {
            if (t instanceof IOException) {
                return "Docker did not answer this worker";
            }
        }
        if (e instanceof DockerException refused) {
            return "Docker refused it (HTTP " + refused.getHttpStatus() + ")";
        }
        return "an unexpected error, which is in the worker's log";
    }

    /** The k6 image is not on the worker's Docker host and could not be downloaded. */
    static final class K6ImageException extends RuntimeException {
        K6ImageException(String image, Throwable cause) {
            super("the k6 image " + image + " is not on this worker and could not be downloaded", cause);
        }
    }
}
