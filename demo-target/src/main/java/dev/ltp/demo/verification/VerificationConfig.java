package dev.ltp.demo.verification;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import org.apache.catalina.connector.Connector;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.tomcat.servlet.TomcatServletWebServerFactory;
import org.springframework.boot.web.server.WebServerFactoryCustomizer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * The verification port (US-21): a second Tomcat connector on {@code demo.verification.port} (80 in Compose),
 * on which only the ownership file is served. Everything else on that port is 404, so opening port 80 does
 * not expose the shop or the admin API there.
 */
@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(VerificationProperties.class)
class VerificationConfig {

    @Bean
    VerificationTokens verificationTokens() {
        return new VerificationTokens();
    }

    @Bean
    WebServerFactoryCustomizer<TomcatServletWebServerFactory> verificationConnector(VerificationProperties properties) {
        return factory -> {
            if (properties.port() > 0) {
                Connector connector = new Connector(TomcatServletWebServerFactory.DEFAULT_PROTOCOL);
                connector.setPort(properties.port());
                factory.addAdditionalConnectors(connector);
            }
        };
    }

    @Bean
    OncePerRequestFilter onlyTheFileOnTheVerificationPort(VerificationProperties properties) {
        return new OncePerRequestFilter() {
            @Override
            protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
                    throws ServletException, IOException {
                if (properties.port() > 0
                        && request.getLocalPort() == properties.port()
                        && !request.getRequestURI().startsWith(VerificationController.PATH)) {
                    response.sendError(HttpServletResponse.SC_NOT_FOUND);
                    return;
                }
                chain.doFilter(request, response);
            }
        };
    }
}
