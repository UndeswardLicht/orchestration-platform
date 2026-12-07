package dev.ltp.control.config;

import static org.assertj.core.api.Assertions.assertThat;

import dev.ltp.common.logging.Correlation;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.slf4j.MDC;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.web.servlet.HandlerMapping;

/** Which path variables become run, segment and worker IDs in the logging context. */
class LogContextInterceptorTest {

    final LogContextInterceptor interceptor = new LogContextInterceptor();

    @AfterEach
    void clearContext() {
        MDC.clear();
    }

    @ParameterizedTest(name = "{0} {1}={2} → {3}")
    @CsvSource(
            nullValues = "-",
            value = {
                "/api/v1/runs/{id},                         id,        481, runId",
                "/api/v1/runs/{id}/cancel,                  id,        481, runId",
                "/api/v1/runs/{id}/stream,                  id,        481, runId",
                "/internal/v1/segments/{segmentId}/metrics, segmentId, 77,  segmentId",
                "/internal/v1/segments/{segmentId}/finish,  segmentId, 77,  segmentId",
                "/internal/v1/workers/{id}/heartbeat,       id,        3,   workerId",
                "/api/v1/scenarios/{id},                    id,        12,  -",
                "/api/v1/targets/{id}/verify,               id,        5,   -",
                "/api/v1/runs/{id},                         id,        abc, -",
                "/api/v1/runs/{id},                         id,        '1\n2', -"
            })
    void putsTheIdsAPathNames(String pattern, String variable, String value, String key) {
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.setAttribute(HandlerMapping.BEST_MATCHING_PATTERN_ATTRIBUTE, pattern);
        request.setAttribute(HandlerMapping.URI_TEMPLATE_VARIABLES_ATTRIBUTE, Map.of(variable, value));

        assertThat(interceptor.preHandle(request, new MockHttpServletResponse(), new Object())).isTrue();

        Map<String, String> context = MDC.getCopyOfContextMap();
        if (key == null) {
            assertThat(context).isNullOrEmpty();
        } else {
            assertThat(context).containsExactlyEntriesOf(Map.of(key, value));
        }
    }

    @ParameterizedTest
    @CsvSource({"true", "false"})
    void aRequestWithoutPathVariablesAddsNothing(boolean withPattern) {
        MockHttpServletRequest request = new MockHttpServletRequest();
        if (withPattern) {
            request.setAttribute(HandlerMapping.BEST_MATCHING_PATTERN_ATTRIBUTE, "/api/v1/runs");
        }

        assertThat(interceptor.preHandle(request, new MockHttpServletResponse(), new Object())).isTrue();

        assertThat(MDC.get(Correlation.RUN_ID)).isNull();
    }
}
