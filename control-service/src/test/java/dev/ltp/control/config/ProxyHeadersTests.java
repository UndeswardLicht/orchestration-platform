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
import tools.jackson.databind.json.JsonMapper;

/**
 * Behind Caddy (deploy/Caddyfile) the browser talks HTTPS to Caddy, Caddy plain HTTP to the Control
 * Service, and sends {@code X-Forwarded-Proto/Host}. Tomcat must use them, or the OpenAPI document names
 * {@code http://localhost} as the server and Swagger UI's "Try it out" fails as mixed content on the
 * HTTPS page. Over real HTTP: the headers are read by Tomcat, which MockMvc does not run.
 */
@IntegrationTest
class ProxyHeadersTests {

    @LocalServerPort
    int port;

    @Autowired
    JsonMapper json;

    final HttpClient http = HttpClient.newHttpClient();

    @Test
    void behindTheProxyTheApiDocsNameTheHttpsAddressOfTheProxy() throws Exception {
        HttpRequest request = HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/v3/api-docs"))
                .header("X-Forwarded-Proto", "https")
                .header("X-Forwarded-Host", "localhost")
                .header("X-Forwarded-For", "203.0.113.7")
                .GET()
                .build();

        assertThat(serverUrl(http.send(request, HttpResponse.BodyHandlers.ofString()))).isEqualTo("https://localhost");
    }

    @Test
    void withoutTheProxyTheApiDocsNameTheDirectAddress() throws Exception {
        HttpRequest request = HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/v3/api-docs")).GET().build();

        assertThat(serverUrl(http.send(request, HttpResponse.BodyHandlers.ofString()))).isEqualTo("http://localhost:" + port);
    }

    private String serverUrl(HttpResponse<String> response) {
        assertThat(response.statusCode()).isEqualTo(200);
        return json.readTree(response.body()).path("servers").get(0).path("url").asString();
    }
}
