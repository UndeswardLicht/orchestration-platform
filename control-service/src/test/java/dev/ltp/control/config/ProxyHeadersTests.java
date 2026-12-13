package dev.ltp.control.config;

import static org.assertj.core.api.Assertions.assertThat;

import dev.ltp.control.IntegrationTest;
import dev.ltp.control.baseline.BaselineFixture;
import dev.ltp.control.baseline.BaselineFixture.Results;
import dev.ltp.control.regression.VerdictService;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.JdbcTemplate;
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

    @Autowired
    JdbcTemplate jdbcTemplate;

    @Autowired
    VerdictService verdicts;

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

    /**
     * The quality gate's link to the run page (US-16) is built from the address the pipeline called. Tomcat drops
     * the port of X-Forwarded-Host and takes X-Forwarded-Port, which Caddy sends, so a stack on 18443 links to 18443.
     */
    @Test
    void behindTheProxyTheGateLinksToTheRunPageOnTheCalledAddress() throws Exception {
        String csrf = csrfToken();
        HttpResponse<String> login = http.send(
                HttpRequest.newBuilder(uri("/api/v1/auth/login"))
                        .header("Content-Type", "application/json")
                        .header("Cookie", SecurityConfig.CSRF_COOKIE + "=" + csrf)
                        .header(SecurityConfig.CSRF_HEADER, csrf)
                        .POST(HttpRequest.BodyPublishers.ofString(
                                json.writeValueAsString(Map.of(
                                        "login", IntegrationTest.ADMIN_LOGIN, "password", IntegrationTest.ADMIN_PASSWORD))))
                        .build(),
                HttpResponse.BodyHandlers.ofString());
        assertThat(login.statusCode()).isEqualTo(200);
        String session = cookie(login, SecurityConfig.SESSION_COOKIE);

        BaselineFixture fixture = new BaselineFixture(jdbcTemplate);
        long adminId = jdbc.sql("select id from users where login = :login")
                .param("login", IntegrationTest.ADMIN_LOGIN).query(Long.class).single();
        // Committed, as the request goes over real HTTP; it stays: the application's role may not delete runs (V10).
        // Its verdict is decided now, so the background check does not store one later, in another test's counts
        long runId = fixture.run(fixture.scenario(adminId), 1, adminId, "CANCELLED", Results.NONE, 0);
        decided(runId);
        HttpResponse<String> gate = http.send(
                HttpRequest.newBuilder(uri("/api/v1/runs/" + runId + "/gate"))
                        .header("Cookie", SecurityConfig.SESSION_COOKIE + "=" + session)
                        .header("X-Forwarded-Proto", "https")
                        .header("X-Forwarded-Host", "ltp.example.com:18443")
                        .header("X-Forwarded-Port", "18443")
                        .header("X-Forwarded-For", CLIENT)
                        .GET()
                        .build(),
                HttpResponse.BodyHandlers.ofString());

        assertThat(gate.statusCode()).isEqualTo(200);
        assertThat(json.readTree(gate.body()).path("runUrl").asString())
                .isEqualTo("https://ltp.example.com:18443/runs/" + runId);
    }

    /** Tomcat takes the client's address from X-Forwarded-For, so the audit log names the user's machine. */
    @Test
    void behindTheProxyTheAuditLogKeepsTheClientAddress() throws Exception {
        String token = csrfToken();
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

    /** Decides the run's verdict, or waits until the background check (VerdictWatch) has. */
    private void decided(long runId) throws InterruptedException {
        verdicts.decide(runId, Instant.now());
        Instant deadline = Instant.now().plus(Duration.ofSeconds(5));
        while ("PENDING".equals(jdbc.sql("select verdict from runs where id = :id").param("id", runId).query(String.class).single())) {
            assertThat(Instant.now()).as("verdict of run %d stored", runId).isBefore(deadline);
            Thread.sleep(50);
        }
    }

    private String csrfToken() throws Exception {
        HttpResponse<Void> csrf = http.send(
                HttpRequest.newBuilder(uri("/api/v1/auth/csrf")).GET().build(), HttpResponse.BodyHandlers.discarding());
        return cookie(csrf, SecurityConfig.CSRF_COOKIE);
    }

    private static String cookie(HttpResponse<?> response, String name) {
        String cookie = response.headers().allValues("Set-Cookie").stream()
                .filter(value -> value.startsWith(name + "="))
                .findFirst()
                .orElseThrow();
        return cookie.substring(cookie.indexOf('=') + 1, cookie.indexOf(';'));
    }

    private URI uri(String path) {
        return URI.create("http://localhost:" + port + path);
    }
}
