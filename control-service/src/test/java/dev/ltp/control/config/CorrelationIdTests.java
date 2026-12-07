package dev.ltp.control.config;

import static dev.ltp.control.BrowserCsrf.browserCsrf;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import dev.ltp.common.logging.Correlation;
import dev.ltp.control.IntegrationTest;
import dev.ltp.control.auth.AuthTestSupport;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.web.servlet.MockMvc;

/**
 * Correlation IDs through the whole Control Service (backend/logging.md): every answer names its request
 * in the {@code X-Correlation-Id} header, every error body repeats it, and the request's log lines carry
 * it, whichever part of the service answered (controller, Spring MVC, Spring Security).
 */
@IntegrationTest
@ExtendWith(OutputCaptureExtension.class)
class CorrelationIdTests {

    @Autowired
    MockMvc mvc;

    @Test
    void withoutAnIdFromTheCallerEveryAnswerGetsANewOne() throws Exception {
        String first = mvc.perform(get("/api/v1/auth/csrf")).andExpect(status().isNoContent()).andReturn()
                .getResponse().getHeader(Correlation.HEADER);
        String second = mvc.perform(get("/api/v1/auth/csrf")).andReturn().getResponse().getHeader(Correlation.HEADER);

        assertThat(UUID.fromString(first)).isNotNull();
        assertThat(second).isNotEqualTo(first);
    }

    @Test
    void theCallersIdIsKept() throws Exception {
        mvc.perform(get("/api/v1/auth/csrf").header(Correlation.HEADER, "ci-build-42.step_3"))
                .andExpect(header().string(Correlation.HEADER, "ci-build-42.step_3"));
    }

    @Test
    void anUnsafeIdFromTheCallerIsReplaced() throws Exception {
        String answered = mvc.perform(get("/api/v1/auth/csrf").header(Correlation.HEADER, "two words\" injected"))
                .andReturn().getResponse().getHeader(Correlation.HEADER);

        assertThat(UUID.fromString(answered)).isNotNull();
    }

    @Test
    void aRefusalBySpringSecurityNamesTheIdInHeaderAndBody() throws Exception {
        mvc.perform(get("/api/v1/scenarios").header(Correlation.HEADER, "it-401"))
                .andExpect(status().isUnauthorized())
                .andExpect(header().string(Correlation.HEADER, "it-401"))
                .andExpect(jsonPath("$.correlationId").value("it-401"));
    }

    @Test
    void aRefusalByTheApiNamesTheIdInTheBody() throws Exception {
        MockHttpSession admin = admin();

        mvc.perform(get("/api/v1/runs/987654321").session(admin).header(Correlation.HEADER, "it-404"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.detail").value("No run with id 987654321"))
                .andExpect(jsonPath("$.correlationId").value("it-404"));
    }

    @Test
    void anErrorFoundBySpringMvcNamesTheIdInTheBody() throws Exception {
        MockHttpSession admin = admin();

        mvc.perform(get("/api/v1/runs/not-a-number").session(admin).header(Correlation.HEADER, "it-400"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.status").value(400))
                .andExpect(jsonPath("$.correlationId").value("it-400"));
    }

    @Test
    void theRequestsLogLinesCarryItsId(CapturedOutput output) throws Exception {
        mvc.perform(post("/api/v1/auth/login")
                        .with(browserCsrf())
                        .header(Correlation.HEADER, "it-log-line-7")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"login\": \"nobody-here\", \"password\": \"wrong-password\"}"))
                .andExpect(status().isUnauthorized());

        // The failed sign-in is audited; its log line is written while the request runs
        assertThat(output.getOut().lines().filter(line -> line.contains("[it-log-line-7]")))
                .anySatisfy(line -> assertThat(line).contains("action="));
    }

    private MockHttpSession admin() throws Exception {
        return AuthTestSupport.login(mvc, IntegrationTest.ADMIN_LOGIN, IntegrationTest.ADMIN_PASSWORD);
    }
}
