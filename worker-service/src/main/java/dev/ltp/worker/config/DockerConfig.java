package dev.ltp.worker.config;

import com.github.dockerjava.api.DockerClient;
import com.github.dockerjava.core.DefaultDockerClientConfig;
import com.github.dockerjava.core.DockerClientConfig;
import com.github.dockerjava.core.DockerClientImpl;
import com.github.dockerjava.httpclient5.ApacheDockerHttpClient;
import dev.ltp.worker.runner.ContainerSweeper;
import dev.ltp.worker.runner.K6ContainerRunner;
import java.time.Clock;
import java.time.Duration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBooleanProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * Docker client and the k6 container runner.
 *
 * <p>The host comes from {@code DOCKER_HOST}. In Compose it points at the socket proxy ({@code
 * tcp://socket-proxy:2375}), never at the raw socket (risk R5). Without it, docker-java uses the
 * platform default (Unix socket, or the Docker Desktop named pipe on Windows).
 */
@Configuration(proxyBeanMethods = false)
public class DockerConfig {

    @Bean(destroyMethod = "close")
    DockerClient dockerClient() {
        return createClient();
    }

    /** Starts k6 segments in limited containers (US-03, US-08). */
    @Bean
    K6ContainerRunner k6ContainerRunner(DockerClient dockerClient, WorkerProperties properties) {
        return new K6ContainerRunner(dockerClient, properties);
    }

    /** Removes this worker's leftovers at start and abandoned k6 containers every minute (US-08). */
    @Bean
    @ConditionalOnBooleanProperty(name = "ltp.worker.agent.enabled", matchIfMissing = true)
    ContainerSweeper containerSweeper(K6ContainerRunner runner) {
        return new ContainerSweeper(runner, Clock.systemUTC());
    }

    /** Also used by tests that talk to Docker directly. */
    public static DockerClient createClient() {
        DockerClientConfig config = DefaultDockerClientConfig.createDefaultConfigBuilder().build();
        ApacheDockerHttpClient http =
                new ApacheDockerHttpClient.Builder()
                        .dockerHost(config.getDockerHost())
                        .sslConfig(config.getSSLConfig())
                        .connectionTimeout(Duration.ofSeconds(5))
                        // Calls are short: the runner polls container state instead of a long "wait"
                        .responseTimeout(Duration.ofMinutes(5))
                        .build();
        // DEF-01: send a request again when the socket proxy had closed its pooled connection while idle
        return DockerClientImpl.getInstance(config, new StaleConnectionRetryingHttpClient(http));
    }
}
