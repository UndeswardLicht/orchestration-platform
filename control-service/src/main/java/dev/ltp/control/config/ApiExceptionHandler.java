package dev.ltp.control.config;

import dev.ltp.common.logging.Correlation;
import jakarta.servlet.http.HttpServletRequest;
import java.net.URI;
import java.time.Instant;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.TypeMismatchException;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.MediaType;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.AuthenticationException;
import org.springframework.validation.FieldError;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.MissingServletRequestParameterException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;
import org.springframework.web.context.request.WebRequest;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import org.springframework.web.servlet.mvc.method.annotation.ResponseEntityExceptionHandler;
import org.springframework.web.util.DisconnectedClientHelper;

/**
 * Error bodies of the public API: RFC 9457 {@code ProblemDetail} (backend/error-handling.md).
 *
 * <ul>
 *   <li>{@link ApiException}: a request the API refuses on purpose (400, 401, 403, 404, 409, 503).
 *   <li>Validation errors add an {@code errors} list that names each wrong field, so the UI can show the
 *       message next to it.
 *   <li>Spring MVC's own errors (unknown path, wrong method, unreadable JSON, …): the base class.
 *   <li>Anything else is a bug: logged with its stack trace and answered 500 without internal details.
 * </ul>
 *
 * Every body carries {@code type}, {@code instance} and the request's {@value #CORRELATION_ID} ({@link
 * Correlation}), which also names its log lines.
 */
@RestControllerAdvice
public class ApiExceptionHandler extends ResponseEntityExceptionHandler {

    /** Member of every problem body: the request's correlation ID. */
    public static final String CORRELATION_ID = Correlation.MDC_KEY;

    /** Detail of a 500: says what to do, reveals nothing about the server. */
    static final String INTERNAL_ERROR_DETAIL =
            "Something went wrong on the server. If it happens again, report the correlationId of this answer.";

    /** Detail of a 400 for a body that cannot be read. */
    static final String UNREADABLE_BODY_DETAIL =
            "The request body could not be read: send JSON with the fields and types that the API reference lists.";

    private static final Logger log = LoggerFactory.getLogger(ApiExceptionHandler.class);

    private static final URI ABOUT_BLANK = URI.create("about:blank");

    /** One wrong request field. */
    public record FieldProblem(String field, String message) {}

    @ExceptionHandler(ApiException.class)
    ProblemDetail handleApiException(ApiException e) {
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(e.status(), e.getMessage());
        if (!e.fieldErrors().isEmpty()) {
            problem.setProperty("errors", toList(e.fieldErrors()));
        }
        e.properties().forEach(problem::setProperty);
        return complete(problem);
    }

    /**
     * Last resort: an exception no other handler knows. Spring Security's own exceptions are passed on
     * unchanged, so a {@code @PreAuthorize} refusal still answers 403 (SecurityConfig). A client that
     * went away (closed SSE stream) gets no answer and is not an error.
     */
    @ExceptionHandler(Exception.class)
    ResponseEntity<Object> handleUnexpected(Exception e, HttpServletRequest request) throws Exception {
        if (e instanceof AccessDeniedException || e instanceof AuthenticationException) {
            throw e;
        }
        if (DisconnectedClientHelper.isClientDisconnectedException(e)) {
            log.debug("Client went away during {} {}: {}", request.getMethod(), request.getRequestURI(), e.toString());
            return null;
        }
        log.error("Unexpected error in {} {}", request.getMethod(), request.getRequestURI(), e);
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(HttpStatus.INTERNAL_SERVER_ERROR, INTERNAL_ERROR_DETAIL);
        return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR)
                .contentType(MediaType.APPLICATION_PROBLEM_JSON)
                .body(complete(problem));
    }

    @Override
    protected ResponseEntity<Object> handleMethodArgumentNotValid(
            MethodArgumentNotValidException e, HttpHeaders headers, HttpStatusCode status, WebRequest request) {
        ProblemDetail problem = e.getBody();
        problem.setDetail("Validation failed");
        problem.setProperty(
                "errors",
                e.getBindingResult().getFieldErrors().stream()
                        .map(error -> new FieldProblem(error.getField(), message(error)))
                        .toList());
        return handleExceptionInternal(e, problem, headers, status, request);
    }

    /**
     * A query parameter that cannot be read as its type (an unknown status or verdict, a time that is not ISO-8601,
     * a word for a number) is named like any other wrong field, with the values it takes. A wrong path id is named
     * in {@code detail}: it is the address that is wrong, not a field.
     */
    @Override
    protected ResponseEntity<Object> handleTypeMismatch(
            TypeMismatchException e, HttpHeaders headers, HttpStatusCode status, WebRequest request) {
        if (e instanceof MethodArgumentTypeMismatchException mismatch
                && mismatch.getParameter().hasParameterAnnotation(RequestParam.class)) {
            ProblemDetail problem = ProblemDetail.forStatusAndDetail(status, "Validation failed");
            problem.setProperty("errors", List.of(new FieldProblem(mismatch.getName(), expected(mismatch.getRequiredType()))));
            return handleExceptionInternal(e, problem, headers, status, request);
        }
        if (e instanceof MethodArgumentTypeMismatchException mismatch) {
            ProblemDetail problem = ProblemDetail.forStatusAndDetail(status, "'" + mismatch.getName() + "' in the address "
                    + expected(mismatch.getRequiredType()) + ", but is '" + mismatch.getValue() + "'");
            return handleExceptionInternal(e, problem, headers, status, request);
        }
        return super.handleTypeMismatch(e, headers, status, request);
    }

    /** A body that is missing, is no JSON or has a value of the wrong type; what exactly is in the server's log. */
    @Override
    protected ResponseEntity<Object> handleHttpMessageNotReadable(
            HttpMessageNotReadableException e, HttpHeaders headers, HttpStatusCode status, WebRequest request) {
        log.debug("Unreadable request body: {}", e.getMessage());
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(status, UNREADABLE_BODY_DETAIL);
        return handleExceptionInternal(e, problem, headers, status, request);
    }

    /** A required query parameter that is not there, named like any other wrong field. */
    @Override
    protected ResponseEntity<Object> handleMissingServletRequestParameter(
            MissingServletRequestParameterException e, HttpHeaders headers, HttpStatusCode status, WebRequest request) {
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(status, "Validation failed");
        problem.setProperty("errors", List.of(new FieldProblem(e.getParameterName(), "is required")));
        return handleExceptionInternal(e, problem, headers, status, request);
    }

    /** What a query parameter of this type takes, in plain words. */
    static String expected(Class<?> type) {
        if (type != null && type.isEnum()) {
            return "must be one of " + Arrays.stream(type.getEnumConstants()).map(Object::toString).collect(Collectors.joining(", "));
        }
        if (type == Instant.class) {
            return "must be a time in ISO-8601 with a zone, such as 2026-12-01T00:00:00Z";
        }
        if (type == Long.class || type == long.class || type == Integer.class || type == int.class) {
            return "must be a whole number";
        }
        if (type == Boolean.class || type == boolean.class) {
            return "must be true or false";
        }
        return "has the wrong format";
    }

    /** Every answer of the base class's handlers passes here: complete its body. */
    @Override
    protected ResponseEntity<Object> createResponseEntity(
            Object body, HttpHeaders headers, HttpStatusCode statusCode, WebRequest request) {
        if (body instanceof ProblemDetail problem) {
            complete(problem);
        }
        return super.createResponseEntity(body, headers, statusCode, request);
    }

    /**
     * Gives every body the same members as the ones {@link ProblemResponseWriter} writes: {@code type}
     * (Spring leaves it out when not set), {@code instance} (the path called) and the request's correlation
     * ID, each if known (api-docs/guides/errors.md).
     */
    static ProblemDetail complete(ProblemDetail problem) {
        if (problem.getType() == null) {
            problem.setType(ABOUT_BLANK);
        }
        if (problem.getInstance() == null
                && RequestContextHolder.getRequestAttributes() instanceof ServletRequestAttributes attributes) {
            problem.setInstance(URI.create(attributes.getRequest().getRequestURI()));
        }
        String id = Correlation.current();
        if (id != null) {
            problem.setProperty(CORRELATION_ID, id);
        }
        return problem;
    }

    private static String message(FieldError error) {
        return error.getDefaultMessage() == null ? "is invalid" : error.getDefaultMessage();
    }

    private static List<FieldProblem> toList(Map<String, String> fieldErrors) {
        return fieldErrors.entrySet().stream()
                .map(entry -> new FieldProblem(entry.getKey(), entry.getValue()))
                .toList();
    }
}
