package dev.ltp.control.config;

import dev.ltp.common.logging.Correlation;
import dev.ltp.common.protocol.WorkerProtocol;
import io.swagger.v3.oas.models.Components;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.info.Info;
import io.swagger.v3.oas.models.info.License;
import io.swagger.v3.oas.models.security.SecurityRequirement;
import io.swagger.v3.oas.models.security.SecurityScheme;
import io.swagger.v3.oas.models.servers.Server;
import java.util.List;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * OpenAPI 3.0 document (US-17). Every public endpoint must carry {@code @Operation} with an {@code
 * operationId} and an {@code @ExampleObject}; every schema field a description ({@code
 * OpenApiDocumentTests}). Endpoints need the session cookie or an API token (US-24) unless they declare
 * otherwise; those a token may not call (admin areas, token management) declare the session only. The document
 * is committed as {@code api-docs/reference/openapi.yaml}; answers every operation shares are added by
 * {@link StandardResponses}.
 */
@Configuration
public class OpenApiConfig {

    public static final String SESSION_SCHEME = "session";

    /** API token for scripts and CI (US-24): {@code Authorization: Bearer ltp_...}. */
    public static final String API_TOKEN_SCHEME = "apiToken";

    /** Worker protocol (US-06): the shared token, sent only to register. */
    public static final String REGISTRATION_TOKEN_SCHEME = "registrationToken";

    /** Worker protocol (US-06): the per-worker secret from registration. */
    public static final String WORKER_SECRET_SCHEME = "workerSecret";

    /**
     * Version of the API contract (semantic versioning, api-docs/guides/versioning.md), not of the build:
     * minor for additions, major (with a new /api/v2 path) for changes that break clients.
     */
    public static final String API_VERSION = "1.13.0";

    @Bean
    OpenAPI ltpOpenApi() {
        return new OpenAPI()
                // Relative: Swagger UI and clients call the host the document came from (local stack,
                // test environment, production); api-docs/guides/getting-started.md names the addresses
                .servers(List.of(new Server().url("/").description("The host this document is served from")))
                .info(new Info()
                        .title("LTP Control Service API")
                        .version(API_VERSION)
                        .license(new License().name("GPL-3.0").url("https://www.gnu.org/licenses/gpl-3.0.html"))
                        .description("Distributed load testing orchestration platform: k6 scenarios with "
                                + "immutable versions, verified targets, runs split over many workers, live metrics "
                                + "and results.\n\nGuides, tutorials and the changelog: the api-docs/ folder of the "
                                + "repository.\n\n"
                                + "Sign in with `POST /api/v1/auth/login`. Changes (POST, PATCH, PUT, DELETE) also "
                                + "need the value of the `" + SecurityConfig.CSRF_COOKIE + "` cookie in the `"
                                + SecurityConfig.CSRF_HEADER + "` header; Swagger UI sends it automatically.\n\n"
                                + "Scripts and CI pipelines use an API token instead (create one with `POST /api/v1/tokens` "
                                + "or on the API tokens page): `Authorization: Bearer ltp_...` on every call, no cookie and "
                                + "no CSRF header. A token acts as its owner with DEVELOPER rights at most.\n\n"
                                + "Every response has an `" + Correlation.HEADER + "` header that names the request in "
                                + "the server's logs. Send your own (1–" + Correlation.MAX_LENGTH + " characters of "
                                + "`A–Z a–z 0–9 . _ -`) to tie several calls together; otherwise the server makes one. "
                                + "Errors are RFC 9457 problems (`application/problem+json`) with the same value in "
                                + "`correlationId`: quote it when reporting a problem."))
                .components(new Components()
                        .addSecuritySchemes(
                                SESSION_SCHEME,
                                new SecurityScheme()
                                        .type(SecurityScheme.Type.APIKEY)
                                        .in(SecurityScheme.In.COOKIE)
                                        .name(SecurityConfig.SESSION_COOKIE)
                                        .description("HTTP-only session cookie set by POST /api/v1/auth/login"))
                        .addSecuritySchemes(
                                API_TOKEN_SCHEME,
                                new SecurityScheme()
                                        .type(SecurityScheme.Type.HTTP)
                                        .scheme("bearer")
                                        .bearerFormat("ltp_ + 43 base62 characters")
                                        .description("API token from POST /api/v1/tokens (US-24). Acts as its owner with "
                                                + "DEVELOPER rights at most; no cookie and no CSRF header needed"))
                        .addSecuritySchemes(
                                REGISTRATION_TOKEN_SCHEME,
                                new SecurityScheme()
                                        .type(SecurityScheme.Type.APIKEY)
                                        .in(SecurityScheme.In.HEADER)
                                        .name(WorkerProtocol.REGISTRATION_TOKEN_HEADER)
                                        .description("Shared worker registration token (LTP_WORKER_REGISTRATION_TOKEN)"))
                        .addSecuritySchemes(
                                WORKER_SECRET_SCHEME,
                                new SecurityScheme()
                                        .type(SecurityScheme.Type.HTTP)
                                        .scheme("bearer")
                                        .description("Per-worker secret returned by POST /internal/v1/workers/register")))
                // Either one: the session cookie or an API token
                .addSecurityItem(new SecurityRequirement().addList(SESSION_SCHEME))
                .addSecurityItem(new SecurityRequirement().addList(API_TOKEN_SCHEME));
    }
}
