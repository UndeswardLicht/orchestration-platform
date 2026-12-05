package dev.ltp.worker.config;

import com.github.dockerjava.transport.DockerHttpClient;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.net.SocketException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Sends a Docker API request again when it failed on a connection that the other side had already closed
 * (DEF-01, testing/execution/defects.md).
 *
 * <p>The worker talks to Docker through the socket proxy (HAProxy), which closes connections that were
 * idle for 10 s. docker-java keeps idle connections in its pool and does not check them before reuse
 * ({@code validateAfterInactivity} is fixed at −1 in docker-java 3.7.1). The next call on such a connection
 * fails with {@code NoHttpResponseException} or "Broken pipe". The HTTP client retries only once and only
 * idempotent methods, and the pool can hold several dead connections, so runs failed with "Cannot start
 * k6". A failed attempt closes its dead connection; after at most {@link #MAX_ATTEMPTS} attempts a new
 * connection is used.
 *
 * <p>Sending again is safe: the server closed these connections without reading the request. A request's
 * body is a stream that can be read only once, so it is read into memory first and every attempt gets a new
 * stream of the same bytes. The worker sends only small JSON bodies; it never uploads archives or images.
 * Requests with a hijacked input stream (attach) are passed through once and never sent again. If a request
 * reached Docker after all, the caller sees what any second call would see (409 on create, 304 on start), and
 * {@code K6ContainerRunner} handles both.
 */
public final class StaleConnectionRetryingHttpClient implements DockerHttpClient {

    /** Attempts per request: the first try plus up to three on new connections. */
    public static final int MAX_ATTEMPTS = 4;

    private static final Logger log = LoggerFactory.getLogger(StaleConnectionRetryingHttpClient.class);

    private final DockerHttpClient delegate;

    public StaleConnectionRetryingHttpClient(DockerHttpClient delegate) {
        this.delegate = delegate;
    }

    @Override
    public Response execute(Request request) {
        if (request.hijackedInput() != null) {
            return delegate.execute(request);
        }
        byte[] body = readBody(request);
        for (int attempt = 1; ; attempt++) {
            Request copy = body == null ? request : Request.builder().from(request).body(new ByteArrayInputStream(body)).build();
            try {
                return delegate.execute(copy);
            } catch (RuntimeException e) {
                if (attempt >= MAX_ATTEMPTS || !isStaleConnection(e)) {
                    throw e;
                }
                log.info("Docker connection was closed while idle ({} {}: {}); sending again, attempt {} of {}",
                        request.method(), request.path(), e.getMessage(), attempt + 1, MAX_ATTEMPTS);
            }
        }
    }

    private static byte[] readBody(Request request) {
        try (InputStream body = request.body()) {
            return body == null ? null : body.readAllBytes();
        } catch (IOException e) {
            throw new UncheckedIOException("Cannot read the body of " + request.method() + " " + request.path(), e);
        }
    }

    /**
     * The server closed the connection before answering: {@code NoHttpResponseException}, or a "Broken pipe" /
     * "Connection reset" while sending, anywhere in the causes. Timeouts and HTTP errors are not.
     */
    public static boolean isStaleConnection(Throwable error) {
        for (Throwable t = error; t != null; t = t.getCause()) {
            if (t.getClass().getName().equals("org.apache.hc.core5.http.NoHttpResponseException")) {
                return true;
            }
            if (t instanceof SocketException && t.getMessage() != null
                    && (t.getMessage().contains("Broken pipe") || t.getMessage().contains("Connection reset"))) {
                return true;
            }
        }
        return false;
    }

    @Override
    public void close() throws IOException {
        delegate.close();
    }
}
