package dev.ltp.control.config;

import static org.assertj.core.api.Assertions.assertThat;

import dev.ltp.control.IntegrationTest;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.simple.JdbcClient;
import tools.jackson.databind.json.JsonMapper;

/**
 * Behind Caddy (deploy/Caddyfile) the browser talks HTTPS to Caddy, Caddy plain HTTP to the Control
 * Service, and sends {@code X-Forwarded-Proto/Host/For}. Over real HTTP: the headers are read by Tomcat,
 * which MockMvc does not run.
 */
@IntegrationTest
class ProxyHeadersTests {

    static final String CLIENT = "203.0.113.7";

    @LocalServerPort
    int port;

    @Autowired
    JsonMapper json;

    @Autowired
    JdbcClient jdbc;

    final HttpClient http = HttpClient.newHttpClient();

    /**
     * The first server of the OpenAPI document is relative, so Swagger UI's "Try it out" calls the host and
     * scheme the page came from: no mixed content on the HTTPS page, and the committed document
     * (api-docs/reference/openapi.yaml) does not depend on who asked for it.
     */
    @Test
    void theApiDocsNameTheServerRelativeToThePage() throws Exception {
        HttpRequest request = HttpRequest.newBuilder(uri("/v3/api-docs"))
                .header("X-Forwarded-Proto", "https")
                .header("X-Forwarded-Host", "ltp.example.com")
                .header("X-Forwarded-For", CLIENT)
                .GET()
                .build();

        HttpResponse<String> response = http.send(request, HttpResponse.BodyHandlers.ofString());

        assertThat(response.statusCode()).isEqualTo(200);
        assertThat(json.readTree(response.body()).path("servers").get(0).path("url").asString())
                .isEqualTo("/");
    }

    /** Tomcat takes the client's address from X-Forwarded-For, so the audit log names the user's machine. */
    @Test
    void behindTheProxyTheAuditLogKeepsTheClientAddress() throws Exception {
        String csrfCookie = http.send(
                        HttpRequest.newBuilder(uri("/api/v1/auth/csrf")).GET().build(),
                        HttpResponse.BodyHandlers.discarding())
                .headers()
                .allValues("Set-Cookie")
                .stream()
                .filter(cookie -> cookie.startsWith(SecurityConfig.CSRF_COOKIE + "="))
                .findFirst()
                .orElseThrow();
        String token = csrfCookie.substring(csrfCookie.indexOf('=') + 1, csrfCookie.indexOf(';'));
        String login = "proxy-check-" + System.nanoTime();

        HttpResponse<String> refused = http.send(
                HttpRequest.newBuilder(uri("/api/v1/auth/login"))
                        .header("Content-Type", "application/json")
                        .header("Cookie", SecurityConfig.CSRF_COOKIE + "=" + token)
                        .header(SecurityConfig.CSRF_HEADER, token)
                        .header("X-Forwarded-Proto", "https")
                        .header("X-Forwarded-For", CLIENT)
                        .POST(HttpRequest.BodyPublishers.ofString(
                                "{\"login\": \"" + login + "\", \"password\": \"not-the-password\"}"))
                        .build(),
                HttpResponse.BodyHandlers.ofString());

        assertThat(refused.statusCode()).isEqualTo(401);
        assertThat(jdbc.sql("select ip from audit_log where actor = :actor")
                        .param("actor", login)
                        .query(String.class)
                        .single())
                .isEqualTo(CLIENT);
    }

    private URI uri(String path) {
        return URI.create("http://localhost:" + port + path);
    }
}
