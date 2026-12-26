package dev.ltp.worker.runner;

import static org.assertj.core.api.Assertions.assertThat;

import com.github.dockerjava.api.exception.ConflictException;
import com.github.dockerjava.api.exception.DockerClientException;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.SocketTimeoutException;
import java.nio.file.FileSystemException;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.http.HttpStatus;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.ResourceAccessException;

/** T-15 (R-3), HE-02: why a worker could not run its segment, without class names and addresses. */
class PlainReasonsTest {

    /** The failure of DEF-01, which a user saw as "org.apache.hc.core5.http.NoHttpResponseException: …". */
    static final RuntimeException DOCKER_SILENT = new RuntimeException(
            "org.apache.hc.core5.http.NoHttpResponseException: socket-proxy:2375 failed to respond",
            new IOException("socket-proxy:2375 failed to respond"));

    static Stream<Arguments> reasons() {
        return Stream.of(
                Arguments.of(DOCKER_SILENT, "Docker did not answer this worker"),
                Arguments.of(new RuntimeException(new SocketTimeoutException("Read timed out")), "Docker did not answer this worker"),
                Arguments.of(new ConflictException("{\"message\":\"name in use by 4cddda36941e\"}"), "Docker refused it (HTTP 409)"),
                Arguments.of(new UncheckedIOException("Cannot prepare /k6-io/run-1", new FileSystemException("No space left")),
                        "the worker could not write the script to its disk, which may be full"),
                Arguments.of(new PlainReasons.K6ImageException("grafana/k6:2.4.0", new DockerClientException("Could not pull image")),
                        "the k6 image grafana/k6:2.4.0 is not on this worker and could not be downloaded"),
                Arguments.of(new NullPointerException(), "an unexpected error, which is in the worker's log"));
    }

    @ParameterizedTest
    @MethodSource("reasons")
    void saysWhatHappenedAndWhatToDo(RuntimeException e, String cause) {
        assertThat(PlainReasons.cannotStart(e)).isEqualTo("Cannot start k6: " + cause + ". " + PlainReasons.TRY_AGAIN);
        assertThat(PlainReasons.lostTrack(e))
                .isEqualTo("The worker could not follow k6 to its end: " + cause + ". " + PlainReasons.TRY_AGAIN)
                .doesNotContain("Exception", "socket-proxy", "/k6-io", "{");
    }

    @Test
    void aScriptThatDoesNotArrive() {
        assertThat(PlainReasons.cannotLoadScript(new HttpClientErrorException(HttpStatus.FORBIDDEN)))
                .isEqualTo("Cannot load the script: the Control Service refused it (HTTP 403). " + PlainReasons.TRY_AGAIN);
        assertThat(PlainReasons.cannotLoadScript(new ResourceAccessException("I/O error on GET request for \"http://control:8080\"")))
                .isEqualTo("Cannot load the script: the Control Service did not answer this worker. " + PlainReasons.TRY_AGAIN);
    }
}
