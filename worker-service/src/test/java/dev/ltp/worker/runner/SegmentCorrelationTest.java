package dev.ltp.worker.runner;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.springframework.test.web.client.ExpectedCount.once;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withNoContent;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

import dev.ltp.common.logging.Correlation;
import dev.ltp.worker.config.CorrelationIdInterceptor;
import dev.ltp.worker.heartbeat.SegmentWork.State;
import dev.ltp.worker.heartbeat.WorkerAgent;
import dev.ltp.worker.registration.ControlClient;
import dev.ltp.worker.registration.Patience;
import dev.ltp.worker.registration.HostResources;
import java.time.Duration;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.test.web.client.RequestMatcher;
import org.springframework.web.client.RestClient;

/**
 * Correlation IDs on the worker (backend/logging.md): every step of the agent is its own unit of work
 * with its own ID, and a segment keeps the ID of the heartbeat that assigned it, in its calls to the
 * Control Service and in its log lines, together with run, segment and worker.
 */
class SegmentCorrelationTest {

    static final String CONTROL = "http://control:8080";
    static final String ASSIGN = """
            {"commands": [{"type": "ASSIGN", "runId": 41, "segmentId": 7, "attempt": 1, "scriptRef": "31",
              "segment": "0:1/2", "sequence": "0,1/2,1", "k6Args": [], "env": {}, "entryScript": null,
              "stopAfterSec": 180, "k6Cpus": 0, "k6MemoryMb": 0}]}""";

    final Map<String, String> sentIds = new ConcurrentHashMap<>();

    @Test
    void theCallsOfASegmentCarryTheIdOfTheHeartbeatThatAssignedIt() {
        RestClient.Builder builder =
                RestClient.builder().baseUrl(CONTROL).requestInterceptor(new CorrelationIdInterceptor());
        MockRestServiceServer control = MockRestServiceServer.bindTo(builder).build();
        ControlClient client = new ControlClient(builder.build());
        SegmentExecutorTest.FakeRunner runner = new SegmentExecutorTest.FakeRunner();
        SegmentExecutor executor =
                new SegmentExecutor(client, runner, Duration.ofSeconds(30), SegmentExecutor.METRICS_GRACE, Patience.NONE);
        WorkerAgent agent = new WorkerAgent(
                client, "token", "worker-1", "0.1.0", new HostResources(2, 4096), Duration.ofSeconds(2), executor);

        control.expect(once(), requestTo(CONTROL + "/internal/v1/workers/register"))
                .andExpect(recordId("register"))
                .andRespond(withSuccess("{\"workerId\": 3, \"workerSecret\": \"secret-3\"}", MediaType.APPLICATION_JSON));
        control.expect(once(), requestTo(CONTROL + "/internal/v1/workers/3/heartbeat"))
                .andExpect(recordId("heartbeat"))
                .andRespond(withSuccess(ASSIGN, MediaType.APPLICATION_JSON));
        control.expect(once(), requestTo(CONTROL + "/internal/v1/scenario-versions/31/script"))
                .andExpect(recordId("script"))
                .andRespond(withSuccess("export default function () {}\n", MediaType.TEXT_PLAIN));
        control.expect(once(), requestTo(CONTROL + "/internal/v1/segments/7/finish"))
                .andExpect(recordId("finish"))
                .andRespond(withNoContent());

        agent.step();
        agent.step();
        await().atMost(Duration.ofSeconds(5)).until(() -> runner.started.size() == 1);
        runner.exit(0);
        await().atMost(Duration.ofSeconds(5)).until(() -> executor.state().equals(State.IDLE));
        control.verify();

        String heartbeat = sentIds.get("heartbeat");
        assertThat(UUID.fromString(sentIds.get("register"))).isNotNull();
        assertThat(heartbeat).isNotEqualTo(sentIds.get("register"));
        assertThat(sentIds.get("script")).isEqualTo(heartbeat);
        assertThat(sentIds.get("finish")).isEqualTo(heartbeat);
        assertThat(runner.contextAtStart)
                .containsEntry(Correlation.MDC_KEY, heartbeat)
                .containsEntry(Correlation.RUN_ID, "41")
                .containsEntry(Correlation.SEGMENT_ID, "7")
                .containsEntry(Correlation.WORKER_ID, "3");
        // The agent's own thread is back to no work
        assertThat(Correlation.current()).isNull();
    }

    private RequestMatcher recordId(String call) {
        return request -> sentIds.put(call, request.getHeaders().getFirst(Correlation.HEADER));
    }
}
