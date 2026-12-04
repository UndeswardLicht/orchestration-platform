package dev.ltp.worker.config;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.io.UncheckedIOException;
import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.env.YamlPropertySourceLoader;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.MutablePropertySources;
import org.springframework.core.env.StandardEnvironment;
import org.springframework.core.io.ClassPathResource;

/**
 * The registration token is a secret, so application.yml has no default for it: it must come from the
 * environment (deploy/.env, the same value as the Control Service's), and without it the worker does not
 * start.
 */
class WorkerPropertiesTest {

    final ApplicationContextRunner runner = new ApplicationContextRunner()
            .withInitializer(WorkerPropertiesTest::onlyApplicationYml)
            .withUserConfiguration(Properties.class);

    @Test
    void doesNotStartWithoutARegistrationToken() {
        runner.run(context -> {
            assertThat(context).hasFailed();
            assertThat(context.getStartupFailure()).hasStackTraceContaining("registrationToken");
        });
    }

    @Test
    void takesTheRegistrationTokenFromTheEnvironment() {
        runner.withPropertyValues("LTP_WORKER_REGISTRATION_TOKEN=token-from-env")
                .run(context -> assertThat(context.getBean(WorkerProperties.class).registrationToken())
                        .isEqualTo("token-from-env"));
    }

    /** The service's own application.yml, without this machine's environment variables and system properties. */
    static void onlyApplicationYml(ConfigurableApplicationContext context) {
        MutablePropertySources sources = context.getEnvironment().getPropertySources();
        sources.remove(StandardEnvironment.SYSTEM_ENVIRONMENT_PROPERTY_SOURCE_NAME);
        sources.remove(StandardEnvironment.SYSTEM_PROPERTIES_PROPERTY_SOURCE_NAME);
        try {
            new YamlPropertySourceLoader().load("application.yml", new ClassPathResource("application.yml"))
                    .forEach(sources::addLast);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    @Configuration(proxyBeanMethods = false)
    @EnableConfigurationProperties(WorkerProperties.class)
    static class Properties {}
}
