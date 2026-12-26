package dev.ltp.control.run;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import dev.ltp.common.protocol.WorkerProtocol;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** A worker played by the test through the real worker protocol endpoints. */
public final class FakeWorker {

    final long id;
    final String name;
    private final String secret;
    private final MockMvc mvc;
    private final JsonMapper json;

    private FakeWorker(long id, String name, String secret, MockMvc mvc, JsonMapper json) {
        this.id = id;
        this.name = name;
        this.secret = secret;
        this.mvc = mvc;
        this.json = json;
    }

    public static FakeWorker register(MockMvc mvc, JsonMapper json, String registrationToken, String name) throws Exception {
        return register(mvc, json, registrationToken, name, 2, 4096);
    }

    /** A worker whose host has {@code cpus} CPUs and {@code memMb} MB (US-08: k6 must fit). */
    static FakeWorker register(MockMvc mvc, JsonMapper json, String registrationToken, String name, int cpus, int memMb)
            throws Exception {
        String body = mvc.perform(post(WorkerProtocol.BASE_PATH + "/workers/register")
                        .header(WorkerProtocol.REGISTRATION_TOKEN_HEADER, registrationToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of("name", name, "version", "0.1.0", "cpus", cpus, "memMb", memMb))))
                .andExpect(status().isOk())
                .andReturn()
                .getResponse()
                .getContentAsString();
        JsonNode registered = json.readTree(body);
        return new FakeWorker(registered.path("workerId").asLong(), name, registered.path("workerSecret").asString(), mvc, json);
    }

    /** Idle heartbeat; returns the commands of the answer. */
    List<JsonNode> idle() throws Exception {
        return heartbeat("ONLINE", null);
    }

    /** Heartbeat of a worker whose k6 runs {@code segmentId} (null while k6 is still starting). */
    List<JsonNode> busy(Long segmentId) throws Exception {
        return heartbeat("BUSY", segmentId);
    }

    List<JsonNode> heartbeat(String status, Long activeSegment) throws Exception {
        Map<String, Object> request = new HashMap<>();
        request.put("status", status);
        request.put("activeSegment", activeSegment);
        String body = mvc.perform(post(WorkerProtocol.BASE_PATH + "/workers/" + id + "/heartbeat")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + secret)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(request)))
                .andExpect(status().isOk())
                .andReturn()
                .getResponse()
                .getContentAsString();
        List<JsonNode> commands = new ArrayList<>();
        json.readTree(body).path("commands").forEach(commands::add);
        return commands;
    }

    /** Clean shutdown: the worker is OFFLINE at once (US-06). */
    void deregister() throws Exception {
        mvc.perform(post(WorkerProtocol.BASE_PATH + "/workers/" + id + "/deregister")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + secret))
                .andExpect(status().is2xxSuccessful());
    }

    /** The single ASSIGN command of an idle heartbeat. */
    JsonNode takeAssignment() throws Exception {
        List<JsonNode> commands = idle();
        if (commands.size() != 1 || !commands.getFirst().path("type").asString().equals("ASSIGN")) {
            throw new AssertionError("expected one ASSIGN for worker " + name + ", got " + commands);
        }
        return commands.getFirst();
    }

    ResultActions finish(long segmentId, int attempt, int exitCode, String error) throws Exception {
        return finish(segmentId, attempt, exitCode, error, null);
    }

    /** The end of a segment whose k6 logged errors (T-15). */
    ResultActions finishWithErrors(long segmentId, int exitCode, String k6Errors) throws Exception {
        Map<String, Object> request = new HashMap<>();
        request.put("attempt", 1);
        request.put("exitCode", exitCode);
        request.put("k6Errors", k6Errors);
        return finish(segmentId, request);
    }

    /** The end of a segment whose k6 sent a request to {@code foreignHost} (T-06), or none if null. */
    ResultActions finish(long segmentId, int attempt, int exitCode, String error, String foreignHost) throws Exception {
        Map<String, Object> request = new HashMap<>();
        request.put("attempt", attempt);
        request.put("exitCode", exitCode);
        request.put("error", error);
        if (foreignHost != null) {
            request.put("foreignHost", foreignHost);
        }
        return finish(segmentId, request);
    }

    private ResultActions finish(long segmentId, Map<String, Object> request) throws Exception {
        return mvc.perform(post(WorkerProtocol.BASE_PATH + "/segments/" + segmentId + "/finish")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + secret)
                .contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsString(request)));
    }

    /** A metrics batch (T-05) as JSON, e.g. from {@link #second}. */
    ResultActions metrics(long segmentId, int attempt, List<Map<String, Object>> seconds) throws Exception {
        return mvc.perform(post(WorkerProtocol.BASE_PATH + "/segments/" + segmentId + "/metrics")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + secret)
                .contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsString(Map.of("attempt", attempt, "seconds", seconds))));
    }

    /** One second of metrics with a digest of {@code durations} (ms). */
    static Map<String, Object> second(long epochSecond, long reqs, long failed, int vus, double... durations) {
        var digest = dev.ltp.common.digest.DigestCodec.newDigest();
        for (double duration : durations) {
            digest.add(duration);
        }
        return Map.of("epochSecond", epochSecond, "digest", dev.ltp.common.digest.DigestCodec.toBase64(digest),
                "reqs", reqs, "failed", failed, "vus", vus);
    }

    ResultActions script(String scriptRef) throws Exception {
        return mvc.perform(get(WorkerProtocol.BASE_PATH + "/scenario-versions/" + scriptRef + "/script")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + secret)
                .accept(MediaType.TEXT_PLAIN, MediaType.APPLICATION_PROBLEM_JSON));
    }
}
