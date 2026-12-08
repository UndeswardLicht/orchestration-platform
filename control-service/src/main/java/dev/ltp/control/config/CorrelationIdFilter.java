package dev.ltp.control.config;

import dev.ltp.common.logging.Correlation;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * Gives every request a correlation ID ({@link Correlation}): the caller's {@value Correlation#HEADER}
 * header if it is a safe ID, otherwise a new one. The ID is in the logging context while the request
 * runs and goes back in the response header, also on errors and on refusals by Spring Security, because
 * this filter runs before every other one.
 *
 * <p>Asynchronous dispatches (server-sent events) and error dispatches of the same request keep its ID.
 */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE)
public class CorrelationIdFilter extends OncePerRequestFilter {

    /** Request attribute holding the ID, so later dispatches of the same request reuse it. */
    static final String ATTRIBUTE = CorrelationIdFilter.class.getName() + ".id";

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        String id = request.getAttribute(ATTRIBUTE) instanceof String known
                ? known
                : Correlation.acceptOrNew(request.getHeader(Correlation.HEADER));
        request.setAttribute(ATTRIBUTE, id);
        if (!response.containsHeader(Correlation.HEADER)) {
            response.setHeader(Correlation.HEADER, id);
        }
        // Isolated: also removes the run, segment and worker IDs LogContextInterceptor adds below
        try (Correlation.Scope scope = Correlation.isolated(id)) {
            chain.doFilter(request, response);
        }
    }

    @Override
    protected boolean shouldNotFilterAsyncDispatch() {
        return false;
    }

    @Override
    protected boolean shouldNotFilterErrorDispatch() {
        return false;
    }
}
