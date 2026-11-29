package dev.ltp.common.protocol;

import com.fasterxml.jackson.annotation.JsonSubTypes;
import com.fasterxml.jackson.annotation.JsonTypeInfo;
import java.util.List;
import java.util.Map;

/**
 * DTOs of the Worker ↔ Control pull protocol (05-tech-stack.md §4).
 *
 * <p>Workers always initiate the connection:
 *
 * <ul>
 *   <li>{@code POST /internal/v1/workers/register} — {@link RegisterRequest} → {@link
 *       RegisterResponse}
 *   <li>{@code POST /internal/v1/workers/{id}/heartbeat} — {@link HeartbeatRequest} → {@link
 *       HeartbeatResponse}
 *   <li>{@code GET /internal/v1/scenario-versions/{id}/script} — script text
 *   <li>{@code POST /internal/v1/segments/{segmentId}/metrics} — {@link MetricsBatch}
 *   <li>{@code POST /internal/v1/segments/{segmentId}/finish} — {@link FinishRequest}
 * </ul>
 */
public final class WorkerProtocol {

    public static final String BASE_PATH = "/internal/v1";
    public static final String REGISTRATION_TOKEN_HEADER = "X-Registration-Token";

    private WorkerProtocol() {}

    public enum WorkerStatus {
        ONLINE,
        BUSY,
        LOST,
        OFFLINE
    }

    public record RegisterRequest(String name, String version, int cpus, long memMb) {}

    public record RegisterResponse(long workerId, String workerSecret) {}

    public record HeartbeatRequest(WorkerStatus status, Long activeSegment) {}

    public record HeartbeatResponse(List<Command> commands) {
        public HeartbeatResponse {
            commands = commands == null ? List.of() : List.copyOf(commands);
        }
    }

    /**
     * Commands returned to a worker in a heartbeat response. In JSON each command names its kind in
     * {@code "type"}: {@code {"type": "ASSIGN", ...}} or {@code {"type": "CANCEL", "segmentId": 7}}.
     */
    @JsonTypeInfo(use = JsonTypeInfo.Id.NAME, property = "type")
    @JsonSubTypes({
        @JsonSubTypes.Type(value = Assign.class, name = "ASSIGN"),
        @JsonSubTypes.Type(value = Cancel.class, name = "CANCEL")
    })
    public sealed interface Command permits Assign, Cancel {}

    /**
     * Run one execution segment of a run. Sent again with every heartbeat until the worker reports the
     * segment as its {@code activeSegment}, so a lost response does no harm; a worker ignores an ASSIGN
     * for the segment it already runs.
     *
     * @param scriptRef id of the scenario version; the worker loads the script from {@code
     *     GET /internal/v1/scenario-versions/{scriptRef}/script}
     * @param segment k6 {@code --execution-segment} value, e.g. {@code 1/4:2/4}
     * @param sequence k6 {@code --execution-segment-sequence} value, e.g. {@code 0,1/4,2/4,3/4,1}
     * @param k6Args further k6 CLI flags
     * @param env environment of the k6 container, e.g. {@code BASE_URL}
     * @param entryScript generated k6 entry module that imports the scenario script as {@code
     *     ./script.js} and sets the load profile; {@code null} runs the script itself
     * @param stopAfterSec the worker stops k6 this many seconds after starting it, if it is still running:
     *     the run's duration plus a grace period (US-22); {@code 0} means no limit of the Control Service
     * @param k6Cpus CPUs of the k6 container (US-08, the administrator's setting when the run started);
     *     {@code 0} means the worker's own default
     * @param k6MemoryMb memory of the k6 container in MB, swap included; {@code 0} means the worker's own
     *     default
     */
    public record Assign(
            long runId,
            long segmentId,
            int attempt,
            String scriptRef,
            String segment,
            String sequence,
            List<String> k6Args,
            Map<String, String> env,
            String entryScript,
            int stopAfterSec,
            double k6Cpus,
            int k6MemoryMb)
            implements Command {
        public Assign {
            k6Args = k6Args == null ? List.of() : List.copyOf(k6Args);
            env = env == null ? Map.of() : Map.copyOf(env);
        }
    }

    /** Stop the k6 container of this segment: the Control Service no longer counts it as running. */
    public record Cancel(long segmentId) implements Command {}

    /**
     * One second of metrics from one worker (T-05).
     *
     * @param epochSecond the whole UTC second the samples belong to (Unix time), from k6's own timestamps.
     *     All workers use this one clock axis, so their values for a second describe the same moment and
     *     can be merged (US-10)
     * @param digest base64 of a serialized t-digest of {@code http_req_duration} (ms), see {@code
     *     dev.ltp.common.digest.DigestCodec}; empty digest if no request ended in this second
     * @param reqs requests that ended in this second ({@code http_reqs})
     * @param failed of those, the failed ones ({@code http_req_failed})
     * @param vus most active VUs k6 reported in this second ({@code vus})
     */
    public record SecondMetrics(long epochSecond, String digest, long reqs, long failed, int vus) {}

    /**
     * Seconds of one segment attempt, oldest first. A worker resends seconds whose batch failed; the
     * Control Service keeps the first copy of each second. Also counts as a heartbeat.
     */
    public record MetricsBatch(int attempt, List<SecondMetrics> seconds) {
        public MetricsBatch {
            seconds = seconds == null ? List.of() : List.copyOf(seconds);
        }
    }

    /**
     * The segment ended.
     *
     * @param exitCode k6 exit code, or {@code -1} if k6 could not be started
     * @param k6Summary optional end-of-test summary from k6
     * @param error why the segment failed in a way the exit code does not tell: the worker could not run
     *     it (script download or Docker failure, {@code exitCode} -1), or it stopped k6 because it ran past
     *     {@link Assign#stopAfterSec} ({@code exitCode} is then k6's, usually 105); else {@code null}. A
     *     report with an error always fails the segment.
     */
    public record FinishRequest(int attempt, int exitCode, String k6Summary, String error) {}
}
