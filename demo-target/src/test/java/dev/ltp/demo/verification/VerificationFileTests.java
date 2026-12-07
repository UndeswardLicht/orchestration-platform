package dev.ltp.demo.verification;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.RequestPostProcessor;

/**
 * US-21: the Demo Target serves the ownership file the platform checks, once its operator published the
 * token; on the verification port it serves nothing else. MockMvc sets the port a request arrived on.
 */
@SpringBootTest(properties = {"demo.admin-token=" + VerificationFileTests.ADMIN, "demo.verification.port=80"})
@AutoConfigureMockMvc
class VerificationFileTests {

    static final String ADMIN = "test-admin-token";
    static final String TOKEN = "Hk3n0x8VtqgJ2W1bYc9sR4uZ7eQaLmPdFfE6iOw5TyU";
    static final String FILE = "/.well-known/ltp-verification/" + TOKEN;

    @Autowired
    MockMvc mvc;

    @Autowired
    VerificationTokens tokens;

    @BeforeEach
    void nothingPublished() {
        tokens.clear();
    }

    @Test
    void thePublishedTokenIsServedAsPlainTextOnTheVerificationPort() throws Exception {
        mvc.perform(get(FILE).with(port(80))).andExpect(status().isNotFound());

        mvc.perform(post("/admin/verification-tokens").param("token", TOKEN).header("X-Admin-Token", ADMIN).with(port(8090)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0]").value(TOKEN));

        mvc.perform(get(FILE).with(port(80)))
                .andExpect(status().isOk())
                .andExpect(content().contentTypeCompatibleWith("text/plain"))
                .andExpect(content().string(TOKEN));
        mvc.perform(get(FILE.replace("Hk3", "Xk3")).with(port(80))).andExpect(status().isNotFound());
    }

    @Test
    void theVerificationPortServesNothingElse() throws Exception {
        tokens.publish(TOKEN);

        mvc.perform(get("/products").with(port(80))).andExpect(status().isNotFound());
        mvc.perform(get("/admin/settings").header("X-Admin-Token", ADMIN).with(port(80))).andExpect(status().isNotFound());
        mvc.perform(get("/products").with(port(8090))).andExpect(status().isOk());
        mvc.perform(get(FILE).with(port(8090))).andExpect(status().isOk());
    }

    @Test
    void publishingNeedsTheAdminTokenAndAWellFormedToken() throws Exception {
        mvc.perform(post("/admin/verification-tokens").param("token", TOKEN).with(port(8090))).andExpect(status().isUnauthorized());
        mvc.perform(post("/admin/verification-tokens").param("token", "../../etc/passwd").header("X-Admin-Token", ADMIN).with(port(8090)))
                .andExpect(status().isBadRequest());
        assertThat(tokens.all()).isEmpty();
    }

    @Test
    void tokensCanBeWithdrawn() throws Exception {
        tokens.publish(TOKEN);

        mvc.perform(delete("/admin/verification-tokens").header("X-Admin-Token", ADMIN).with(port(8090)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$").isEmpty());

        mvc.perform(get(FILE).with(port(80))).andExpect(status().isNotFound());
    }

    @Test
    void atMostSixteenTokensTheOldestGoesFirst() {
        for (int i = 0; i < 17; i++) {
            tokens.publish(String.format("%043d", i));
        }

        assertThat(tokens.all()).hasSize(16).doesNotContain(String.format("%043d", 0)).endsWith(String.format("%043d", 16));
        assertThatThrownBy(() -> tokens.publish("short")).isInstanceOf(IllegalArgumentException.class);
    }

    private static RequestPostProcessor port(int port) {
        return request -> {
            request.setLocalPort(port);
            request.setServerPort(port);
            return request;
        };
    }
}
