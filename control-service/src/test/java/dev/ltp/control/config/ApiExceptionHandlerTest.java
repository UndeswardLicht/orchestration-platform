package dev.ltp.control.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.ltp.common.logging.Correlation;
import org.assertj.core.api.InstanceOfAssertFactories;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;
import org.springframework.web.context.request.async.AsyncRequestNotUsableException;

/**
 * The handler's own answers. The last resort: a bug answers 500 with the correlation ID and no internal details, and is
 * logged with its stack trace; refusals by Spring Security and clients that went away are not bugs.
 */
@ExtendWith(OutputCaptureExtension.class)
class ApiExceptionHandlerTest {

    final ApiExceptionHandler handler = new ApiExceptionHandler();
    final MockHttpServletRequest request = new MockHttpServletRequest("POST", "/api/v1/runs");

    @Test
    void anUnexpectedExceptionAnswers500WithoutInternalDetails(CapturedOutput output) throws Exception {
        ResponseEntity<Object> answer;
        try (Correlation.Scope scope = Correlation.begin("it-500")) {
            answer = handler.handleUnexpected(new IllegalStateException("connection pool exhausted"), request);
        }

        assertThat(answer.getStatusCode()).isEqualTo(HttpStatus.INTERNAL_SERVER_ERROR);
        assertThat(answer.getHeaders().getContentType()).isEqualTo(MediaType.APPLICATION_PROBLEM_JSON);
        ProblemDetail problem = (ProblemDetail) answer.getBody();
        assertThat(problem.getStatus()).isEqualTo(500);
        assertThat(problem.getDetail()).isEqualTo(ApiExceptionHandler.INTERNAL_ERROR_DETAIL).doesNotContain("pool");
        assertThat(problem.getProperties()).containsEntry(ApiExceptionHandler.CORRELATION_ID, "it-500");
        // The log has what the answer hides: request, message and stack trace
        assertThat(output.getOut())
                .contains("Unexpected error in POST /api/v1/runs")
                .contains("IllegalStateException: connection pool exhausted")
                .contains("at dev.ltp.control.config.ApiExceptionHandlerTest");
    }

    /** US-18: a query value of the wrong type is named with the values its parameter takes. */
    @Test
    void aWrongQueryValueSaysWhatItShouldBe() {
        assertThat(ApiExceptionHandler.expected(dev.ltp.control.regression.Verdict.class))
                .isEqualTo("must be one of PENDING, PASS, WARN, FAIL, NO_BASELINE, ERROR");
        assertThat(ApiExceptionHandler.expected(java.time.Instant.class)).contains("ISO-8601").contains("2026-12-01T00:00:00Z");
        assertThat(ApiExceptionHandler.expected(Long.class)).isEqualTo("must be a whole number");
        assertThat(ApiExceptionHandler.expected(int.class)).isEqualTo("must be a whole number");
        assertThat(ApiExceptionHandler.expected(boolean.class)).isEqualTo("must be true or false");
        assertThat(ApiExceptionHandler.expected(java.util.UUID.class)).isEqualTo("has the wrong format");
    }

    @Test
    void refusalsBySpringSecurityArePassedOnToIt() {
        AccessDeniedException denied = new AccessDeniedException("Access Denied");
        BadCredentialsException badCredentials = new BadCredentialsException("Bad credentials");

        assertThatThrownBy(() -> handler.handleUnexpected(denied, request)).isSameAs(denied);
        assertThatThrownBy(() -> handler.handleUnexpected(badCredentials, request)).isSameAs(badCredentials);
    }

    @Test
    void aClientThatWentAwayGetsNoAnswerAndIsNoError(CapturedOutput output) throws Exception {
        ResponseEntity<Object> answer =
                handler.handleUnexpected(new AsyncRequestNotUsableException("Broken pipe"), request);

        assertThat(answer).isNull();
        assertThat(output.getOut()).doesNotContain("Unexpected error");
    }

    @Test
    void outsideARequestTheBodyHasNoCorrelationIdAndNoInstance() {
        ProblemDetail problem = ApiExceptionHandler.complete(ProblemDetail.forStatus(HttpStatus.CONFLICT));

        assertThat(problem.getProperties()).isNull();
        assertThat(problem.getInstance()).isNull();
        assertThat(problem.getType()).hasToString("about:blank");
    }

    /** The documented body (api-docs/guides/errors.md): Spring itself leaves type and instance out. */
    @Test
    void anApiRefusalNamesItsTypeAndThePathCalled() {
        RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(request));
        ProblemDetail problem;
        try {
            problem = handler.handleApiException(ApiException.conflict("A scenario named 'Checkout API' already exists"));
        } finally {
            RequestContextHolder.resetRequestAttributes();
        }

        assertThat(problem.getType()).hasToString("about:blank");
        assertThat(problem.getInstance()).hasToString("/api/v1/runs");
        assertThat(problem.getTitle()).isEqualTo("Conflict");
    }

    @Test
    void anApiRefusalKeepsItsFieldsAndGetsTheId() {
        ProblemDetail problem;
        try (Correlation.Scope scope = Correlation.begin("it-api")) {
            problem = handler.handleApiException(ApiException.badRequest("name", "must not be empty"));
        }

        assertThat(problem.getStatus()).isEqualTo(400);
        assertThat(problem.getProperties())
                .containsEntry(ApiExceptionHandler.CORRELATION_ID, "it-api")
                .containsKey("errors");
        assertThat(problem.getProperties().get("errors"))
                .asInstanceOf(InstanceOfAssertFactories.LIST)
                .containsExactly(new ApiExceptionHandler.FieldProblem("name", "must not be empty"));
        assertThat(problem.getProperties()).hasSize(2);
    }
}
