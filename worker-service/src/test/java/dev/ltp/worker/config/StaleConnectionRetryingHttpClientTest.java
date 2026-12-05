package dev.ltp.worker.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.github.dockerjava.transport.DockerHttpClient;
import com.github.dockerjava.transport.DockerHttpClient.Request;
import com.github.dockerjava.transport.DockerHttpClient.Response;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.net.SocketException;
import java.net.SocketTimeoutException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.apache.hc.core5.http.NoHttpResponseException;
import org.junit.jupiter.api.Test;

/**
 * DEF-01 (testing/execution/defects.md): runs failed with "Cannot start k6: NoHttpResponseException: socket-proxy:2375
 * failed to respond" (or "Broken pipe") because a request to Docker went out on a pooled connection that the socket
 * proxy had closed while idle. The pool can hold several such connections, so a request is sent up to four times.
 */
class StaleConnectionRetryingHttpClientTest {

    /** How docker-java reports a connection the server had closed. */
    static RuntimeException noResponse() {
        return new RuntimeException(new NoHttpResponseException("socket-proxy:2375 failed to respond"));
    }

    static RuntimeException brokenPipe() {
        return new UncheckedIOException(new SocketException("Broken pipe"));
    }

    /** Fails with the given errors in turn, then answers 201; remembers every body it was sent. */
    static final class FakeDocker implements DockerHttpClient {
        final List<RuntimeException> failures;
        final List<String> bodies = new ArrayList<>();

        FakeDocker(RuntimeException... failures) {
            this.failures = new ArrayList<>(List.of(failures));
        }

        @Override
        public Response execute(Request request) {
            try (InputStream body = request.body()) {
                bodies.add(body == null ? null : new String(body.readAllBytes(), StandardCharsets.UTF_8));
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
            if (!failures.isEmpty()) {
                throw failures.removeFirst();
            }
            return new Response() {
                @Override
                public int getStatusCode() {
                    return 201;
                }

                @Override
                public Map<String, List<String>> getHeaders() {
                    return Map.of();
                }

                @Override
                public InputStream getBody() {
                    return new ByteArrayInputStream(new byte[0]);
                }

                @Override
                public void close() {}
            };
        }

        @Override
        public void close() {}
    }

    static Request createContainer() {
        return Request.builder()
                .method(Request.Method.POST)
                .path("/containers/create?name=ltp-k6-r1-s1-a1")
                .bodyBytes("{\"Image\":\"grafana/k6:2.4.0\"}".getBytes(StandardCharsets.UTF_8))
                .build();
    }

    @Test
    void aRequestOnAClosedConnectionIsSentAgainWithTheSameBody() {
        FakeDocker docker = new FakeDocker(noResponse());

        Response response = new StaleConnectionRetryingHttpClient(docker).execute(createContainer());

        assertThat(response.getStatusCode()).isEqualTo(201);
        assertThat(docker.bodies).containsExactly("{\"Image\":\"grafana/k6:2.4.0\"}", "{\"Image\":\"grafana/k6:2.4.0\"}");
    }

    // Seen on the cycle-2 build: the HTTP client's own retry of a GET hit a second dead connection
    @Test
    void severalClosedConnectionsInARowAreSkipped() {
        FakeDocker docker = new FakeDocker(noResponse(), brokenPipe(), noResponse());

        Response response = new StaleConnectionRetryingHttpClient(docker).execute(createContainer());

        assertThat(response.getStatusCode()).isEqualTo(201);
        assertThat(docker.bodies).hasSize(StaleConnectionRetryingHttpClient.MAX_ATTEMPTS);
    }

    @Test
    void givesUpAfterFourAttempts() {
        FakeDocker docker = new FakeDocker(noResponse(), noResponse(), noResponse(), noResponse(), noResponse());

        assertThatThrownBy(() -> new StaleConnectionRetryingHttpClient(docker).execute(createContainer()))
                .hasCauseInstanceOf(NoHttpResponseException.class);
        assertThat(docker.bodies).hasSize(4);
    }

    @Test
    void otherErrorsAreNotSentAgain() {
        FakeDocker docker = new FakeDocker(new UncheckedIOException(new SocketTimeoutException("Read timed out")));

        assertThatThrownBy(() -> new StaleConnectionRetryingHttpClient(docker).execute(createContainer()))
                .hasCauseInstanceOf(SocketTimeoutException.class);
        assertThat(docker.bodies).hasSize(1);
    }

    @Test
    void aRequestWithAHijackedStreamIsNotSentAgain() {
        FakeDocker docker = new FakeDocker(noResponse());
        Request attach = Request.builder()
                .method(Request.Method.POST)
                .path("/containers/x/attach")
                .hijackedInput(new ByteArrayInputStream(new byte[0]))
                .build();

        assertThatThrownBy(() -> new StaleConnectionRetryingHttpClient(docker).execute(attach))
                .hasCauseInstanceOf(NoHttpResponseException.class);
        assertThat(docker.bodies).hasSize(1);
    }

    @Test
    void recognisesAClosedConnectionAnywhereInTheCauses() {
        assertThat(StaleConnectionRetryingHttpClient.isStaleConnection(new IllegalStateException(noResponse()))).isTrue();
        assertThat(StaleConnectionRetryingHttpClient.isStaleConnection(brokenPipe())).isTrue();
        assertThat(StaleConnectionRetryingHttpClient.isStaleConnection(new SocketException("Connection reset"))).isTrue();
        assertThat(StaleConnectionRetryingHttpClient.isStaleConnection(new RuntimeException("socket-proxy:2375 failed to respond")))
                .isFalse();
        assertThat(StaleConnectionRetryingHttpClient.isStaleConnection(new SocketException("Connection refused"))).isFalse();
    }
}
