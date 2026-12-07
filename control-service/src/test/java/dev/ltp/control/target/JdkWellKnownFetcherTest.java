package dev.ltp.control.target;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpTimeoutException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * US-21 file method against a real local HTTP server: a redirect is not followed, at most 1 KiB + 1 byte is
 * read, and a host that answers slowly cannot hold the check longer than the timeout.
 */
class JdkWellKnownFetcherTest {

    HttpServer server;
    final AtomicInteger redirectTargetHits = new AtomicInteger();

    @BeforeEach
    void start() throws IOException {
        server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        server.createContext("/token", exchange -> answer(exchange, 200, "the-token\n".getBytes(StandardCharsets.UTF_8)));
        server.createContext("/redirect", exchange -> {
            exchange.getResponseHeaders().add("Location", "/elsewhere");
            answer(exchange, 302, new byte[0]);
        });
        server.createContext("/elsewhere", exchange -> {
            redirectTargetHits.incrementAndGet();
            answer(exchange, 200, "the-token".getBytes(StandardCharsets.UTF_8));
        });
        server.createContext("/huge", exchange -> answer(exchange, 200, new byte[1024 * 1024]));
        server.createContext("/slow", exchange -> {
            exchange.sendResponseHeaders(200, 0);
            try (OutputStream out = exchange.getResponseBody()) {
                for (int i = 0; i < 20; i++) {
                    out.write('x');
                    out.flush();
                    Thread.sleep(200);
                }
            } catch (InterruptedException | IOException e) {
                // the client gave up
            }
        });
        server.start();
    }

    @AfterEach
    void stop() {
        if (server != null) {
            server.stop(0);
        }
    }

    @Test
    void readsTheStatusAndContent() throws Exception {
        WellKnownFetcher.Response response = new JdkWellKnownFetcher().get(uri("/token"));

        assertThat(response.status()).isEqualTo(200);
        assertThat(new String(response.body(), StandardCharsets.UTF_8)).isEqualTo("the-token\n");
    }

    @Test
    void doesNotFollowARedirect() throws Exception {
        WellKnownFetcher.Response response = new JdkWellKnownFetcher().get(uri("/redirect"));

        assertThat(response.status()).isEqualTo(302);
        assertThat(redirectTargetHits).hasValue(0);
    }

    @Test
    void readsAtMostOneKibibytePlusOne() throws Exception {
        WellKnownFetcher.Response response = new JdkWellKnownFetcher().get(uri("/huge"));

        assertThat(response.body()).hasSize(WellKnownFetcher.MAX_BODY + 1);
        assertThat(response.tooLarge()).isTrue();
    }

    @Test
    void aSlowHostIsCutOffAtTheTimeout() {
        long started = System.nanoTime();

        assertThatThrownBy(() -> new JdkWellKnownFetcher(Duration.ofMillis(800)).get(uri("/slow")))
                .isInstanceOf(HttpTimeoutException.class);
        assertThat(Duration.ofNanos(System.nanoTime() - started)).isLessThan(Duration.ofSeconds(3));
    }

    private URI uri(String path) {
        return URI.create("http://127.0.0.1:" + server.getAddress().getPort() + path);
    }

    private static void answer(com.sun.net.httpserver.HttpExchange exchange, int status, byte[] body) throws IOException {
        exchange.sendResponseHeaders(status, body.length == 0 ? -1 : body.length);
        try (OutputStream out = exchange.getResponseBody()) {
            out.write(body);
        }
    }
}
