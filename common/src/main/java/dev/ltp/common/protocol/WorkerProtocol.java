package dev.ltp.common.protocol;

import com.fasterxml.jackson.annotation.JsonSubTypes;
import com.fasterxml.jackson.annotation.JsonTypeInfo;
import io.swagger.v3.oas.annotations.media.DiscriminatorMapping;
import io.swagger.v3.oas.annotations.media.Schema;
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

    /** Longest {@link FinishRequest#k6Errors}, in characters. */
    public static final int MAX_K6_ERRORS = 4000;

    private WorkerProtocol() {}

    public enum WorkerStatus {
        ONLINE,
        BUSY,
        LOST,
        OFFLINE
    }

    public record RegisterRequest(String name, String version, int cpus, long memMb) {}

    @Schema(description = "The worker's id and its own secret for every later call")
    public record RegisterResponse(
            @Schema(description = "Id of the worker; the same name gets the same id again", example = "3")
                    long workerId,
            @Schema(
                            description = "Secret for the Authorization: Bearer header of every later call. Shown "
                                    + "only here; a new registration replaces it",
                            example = "9f2c4e7a1b8d4c3f8e6a5b2d1c0f9e8a")
                    String workerSecret) {}

    public record HeartbeatRequest(WorkerStatus status, Long activeSegment) {}

    @Schema(description = "What the worker must do now")
    public record HeartbeatResponse(
            @Schema(description = "Commands to carry out, in order; empty when there is nothing to do")
                    List<Command> commands) {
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
    @Schema(
            description = "A command for the worker; `type` tells which one",
            discriminatorProperty = "type",
            discriminatorMapping = {
                @DiscriminatorMapping(value = "ASSIGN", schema = Assign.class),
                @DiscriminatorMapping(value = "CANCEL", schema = Cancel.class)
            },
            subTypes = {Assign.class, Cancel.class})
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
     * @param allowedHost the run's verified target host (US-21), lower case. The worker stops k6 and fails
     *     the segment when k6 reports a request to any other host (T-06). {@code null} means no check
     */
    @Schema(description = "ASSIGN: run one execution segment of a run in a new k6 container")
    public record Assign(
            @Schema(description = "Run the segment belongs to", example = "101") long runId,
            @Schema(description = "Segment to run", example = "7") long segmentId,
            @Schema(description = "Attempt number; a reassigned segment gets the next one", example = "1")
                    int attempt,
            @Schema(description = "Id of the scenario version whose script to load", example = "12")
                    String scriptRef,
            @Schema(description = "k6 --execution-segment value", example = "1/4:2/4") String segment,
            @Schema(description = "k6 --execution-segment-sequence value", example = "0,1/4,2/4,3/4,1")
                    String sequence,
            @Schema(description = "Further k6 command-line flags", example = "[\"--no-usage-report\"]")
                    List<String> k6Args,
            @Schema(
                            description = "Environment variables of the k6 container",
                            example = "{\"BASE_URL\": \"http://demo-target:8090\"}")
                    Map<String, String> env,
            @Schema(
                            description = "Generated k6 entry module that imports the script and sets the load "
                                    + "profile; null runs the script itself",
                            nullable = true)
                    String entryScript,
            @Schema(
                            description = "Stop k6 this many seconds after its start if it still runs: the run's "
                                    + "duration plus a grace period; 0 means no limit",
                            example = "120")
                    int stopAfterSec,
            @Schema(description = "CPUs of the k6 container; 0 means the worker's default", example = "1.0")
                    double k6Cpus,
            @Schema(
                            description = "Memory of the k6 container in MB, swap included; 0 means the worker's "
                                    + "default",
                            example = "512")
                    int k6MemoryMb,
            @Schema(
                            description = "The run's verified target host, lower case. The worker stops k6 when k6 "
                                    + "reports a request to any other host and names that host in its end report; "
                                    + "null means no check",
                            example = "demo-target",
                            nullable = true)
                    String allowedHost)
            implements Command {
        public Assign {
            k6Args = k6Args == null ? List.of() : List.copyOf(k6Args);
            env = env == null ? Map.of() : Map.copyOf(env);
        }

        /** An assignment without the egress check (no {@link #allowedHost}). */
        public Assign(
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
                int k6MemoryMb) {
            this(runId, segmentId, attempt, scriptRef, segment, sequence, k6Args, env, entryScript, stopAfterSec,
                    k6Cpus, k6MemoryMb, null);
        }
    }

    /** Stop the k6 container of this segment: the Control Service no longer counts it as running. */
    @Schema(description = "CANCEL: stop the k6 container of this segment")
    public record Cancel(@Schema(description = "Segment to stop", example = "7") long segmentId)
            implements Command {}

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
     *     {@link Assign#stopAfterSec} ({@code exitCode} is then k6's, usually 105), or it stopped k6 because
     *     k6 reported a request to a host other than {@link Assign#allowedHost}; else {@code null}. A
     *     report with an error always fails the segment.
     * @param foreignHost the first host other than {@link Assign#allowedHost} that k6 reported a request to;
     *     the worker then stopped k6 and {@code error} says so (T-06). {@code null} if there was none
     * @param k6Errors what k6 itself logged as errors, one below the other (script line and message, at most {@link
     *     #MAX_K6_ERRORS} characters), whatever the exit code: k6 also ends with 0 if the script threw in every
     *     iteration (T-15). {@code null} if it logged none, or if k6 never ran
     */
    public record FinishRequest(int attempt, int exitCode, String k6Summary, String error, String foreignHost,
            String k6Errors) {

        /** A report without errors of k6. */
        public FinishRequest(int attempt, int exitCode, String k6Summary, String error, String foreignHost) {
            this(attempt, exitCode, k6Summary, error, foreignHost, null);
        }

        /** A report without a foreign host. */
        public FinishRequest(int attempt, int exitCode, String k6Summary, String error) {
            this(attempt, exitCode, k6Summary, error, null);
        }
    }
}
