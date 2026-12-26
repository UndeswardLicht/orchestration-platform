package dev.ltp.common.protocol;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.ltp.common.protocol.WorkerProtocol.Assign;
import dev.ltp.common.protocol.WorkerProtocol.Cancel;
import dev.ltp.common.protocol.WorkerProtocol.Command;
import dev.ltp.common.protocol.WorkerProtocol.FinishRequest;
import dev.ltp.common.protocol.WorkerProtocol.HeartbeatRequest;
import dev.ltp.common.protocol.WorkerProtocol.HeartbeatResponse;
import dev.ltp.common.protocol.WorkerProtocol.MetricsBatch;
import dev.ltp.common.protocol.WorkerProtocol.RegisterRequest;
import dev.ltp.common.protocol.WorkerProtocol.RegisterResponse;
import dev.ltp.common.protocol.WorkerProtocol.SecondMetrics;
import dev.ltp.common.protocol.WorkerProtocol.WorkerStatus;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * The worker protocol messages themselves. Their JSON form is tested where it is sent and received
 * (control-service and worker-service); here: missing lists become empty and messages cannot be changed
 * after they are built, so a worker never sees a {@code null} list or a list changed behind its back.
 */
class WorkerProtocolTest {

    @Test
    void missingListsAndMapsBecomeEmpty() {
        assertThat(new HeartbeatResponse(null).commands()).isEmpty();
        assertThat(new MetricsBatch(1, null).seconds()).isEmpty();

        Assign assign = new Assign(1, 2, 1, "3", "0:1", "0,1", null, null, null, 0, 0, 0);
        assertThat(assign.k6Args()).isEmpty();
        assertThat(assign.env()).isEmpty();
    }

    @Test
    void messagesKeepTheirOwnCopyOfListsAndMaps() {
        List<String> args = new ArrayList<>(List.of("--quiet"));
        Map<String, String> env = new HashMap<>(Map.of("BASE_URL", "http://demo-target:8080"));
        Assign assign = new Assign(1, 2, 1, "3", "0:1", "0,1", args, env, "import './script.js'", 60, 1.5, 512);
        args.add("--verbose");
        env.clear();

        assertThat(assign.k6Args()).containsExactly("--quiet");
        assertThat(assign.env()).containsEntry("BASE_URL", "http://demo-target:8080");
        assertThatThrownBy(() -> assign.k6Args().add("--verbose")).isInstanceOf(UnsupportedOperationException.class);

        List<Command> commands = new ArrayList<>(List.of(assign));
        HeartbeatResponse response = new HeartbeatResponse(commands);
        commands.add(new Cancel(2));
        assertThat(response.commands()).containsExactly(assign);

        List<SecondMetrics> seconds = new ArrayList<>(List.of(new SecondMetrics(1_700_000_000L, "", 10, 1, 5)));
        MetricsBatch batch = new MetricsBatch(1, seconds);
        seconds.clear();
        assertThat(batch.seconds()).hasSize(1);
        assertThatThrownBy(() -> batch.seconds().clear()).isInstanceOf(UnsupportedOperationException.class);
    }

    @Test
    void messagesCarryWhatTheyWereBuiltWith() {
        assertThat(new RegisterRequest("worker-1", "0.1.0", 4, 8192))
                .extracting(RegisterRequest::name, RegisterRequest::cpus, RegisterRequest::memMb)
                .containsExactly("worker-1", 4, 8192L);
        assertThat(new RegisterResponse(7, "secret").workerId()).isEqualTo(7);
        assertThat(new HeartbeatRequest(WorkerStatus.BUSY, 2L).activeSegment()).isEqualTo(2L);
        assertThat(new Cancel(2).segmentId()).isEqualTo(2);
        assertThat(new FinishRequest(1, -1, null, "script download failed").error())
                .isEqualTo("script download failed");
        // T-06: the short forms carry no egress check and no foreign host
        assertThat(new FinishRequest(1, 0, null, null).foreignHost()).isNull();
        assertThat(new FinishRequest(1, 105, null, "k6 sent a request to 'x'", "x").foreignHost()).isEqualTo("x");
        assertThat(new FinishRequest(1, 105, null, "k6 sent a request to 'x'", "x").k6Errors()).isNull();
        assertThat(new Assign(1, 2, 1, "3", "0:1", "0,1", null, null, null, 0, 0, 0).allowedHost()).isNull();
        assertThat(new Assign(1, 2, 1, "3", "0:1", "0,1", null, null, null, 0, 0, 0, "demo-target").allowedHost())
                .isEqualTo("demo-target");
        assertThat(WorkerStatus.values())
                .containsExactly(WorkerStatus.ONLINE, WorkerStatus.BUSY, WorkerStatus.LOST, WorkerStatus.OFFLINE);
    }
}
