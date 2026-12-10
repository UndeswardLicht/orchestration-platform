package dev.ltp.control;

import static dev.ltp.control.BrowserCsrf.browserCsrf;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.request;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * NFR-05 "100 % of API calls authenticated": every operation in the OpenAPI document answers 401
 * without sign-in, except the explicit allow-list. New endpoints are covered automatically. The same holds
 * for calls with a bearer token that does not sign in (US-24): unknown, malformed, revoked or expired.
 */
@IntegrationTest
class AllEndpointsRequireSignInTests {

    /** Operations that must work before signing in. */
    static final Set<String> ALLOW_LIST =
            Set.of("GET /api/v1/auth/csrf", "POST /api/v1/auth/login", "POST /api/v1/auth/logout");

    static final Set<String> HTTP_METHODS = Set.of("get", "post", "put", "patch", "delete");

    @Autowired
    MockMvc mvc;

    @Autowired
    JsonMapper jsonMapper;

    @Test
    void everyOperationExceptTheAllowListAnswers401WithoutSignIn() throws Exception {
        assertEveryOperationAnswers401(null);
    }

    /**
     * US-24: a bearer token that does not sign in never falls back to anything else. Revoked and expired tokens
     * are refused by the same check as unknown ones ({@code TokenApiTests} covers those states).
     */
    @ParameterizedTest
    @ValueSource(strings = {
        "Bearer ltp_0000000000000000000000000000000000000000000",
        "Bearer not-a-token",
        "Bearer "
    })
    void everyOperationExceptTheAllowListAnswers401WithATokenThatDoesNotSignIn(String authorization) throws Exception {
        assertEveryOperationAnswers401(authorization);
    }

    private void assertEveryOperationAnswers401(String authorization) throws Exception {
        String spec = mvc.perform(get("/v3/api-docs")).andReturn().getResponse().getContentAsString();
        JsonNode paths = jsonMapper.readTree(spec).path("paths");

        List<String> checked = new ArrayList<>();
        List<String> open = new ArrayList<>();
        for (Map.Entry<String, JsonNode> path : paths.properties()) {
            for (Map.Entry<String, JsonNode> operation : path.getValue().properties()) {
                if (!HTTP_METHODS.contains(operation.getKey())) {
                    continue;
                }
                String name = operation.getKey().toUpperCase() + " " + path.getKey();
                if (ALLOW_LIST.contains(name)) {
                    continue;
                }
                String url = path.getKey().replaceAll("\\{[^}]+}", "1");
                // A valid CSRF token, so the answer shows the sign-in check, not the CSRF check
                MockHttpServletRequestBuilder call = request(HttpMethod.valueOf(operation.getKey().toUpperCase()), url)
                        .with(browserCsrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{}");
                if (authorization != null) {
                    call.header(HttpHeaders.AUTHORIZATION, authorization);
                }
                int status = mvc.perform(call)
                        .andReturn()
                        .getResponse()
                        .getStatus();
                checked.add(name);
                if (status != 401) {
                    open.add(name + " -> " + status);
                }
            }
        }

        assertThat(checked).as("operations found in the OpenAPI document").contains("GET /api/v1/users");
        assertThat(open).as("operations reachable without sign-in").isEmpty();
    }
}
