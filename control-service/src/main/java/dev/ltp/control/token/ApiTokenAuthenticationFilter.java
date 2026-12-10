package dev.ltp.control.token;

import dev.ltp.control.audit.Audit;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import org.springframework.http.HttpHeaders;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContext;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.core.context.SecurityContextHolderStrategy;
import org.springframework.security.web.context.RequestAttributeSecurityContextRepository;
import org.springframework.security.web.context.SecurityContextRepository;
import org.springframework.security.web.util.matcher.RequestMatcher;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * Signs in API calls that carry {@code Authorization: Bearer ltp_...} (US-24). A valid token signs the call
 * in as its owner for this request only (no session, no cookie) and marks the request for the audit
 * ({@link Audit#TOKEN_PREFIX_ATTRIBUTE}). An invalid one leaves the call anonymous with the reason in
 * {@link #REFUSAL_ATTRIBUTE}, which the chain's 401 answer shows. The token is never logged.
 *
 * <p>Not a Spring bean on purpose: a bean filter would also run for the session chain.
 */
public class ApiTokenAuthenticationFilter extends OncePerRequestFilter {

    /** Request attribute with the {@link TokenService.Refusal} of a token that did not sign in. */
    public static final String REFUSAL_ATTRIBUTE = ApiTokenAuthenticationFilter.class.getName() + ".refusal";

    private static final String BEARER = "bearer ";

    /** {@code /api/**} calls with a bearer token: these never use the session cookie and need no CSRF token. */
    public static final RequestMatcher BEARER_API_CALL = request -> request.getRequestURI() != null
            && request.getRequestURI().startsWith(request.getContextPath() + "/api/")
            && bearer(request) != null;

    private final SecurityContextHolderStrategy contexts = SecurityContextHolder.getContextHolderStrategy();
    /** Keeps the sign-in for the later dispatches of the same request (live streams are asynchronous). */
    private final SecurityContextRepository repository = new RequestAttributeSecurityContextRepository();
    private final TokenService tokens;

    public ApiTokenAuthenticationFilter(TokenService tokens) {
        this.tokens = tokens;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        String value = bearer(request);
        if (value != null) {
            TokenService.Check check = tokens.authenticate(value);
            if (check.user() != null) {
                SecurityContext context = contexts.createEmptyContext();
                context.setAuthentication(new UsernamePasswordAuthenticationToken(
                        check.user(), null, check.user().getAuthorities()));
                contexts.setContext(context);
                repository.saveContext(context, request, response);
                request.setAttribute(Audit.TOKEN_PREFIX_ATTRIBUTE, check.user().tokenPrefix());
            } else {
                request.setAttribute(REFUSAL_ATTRIBUTE, check.refusal());
            }
        }
        chain.doFilter(request, response);
    }

    /** The credentials of an {@code Authorization: Bearer} header (scheme in any case), or null. */
    static String bearer(HttpServletRequest request) {
        String header = request.getHeader(HttpHeaders.AUTHORIZATION);
        if (header == null || header.length() < BEARER.length() || !header.regionMatches(true, 0, BEARER, 0, BEARER.length())) {
            return null;
        }
        return header.substring(BEARER.length()).strip();
    }
}
