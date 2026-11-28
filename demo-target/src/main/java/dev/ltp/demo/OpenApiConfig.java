package dev.ltp.demo;

import io.swagger.v3.oas.models.Components;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.info.Info;
import io.swagger.v3.oas.models.security.SecurityScheme;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** OpenAPI document of the Demo Target ({@code /swagger-ui.html}). */
@Configuration(proxyBeanMethods = false)
class OpenApiConfig {

    @Bean
    OpenAPI demoTargetOpenApi() {
        return new OpenAPI()
                .info(new Info()
                        .title("LTP Demo Target")
                        .version("1")
                        .description("System under test for the LTP experiments: a small shop API whose response "
                                + "times follow a configurable log-normal distribution with a slow tail. The admin "
                                + "endpoints inject latency regressions and errors while it runs."))
                .components(new Components()
                        .addSecuritySchemes(
                                "adminToken",
                                new SecurityScheme()
                                        .type(SecurityScheme.Type.APIKEY)
                                        .in(SecurityScheme.In.HEADER)
                                        .name("X-Admin-Token")
                                        .description("DEMO_ADMIN_TOKEN of the Demo Target")));
    }
}
