package dev.ltp.control.config;

import dev.ltp.common.logging.Correlation;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.util.Map;
import java.util.regex.Pattern;
import org.springframework.web.servlet.HandlerInterceptor;
import org.springframework.web.servlet.HandlerMapping;

/**
 * Puts the run, segment or worker a request is about into the logging context ({@link Correlation}), so
 * every log line of the request carries it as a field: {@code /api/v1/runs/{id}/…} → {@value
 * Correlation#RUN_ID}, {@code …/segments/{segmentId}/…} → {@value Correlation#SEGMENT_ID}, {@code
 * …/workers/{id}/…} → {@value Correlation#WORKER_ID}. A worker logs the same keys while it works on a
 * segment, so both services' lines about one segment can be found with one search.
 *
 * <p>{@link CorrelationIdFilter} removes the values when the request ends. Registered by {@link WebConfig}.
 */
class LogContextInterceptor implements HandlerInterceptor {

    /** Path patterns (as in the controllers' mappings) whose {@code {id}} names a run or a worker. */
    private static final Map<String, String> ID_OWNERS = Map.of(
            "/runs/{id}", Correlation.RUN_ID,
            "/workers/{id}", Correlation.WORKER_ID);

    private static final String SEGMENT_VARIABLE = "segmentId";

    /** Only numeric IDs go into the logs; any other path text is the caller's and stays out. */
    private static final Pattern NUMERIC_ID = Pattern.compile("\\d{1,19}");

    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) {
        if (!(request.getAttribute(HandlerMapping.URI_TEMPLATE_VARIABLES_ATTRIBUTE) instanceof Map<?, ?> variables)
                || !(request.getAttribute(HandlerMapping.BEST_MATCHING_PATTERN_ATTRIBUTE) instanceof String pattern)) {
            return true;
        }
        putIfNumeric(Correlation.SEGMENT_ID, variables.get(SEGMENT_VARIABLE));
        ID_OWNERS.forEach((path, key) -> {
            if (pattern.contains(path)) {
                putIfNumeric(key, variables.get("id"));
            }
        });
        return true;
    }

    private static void putIfNumeric(String key, Object value) {
        if (value instanceof String id && NUMERIC_ID.matcher(id).matches()) {
            // Not closed here: the request's isolated scope (CorrelationIdFilter) removes it
            Correlation.put(key, id);
        }
    }
}
