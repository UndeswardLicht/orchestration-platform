package dev.ltp.control.config;

import java.util.LinkedHashMap;
import java.util.Map;
import org.springframework.http.HttpStatus;

/**
 * A request the API refuses with a clear reason. {@link ApiExceptionHandler} turns it into a
 * {@code ProblemDetail}; {@code fieldErrors} names the request fields that were wrong.
 */
public class ApiException extends RuntimeException {

    private final HttpStatus status;
    private final Map<String, String> fieldErrors;
    private final Map<String, Object> properties;

    private ApiException(HttpStatus status, String detail, Map<String, String> fieldErrors) {
        this(status, detail, fieldErrors, Map.of());
    }

    private ApiException(HttpStatus status, String detail, Map<String, String> fieldErrors, Map<String, Object> properties) {
        super(detail);
        this.status = status;
        this.fieldErrors = Map.copyOf(fieldErrors);
        this.properties = Map.copyOf(properties);
    }

    public static ApiException badRequest(String field, String message) {
        return new ApiException(HttpStatus.BAD_REQUEST, "Validation failed", Map.of(field, message));
    }

    /** A request with several wrong fields at once: field name → message, each shown next to its field. */
    public static ApiException badRequest(Map<String, String> fieldErrors) {
        return new ApiException(HttpStatus.BAD_REQUEST, "Validation failed", fieldErrors);
    }

    /**
     * A request over a limit an administrator set (US-22): 400 naming the field, plus a {@code limit}
     * property {@code {name, value, requested}} for API clients.
     */
    public static ApiException limitExceeded(
            String field, String message, String detail, String limit, int value, int requested) {
        Map<String, Object> limitProperty = new LinkedHashMap<>();
        limitProperty.put("name", limit);
        limitProperty.put("value", value);
        limitProperty.put("requested", requested);
        return new ApiException(HttpStatus.BAD_REQUEST, detail, Map.of(field, message), Map.of("limit", limitProperty));
    }

    public static ApiException unauthorized(String detail) {
        return new ApiException(HttpStatus.UNAUTHORIZED, detail, Map.of());
    }

    public static ApiException forbidden(String detail) {
        return new ApiException(HttpStatus.FORBIDDEN, detail, Map.of());
    }

    public static ApiException notFound(String detail) {
        return new ApiException(HttpStatus.NOT_FOUND, detail, Map.of());
    }

    public static ApiException conflict(String detail) {
        return new ApiException(HttpStatus.CONFLICT, detail, Map.of());
    }

    public static ApiException unavailable(String detail) {
        return new ApiException(HttpStatus.SERVICE_UNAVAILABLE, detail, Map.of());
    }

    public HttpStatus status() {
        return status;
    }

    public Map<String, String> fieldErrors() {
        return fieldErrors;
    }

    /** Extra members of the problem body. */
    public Map<String, Object> properties() {
        return properties;
    }
}
