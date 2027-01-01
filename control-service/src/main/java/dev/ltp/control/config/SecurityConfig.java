package dev.ltp.control.config;

import dev.ltp.common.protocol.WorkerProtocol;
import dev.ltp.control.auth.Role;
import dev.ltp.control.token.ApiTokenAuthenticationFilter;
import dev.ltp.control.token.TokenService;
import dev.ltp.control.worker.WorkerAuthenticationFilter;
import dev.ltp.control.worker.WorkerProperties;
import dev.ltp.control.worker.WorkerRepository;
import jakarta.servlet.DispatcherType;
import java.util.List;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.hierarchicalroles.RoleHierarchy;
import org.springframework.security.access.hierarchicalroles.RoleHierarchyImpl;
import org.springframework.security.authentication.AuthenticationManager;
import org.springframework.security.authentication.ProviderManager;
import org.springframework.security.authentication.dao.DaoAuthenticationProvider;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.core.session.SessionRegistry;
import org.springframework.security.core.session.SessionRegistryImpl;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.security.crypto.factory.PasswordEncoderFactories;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.AnonymousAuthenticationFilter;
import org.springframework.security.web.authentication.session.ChangeSessionIdAuthenticationStrategy;
import org.springframework.security.web.authentication.session.CompositeSessionAuthenticationStrategy;
import org.springframework.security.web.authentication.session.RegisterSessionAuthenticationStrategy;
import org.springframework.security.web.authentication.session.SessionAuthenticationStrategy;
import org.springframework.security.web.authentication.session.SessionLimit;
import org.springframework.security.web.context.DelegatingSecurityContextRepository;
import org.springframework.security.web.context.HttpSessionSecurityContextRepository;
import org.springframework.security.web.context.RequestAttributeSecurityContextRepository;
import org.springframework.security.web.context.SecurityContextRepository;
import org.springframework.security.web.csrf.CookieCsrfTokenRepository;
import org.springframework.security.web.csrf.CsrfAuthenticationStrategy;
import org.springframework.security.web.csrf.CsrfException;
import org.springframework.security.web.session.HttpSessionEventPublisher;

/**
 * Security of the public API (US-23, NFR-05): deny by default, session cookie sign-in, CSRF cookie for
 * the web app, and the role ladder ADMIN > DEVELOPER > VIEWER.
 *
 * <p>Rules on the HTTP level: reading {@code /api/**} needs VIEWER, every change needs DEVELOPER.
 * Endpoints tighten this with {@code @PreAuthorize} (for example ADMIN for user management), so a new
 * write endpoint without an annotation is still closed to Viewers.
 *
 * <p>Workers use a separate, stateless chain for {@code /internal/**} (US-06): registration token or
 * per-worker secret, no session, no CSRF.
 *
 * <p>API calls with {@code Authorization: Bearer ltp_...} (US-24, CI pipelines) use a third chain: the API
 * token signs in for that request only, with at most DEVELOPER rights; no session and no CSRF token (no
 * cookie is involved). Such a call never falls back to the session cookie: a bad token is a 401.
 */
@Configuration
@EnableMethodSecurity
@EnableConfigurationProperties(LtpSecurityProperties.class)
public class SecurityConfig {

    /** Name of the session cookie; also set in {@code server.servlet.session.cookie.name}. */
    public static final String SESSION_COOKIE = "LTP_SESSION";

    /** The cookie the web app reads and sends back in the {@value #CSRF_HEADER} header. */
    public static final String CSRF_COOKIE = "XSRF-TOKEN";

    public static final String CSRF_HEADER = "X-XSRF-TOKEN";

    /** Reachable without signing in. Everything else returns 401 to anonymous callers (NFR-05). */
    public static final List<String> PUBLIC_PATHS = List.of(
            "/actuator/health",
            "/actuator/health/**",
            "/v3/api-docs.yaml",
            "/v3/api-docs/**",
            "/swagger-ui/**",
            "/swagger-ui.html",
            "/api/v1/auth/login",
            "/api/v1/auth/logout",
            "/api/v1/auth/csrf");

    /**
     * Salted password hashes with an algorithm prefix, bcrypt by default (NFR-05). The prefix lets a
     * later switch to argon2 keep old hashes valid; the database accepts only these prefixes.
     */
    @Bean
    PasswordEncoder passwordEncoder() {
        return PasswordEncoderFactories.createDelegatingPasswordEncoder();
    }

    /** ADMIN may do everything a DEVELOPER may, and a DEVELOPER everything a VIEWER may. */
    @Bean
    static RoleHierarchy roleHierarchy() {
        return RoleHierarchyImpl.withDefaultRolePrefix()
                .role(Role.ADMIN.name())
                .implies(Role.DEVELOPER.name())
                .role(Role.DEVELOPER.name())
                .implies(Role.VIEWER.name())
                .build();
    }

    /**
     * Checks login and password against the {@code users} table. Unknown logins and wrong passwords
     * fail the same way and take about the same time (no way to find out which logins exist).
     */
    @Bean
    AuthenticationManager authenticationManager(UserDetailsService userDetailsService, PasswordEncoder encoder) {
        DaoAuthenticationProvider provider = new DaoAuthenticationProvider(userDetailsService);
        provider.setPasswordEncoder(encoder);
        return new ProviderManager(provider);
    }

    @Bean
    SecurityContextRepository securityContextRepository() {
        return new DelegatingSecurityContextRepository(
                new RequestAttributeSecurityContextRepository(), new HttpSessionSecurityContextRepository());
    }

    /** CSRF token in a cookie the web app can read; Secure and SameSite=Lax like the session cookie. */
    @Bean
    CookieCsrfTokenRepository csrfTokenRepository(LtpSecurityProperties properties) {
        CookieCsrfTokenRepository repository = CookieCsrfTokenRepository.withHttpOnlyFalse();
        repository.setCookieName(CSRF_COOKIE);
        repository.setHeaderName(CSRF_HEADER);
        repository.setCookiePath("/");
        repository.setCookieCustomizer(cookie -> cookie.sameSite("Lax").secure(properties.secureCookies()));
        return repository;
    }

    /** Active sessions per user, so a role change can end that user's sessions at once. */
    @Bean
    SessionRegistry sessionRegistry() {
        return new SessionRegistryImpl();
    }

    /** Tells the session registry when sessions end (logout, timeout). */
    @Bean
    HttpSessionEventPublisher httpSessionEventPublisher() {
        return new HttpSessionEventPublisher();
    }

    /**
     * What happens to the session on a successful login: a new session ID (session fixation), the
     * session is registered for its user, and a new CSRF token is issued.
     */
    @Bean
    SessionAuthenticationStrategy loginSessionStrategy(
            SessionRegistry sessionRegistry, CookieCsrfTokenRepository csrfTokenRepository) {
        return new CompositeSessionAuthenticationStrategy(List.of(
                new ChangeSessionIdAuthenticationStrategy(),
                new RegisterSessionAuthenticationStrategy(sessionRegistry),
                new CsrfAuthenticationStrategy(csrfTokenRepository)));
    }

    /**
     * The worker protocol (US-06). Checked before {@link #apiSecurity}; a browser session never counts
     * here. Every call answers 401 without valid worker credentials.
     */
    @Bean
    @Order(1)
    SecurityFilterChain internalSecurity(
            HttpSecurity http, WorkerRepository workers, WorkerProperties workerProperties, ProblemResponseWriter problems)
            throws Exception {
        http.securityMatcher("/internal/**")
                .securityContext(context -> context.securityContextRepository(new RequestAttributeSecurityContextRepository()))
                .sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                // No cookies are involved, so there is nothing for CSRF to protect
                .csrf(csrf -> csrf.disable())
                .logout(logout -> logout.disable())
                .requestCache(cache -> cache.disable())
                .addFilterBefore(new WorkerAuthenticationFilter(workers, workerProperties), AnonymousAuthenticationFilter.class)
                .exceptionHandling(errors -> errors.authenticationEntryPoint((request, response, e) -> problems.write(
                                request,
                                response,
                                HttpStatus.UNAUTHORIZED,
                                WorkerAuthenticationFilter.REGISTRATION.matches(request)
                                        ? "Missing or wrong registration token in the "
                                                + WorkerProtocol.REGISTRATION_TOKEN_HEADER
                                                + " header."
                                        : "Missing, unknown or replaced worker secret. Register again."))
                        .accessDeniedHandler((request, response, e) -> problems.write(
                                request, response, HttpStatus.FORBIDDEN, "These credentials do not allow this call.")))
                .authorizeHttpRequests(auth -> auth.requestMatchers(WorkerAuthenticationFilter.REGISTRATION)
                        .hasRole(WorkerAuthenticationFilter.ROLE_REGISTRAR)
                        .anyRequest()
                        .hasRole(WorkerAuthenticationFilter.ROLE_WORKER));
        return http.build();
    }

    /**
     * API calls with a bearer token (US-24). Checked before {@link #apiSecurity}, so a call with a token never
     * uses a session. The same URL rules as for signed-in users apply; a token has DEVELOPER rights at most.
     */
    @Bean
    @Order(2)
    SecurityFilterChain tokenSecurity(HttpSecurity http, TokenService tokens, ProblemResponseWriter problems) throws Exception {
        http.securityMatcher(ApiTokenAuthenticationFilter.BEARER_API_CALL)
                .securityContext(context -> context.securityContextRepository(new RequestAttributeSecurityContextRepository()))
                .sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                // The token travels in a header a browser never adds by itself, so there is nothing for CSRF to protect
                .csrf(csrf -> csrf.disable())
                .logout(logout -> logout.disable())
                .requestCache(cache -> cache.disable())
                .addFilterBefore(new ApiTokenAuthenticationFilter(tokens), AnonymousAuthenticationFilter.class)
                .exceptionHandling(errors -> errors.authenticationEntryPoint((request, response, e) -> problems.write(
                                request,
                                response,
                                HttpStatus.UNAUTHORIZED,
                                request.getAttribute(ApiTokenAuthenticationFilter.REFUSAL_ATTRIBUTE)
                                                instanceof TokenService.Refusal refusal
                                        ? refusal.detail()
                                        : TokenService.Refusal.UNKNOWN.detail()))
                        .accessDeniedHandler((request, response, e) -> problems.write(
                                request,
                                response,
                                HttpStatus.FORBIDDEN,
                                "API tokens have DEVELOPER rights at most. Sign in with your password for this action.")))
                .authorizeHttpRequests(auth -> auth.requestMatchers(PUBLIC_PATHS.toArray(String[]::new))
                        .permitAll()
                        .requestMatchers(HttpMethod.GET, "/api/**")
                        .hasRole(Role.VIEWER.name())
                        .requestMatchers("/api/**")
                        .hasRole(Role.DEVELOPER.name())
                        .anyRequest()
                        .authenticated());
        return http.build();
    }

    @Bean
    SecurityFilterChain apiSecurity(
            HttpSecurity http,
            SecurityContextRepository securityContextRepository,
            CookieCsrfTokenRepository csrfTokenRepository,
            SessionRegistry sessionRegistry,
            ProblemResponseWriter problems)
            throws Exception {
        http.securityContext(context -> context.securityContextRepository(securityContextRepository))
                .csrf(csrf -> csrf.spa().csrfTokenRepository(csrfTokenRepository))
                .sessionManagement(session -> session.sessionConcurrency(concurrency -> concurrency
                        .maximumSessions(SessionLimit.UNLIMITED)
                        .sessionRegistry(sessionRegistry)
                        .expiredSessionStrategy(event -> problems.write(
                                event.getRequest(),
                                event.getResponse(),
                                HttpStatus.UNAUTHORIZED,
                                "Your access has changed. Sign in again."))))
                .exceptionHandling(errors -> errors.authenticationEntryPoint((request, response, e) ->
                                problems.write(request, response, HttpStatus.UNAUTHORIZED, "Sign in first."))
                        .accessDeniedHandler((request, response, e) -> problems.write(
                                request,
                                response,
                                HttpStatus.FORBIDDEN,
                                e instanceof CsrfException
                                        ? "Missing or invalid CSRF token. Send the XSRF-TOKEN cookie value in the "
                                                + CSRF_HEADER + " header."
                                        : "Your role does not allow this action.")))
                // Logout is a documented endpoint (AuthController), not Spring's built-in /logout
                .logout(logout -> logout.disable())
                .requestCache(cache -> cache.disable())
                // The container ends a live stream with an ASYNC dispatch of the request that was allowed when the
                // stream opened. After a sign-out that dispatch has no user any more: checking it again protects
                // nothing, it only logged an error with a stack trace (DEF-16)
                .authorizeHttpRequests(auth -> auth.dispatcherTypeMatchers(DispatcherType.ASYNC)
                        .permitAll()
                        .requestMatchers(PUBLIC_PATHS.toArray(String[]::new))
                        .permitAll()
                        .requestMatchers(HttpMethod.GET, "/api/**")
                        .hasRole(Role.VIEWER.name())
                        .requestMatchers("/api/**")
                        .hasRole(Role.DEVELOPER.name())
                        .requestMatchers("/actuator/**")
                        .hasRole(Role.ADMIN.name())
                        .anyRequest()
                        .authenticated());
        return http.build();
    }
}
