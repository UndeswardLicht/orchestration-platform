package dev.ltp.worker.runner;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;

import com.github.dockerjava.api.DockerClient;
import com.github.dockerjava.api.exception.DockerException;
import com.github.dockerjava.api.exception.NotFoundException;
import com.github.dockerjava.api.model.Bind;
import com.github.dockerjava.api.model.ExposedPort;
import com.github.dockerjava.api.model.HostConfig;
import com.github.dockerjava.api.model.PortBinding;
import com.github.dockerjava.api.model.Ports;
import com.github.dockerjava.core.DefaultDockerClientConfig;
import com.github.dockerjava.core.DockerClientImpl;
import com.github.dockerjava.httpclient5.ApacheDockerHttpClient;
import dev.ltp.common.protocol.WorkerProtocol.Assign;
import dev.ltp.worker.config.DockerConfig;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.yaml.snakeyaml.Yaml;

/**
 * US-08, risk R5: the worker reaches Docker only through the socket proxy of {@code
 * deploy/docker-compose.yml}. Started here with the same image and settings, read from that file, so the
 * test fails when the Compose file takes away something the worker needs, or allows more than it should.
 * Needs Docker (ADR-0004).
 */
class SocketProxyTest {

    static final Path COMPOSE = Path.of("..", "deploy", "docker-compose.yml");
    static final String K6_IMAGE = K6ContainerRunnerTest.K6_IMAGE;

    static DockerClient docker;
    static DockerClient viaProxy;
    static String proxyId;
    static String network;
    static String volume;
    static String port;

    @TempDir
    Path io;

    @BeforeAll
    @SuppressWarnings("unchecked")
    static void startProxy() throws Exception {
        Map<String, Object> proxy;
        try (InputStream in = Files.newInputStream(COMPOSE)) {
            Map<String, Object> compose = new Yaml().load(in);
            proxy = (Map<String, Object>) ((Map<String, Object>) compose.get("services")).get("socket-proxy");
        }
        String image = (String) proxy.get("image");
        List<String> env = ((Map<String, Object>) proxy.get("environment")).entrySet().stream()
                .map(e -> e.getKey() + "=" + e.getValue())
                .toList();

        docker = DockerConfig.createClient();
        pullIfMissing(image);
        String suffix = UUID.randomUUID().toString().substring(0, 8);
        network = docker.createNetworkCmd().withName("ltp-proxy-test-" + suffix).withDriver("bridge").exec().getId();
        volume = "ltp-proxy-test-" + suffix;
        ExposedPort api = ExposedPort.tcp(2375);
        proxyId = docker.createContainerCmd(image)
                .withName("ltp-proxy-test-" + suffix)
                .withEnv(env)
                .withExposedPorts(api)
                .withHostConfig(HostConfig.newHostConfig()
                        .withBinds(Bind.parse("/var/run/docker.sock:/var/run/docker.sock:ro"))
                        .withPortBindings(new PortBinding(Ports.Binding.bindIp("127.0.0.1"), api)))
                .exec()
                .getId();
        docker.startContainerCmd(proxyId).exec();
        port = docker.inspectContainerCmd(proxyId).exec().getNetworkSettings().getPorts().getBindings().get(api)[0]
                .getHostPortSpec();

        var config = DefaultDockerClientConfig.createDefaultConfigBuilder().withDockerHost("tcp://127.0.0.1:" + port).build();
        viaProxy = DockerClientImpl.getInstance(
                config, new ApacheDockerHttpClient.Builder().dockerHost(config.getDockerHost()).build());
        await().atMost(Duration.ofSeconds(30)).ignoreExceptions().until(() -> {
            viaProxy.pingCmd().exec();
            return true;
        });
    }

    @AfterAll
    static void stopProxy() throws IOException {
        if (viaProxy != null) {
            viaProxy.close();
        }
        if (proxyId != null) {
            docker.removeContainerCmd(proxyId).withForce(true).exec();
        }
        if (network != null) {
            docker.removeNetworkCmd(network).exec();
        }
        if (volume != null) {
            try {
                docker.removeVolumeCmd(volume).exec();
            } catch (NotFoundException e) {
                // never created
            }
        }
        docker.close();
    }

    /** Every Docker call the worker makes: image check, create with a named volume, start, state, stop, sweeps, remove. */
    @Test
    void theWorkersWholeLifeCycleOfAK6ContainerPassesTheProxy() throws Exception {
        K6ContainerRunner runner =
                new K6ContainerRunner(viaProxy, "proxy-test-worker", K6_IMAGE, volume, io, network, 0.5, 256);
        Assign assign = new Assign(
                91, 92, 1, "v1", "0:1", "0,1", List.of("--vus", "1", "--duration", "5m"), Map.of(), null, 60, 0.5, 256);

        runner.prepare();
        // The named volume does not exist yet: Docker creates it at container create, no volume API needed
        K6Segment segment = runner.start(assign, "export default function () {}");
        try {
            assertThat(runner.awaitExit(segment, Duration.ZERO)).as("still running or already ended").isNotNull();
            // T-15: k6's log, here the error that the new volume has no script
            await().atMost(Duration.ofSeconds(20)).untilAsserted(
                    () -> assertThat(runner.errorLines(segment)).contains("script.js").contains("couldn't be found"));
            runner.stop(segment, Duration.ofSeconds(1));
            assertThat(runner.awaitExit(segment, Duration.ofSeconds(10))).isPresent();
            assertThat(runner.removeStale(Instant.now(), Duration.ofHours(1), Duration.ofHours(1))).isEmpty();
            assertThat(runner.removeOwnLeftovers()).isEqualTo(1);
        } finally {
            runner.remove(segment);
        }
        assertThatThrownBy(() -> docker.inspectContainerCmd(segment.containerId()).exec()).isInstanceOf(NotFoundException.class);
    }

    /** What the worker never needs stays closed: no commands in other containers, no networks, volumes or host details. */
    @Test
    void everythingElseIsRefused() throws IOException {
        // Creating an exec is part of the containers API, which the worker needs; running it is not
        String exec = viaProxy.execCreateCmd(proxyId).withCmd("sh", "-c", "id").exec().getId();
        assertThat(post("/exec/" + exec + "/start", "{\"Detach\": true}")).isEqualTo(403);
        assertThat(docker.inspectExecCmd(exec).exec().isRunning()).isFalse();
        assertThat(docker.inspectExecCmd(exec).exec().getExitCodeLong()).as("never ran").isNull();

        assertThat(post("/build", "")).as("no image builds").isEqualTo(403);
        assertForbidden(() -> viaProxy.infoCmd().exec());
        assertForbidden(() -> viaProxy.listNetworksCmd().exec());
        assertForbidden(() -> viaProxy.createNetworkCmd().withName("ltp-proxy-test-forbidden").exec());
        assertForbidden(() -> viaProxy.listVolumesCmd().exec());
        assertForbidden(() -> viaProxy.removeVolumeCmd(volume).exec());
        assertForbidden(() -> viaProxy.listSwarmNodesCmd().exec());
        assertForbidden(() -> viaProxy.listServicesCmd().exec());
    }

    /** The worker follows k6 by polling, never through the event stream. */
    @Test
    void theEventStreamIsRefused() throws Exception {
        HttpURLConnection events = (HttpURLConnection) URI.create("http://127.0.0.1:" + port + "/events?since=0&until=1")
                .toURL().openConnection();
        assertThat(events.getResponseCode()).isEqualTo(403);
    }

    /** Raw call through the proxy (docker-java runs exec start and events on callbacks, which hide the status). */
    private static int post(String path, String json) throws IOException {
        HttpURLConnection call = (HttpURLConnection) URI.create("http://127.0.0.1:" + port + path).toURL().openConnection();
        call.setRequestMethod("POST");
        call.setDoOutput(true);
        call.setRequestProperty("Content-Type", "application/json");
        call.getOutputStream().write(json.getBytes(java.nio.charset.StandardCharsets.UTF_8));
        return call.getResponseCode();
    }

    private static void assertForbidden(ThrowingCallable call) {
        assertThatThrownBy(call)
                .isInstanceOfSatisfying(DockerException.class, e -> assertThat(e.getHttpStatus()).isEqualTo(403));
    }

    private static void pullIfMissing(String image) throws InterruptedException {
        try {
            docker.inspectImageCmd(image).exec();
        } catch (NotFoundException e) {
            int colon = image.lastIndexOf(':');
            docker.pullImageCmd(image.substring(0, colon)).withTag(image.substring(colon + 1)).start().awaitCompletion(5, TimeUnit.MINUTES);
        }
        Objects.requireNonNull(docker.inspectImageCmd(image).exec());
    }
}
