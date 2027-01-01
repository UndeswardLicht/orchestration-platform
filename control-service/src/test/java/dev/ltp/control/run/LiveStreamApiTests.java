package dev.ltp.control.run;

import static dev.ltp.control.BrowserCsrf.browserCsrf;
import static dev.ltp.control.auth.AuthTestSupport.PASSWORD;
import static dev.ltp.control.auth.AuthTestSupport.TEST_LOGIN_PREFIX;
import static dev.ltp.control.auth.AuthTestSupport.login;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.asyncDispatch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.request;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import dev.ltp.control.IntegrationTest;
import dev.ltp.control.auth.Role;
import dev.ltp.control.auth.UserRepository;
import dev.ltp.control.auth.UserService;
import dev.ltp.control.metrics.ClusterService;
import dev.ltp.control.regression.Verdict;
import dev.ltp.control.regression.VerdictService;
import dev.ltp.control.scenario.ScenarioService;
import dev.ltp.control.worker.WorkerProperties;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Random;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * US-09 through the API, what a client gets when it connects: the run, the seconds stored so far (or only
 * those after {@code Last-Event-ID}), and for an ended run its summary, after which the stream ends. Also
 * masking for a VIEWER, in the stream and in the REST reads. Rolled back; {@link LivePushTests} checks the
 * events pushed after connecting, which need committed data.
 */
@IntegrationTest
@Transactional
class LiveStreamApiTests {

    @Autowired
    VerdictService verdicts;

    @Autowired
    MockMvc mvc;

    @Autowired
    JsonMapper json;

    @Autowired
    JdbcTemplate jdbc;

    @Autowired
    UserService userService;

    @Autowired
    UserRepository users;

    @Autowired
    ScenarioService scenarioService;

    @Autowired
    WorkerProperties workerProperties;

    @Autowired
    ClusterService cluster;

    @Autowired
    jakarta.persistence.EntityManager entityManager;

    MockHttpSession developer;
    String developerLogin;

    final Random random = new Random(20261205);

    @BeforeEach
    void onlyTheTestsOwnWorkersAreFree() throws Exception {
        jdbc.update("update workers set status = 'OFFLINE'");
        developerLogin = TEST_LOGIN_PREFIX + "developer-" + System.nanoTime();
        userService.create(developerLogin, null, PASSWORD, Role.DEVELOPER);
        developer = login(mvc, developerLogin, PASSWORD);
    }

    /** A going run with two workers that reported seconds s and s + 1; returns {run id, s}. */
    long[] runWithTwoSeconds() throws Exception {
        FakeWorker one = worker();
        FakeWorker two = worker();
        long runId = start(2);
        long segmentOne = RunApiTests.startK6(one);
        long segmentTwo = RunApiTests.startK6(two);
        long s = Instant.now().getEpochSecond() - 2;
        for (long second = s; second <= s + 1; second++) {
            one.metrics(segmentOne, 1, List.of(ClusterApiTests.second(second, latencies(30), 1, 5))).andExpect(status().isNoContent());
            two.metrics(segmentTwo, 1, List.of(ClusterApiTests.second(second, latencies(20), 0, 5))).andExpect(status().isNoContent());
        }
        entityManager.flush();
        cluster.aggregate(runId, Instant.now());
        return new long[] {runId, s};
    }

    /** A COMPLETED run of one worker and 40 requests, with its summary and verdict. */
    long endedRun() throws Exception {
        FakeWorker one = worker();
        long runId = start(1);
        long segment = RunApiTests.startK6(one);
        long s = Instant.now().getEpochSecond() - 2;
        one.metrics(segment, 1, List.of(ClusterApiTests.second(s, latencies(40), 0, 5))).andExpect(status().isNoContent());
        one.finish(segment, 1, 0, null).andExpect(status().is2xxSuccessful());
        entityManager.flush();
        cluster.aggregate(runId, Instant.now());
        // The stream ends only once the verdict is stored too (US-13); written with plain SQL, so the cached run goes
        assertThat(verdicts.decide(runId, Instant.now())).contains(Verdict.NO_BASELINE);
        entityManager.clear();
        return runId;
    }

    @Test
    void onConnectTheStreamSendsTheRunThenEverySecondAndStaysOpenWhileTheRunGoes() throws Exception {
        long[] run = runWithTwoSeconds();

        MvcResult result = mvc.perform(get("/api/v1/runs/" + run[0] + "/stream").session(developer).accept(MediaType.TEXT_EVENT_STREAM))
                .andExpect(request().asyncStarted())
                .andReturn();

        List<Event> events = events(result);
        assertThat(events).extracting(Event::name).containsExactly("status", "second", "second");
        assertThat(events.getFirst().retry()).as("the browser reconnects after 2 s").isEqualTo("2000");
        JsonNode status = json.readTree(events.getFirst().data());
        assertThat(status.path("run").path("id").asLong()).isEqualTo(run[0]);
        assertThat(status.path("run").path("status").asString()).isEqualTo("RUNNING");
        assertThat(status.path("run").path("startedBy").asString()).isEqualTo(developerLogin);
        assertThat(status.path("segments")).hasSize(2);

        Event first = events.get(1);
        assertThat(first.id()).as("Last-Event-ID = epoch second").isEqualTo(Long.toString(run[1]));
        JsonNode second = json.readTree(first.data());
        assertThat(second.path("metrics").path("second").asString()).isEqualTo(Instant.ofEpochSecond(run[1]).toString());
        assertThat(second.path("metrics").path("workers").asInt()).isEqualTo(2);
        assertThat(second.path("metrics").path("requests").asLong()).isEqualTo(50);
        assertThat(second.path("metrics").path("failed").asLong()).isEqualTo(1);
        assertThat(second.path("metrics").path("p95").asDouble()).isPositive();
        assertThat(second.path("segments").valueStream().map(s -> s.path("requests").asLong()).toList())
                .as("per segment").containsExactlyInAnyOrder(30L, 20L);
        assertThat(second.path("segments").valueStream().map(s -> s.path("index").asInt()).toList()).containsExactly(0, 1);
        assertThat(second.path("workerReportedAt").isNull()).isFalse();
        assertThat(second.path("closedAt").isNull()).isFalse();
        assertThat(events.get(2).id()).isEqualTo(Long.toString(run[1] + 1));

        assertThat(result.getResponse().getContentType()).startsWith(MediaType.TEXT_EVENT_STREAM_VALUE);
        assertThat(result.getRequest().getAsyncContext()).as("still open").isNotNull();
    }

    @Test
    void aReconnectWithLastEventIdGetsOnlyTheSecondsAfterIt() throws Exception {
        long[] run = runWithTwoSeconds();

        MvcResult result = mvc.perform(get("/api/v1/runs/" + run[0] + "/stream")
                        .session(developer)
                        .header("Last-Event-ID", Long.toString(run[1])))
                .andExpect(request().asyncStarted())
                .andReturn();

        List<Event> events = events(result);
        assertThat(events).extracting(Event::name).containsExactly("status", "second");
        assertThat(events.get(1).id()).isEqualTo(Long.toString(run[1] + 1));
    }

    @Test
    void aBrokenLastEventIdReplaysEverything() throws Exception {
        long[] run = runWithTwoSeconds();

        MvcResult result = mvc.perform(get("/api/v1/runs/" + run[0] + "/stream").session(developer).header("Last-Event-ID", "abc"))
                .andExpect(request().asyncStarted())
                .andReturn();

        assertThat(events(result)).extracting(Event::name).containsExactly("status", "second", "second");
    }

    @Test
    void anEndedRunGetsItsSummaryAndThenTheStreamEnds() throws Exception {
        long runId = endedRun();

        MvcResult result = mvc.perform(get("/api/v1/runs/" + runId + "/stream").session(developer))
                .andExpect(request().asyncStarted())
                .andReturn();
        result.getAsyncResult(5_000);

        List<Event> events = events(result);
        assertThat(events).extracting(Event::name).containsExactly("status", "second", "summary");
        JsonNode summary = json.readTree(events.getLast().data());
        assertThat(summary.path("run").path("status").asString()).isEqualTo("COMPLETED");
        assertThat(summary.path("summary").path("done").asBoolean()).isTrue();
        assertThat(summary.path("summary").path("requests").asLong()).isEqualTo(40);
        assertThat(summary.path("run").path("verdict").asString()).isEqualTo("NO_BASELINE");
        assertThat(summary.path("verdict").path("verdict").asString()).isEqualTo("NO_BASELINE");
    }

    /** DEF-16: the container's last dispatch of a stream comes after the sign-out; it logged an error each time. */
    @Test
    void aStreamThatEndsAfterTheSignOutIsNotRefused() throws Exception {
        long runId = endedRun();
        MvcResult stream = mvc.perform(get("/api/v1/runs/" + runId + "/stream").session(developer))
                .andExpect(request().asyncStarted())
                .andReturn();
        stream.getAsyncResult(5_000);

        developer.invalidate();

        mvc.perform(asyncDispatch(stream)).andExpect(status().isOk());
        mvc.perform(get("/api/v1/runs/" + runId + "/stream")).andExpect(status().isUnauthorized());
    }

    @Test
    void aViewerSeesMaskedLoginsAndTargetsInTheStreamAndInTheRunItself() throws Exception {
        long[] run = runWithTwoSeconds();
        String viewerLogin = TEST_LOGIN_PREFIX + "viewer-" + System.nanoTime();
        userService.create(viewerLogin, null, PASSWORD, Role.VIEWER);
        MockHttpSession viewer = login(mvc, viewerLogin, PASSWORD);
        String masked = developerLogin.substring(0, 1) + "***";

        MvcResult result = mvc.perform(get("/api/v1/runs/" + run[0] + "/stream").session(viewer))
                .andExpect(request().asyncStarted())
                .andReturn();
        JsonNode status = json.readTree(events(result).getFirst().data());
        assertThat(status.path("run").path("startedBy").asString()).isEqualTo(masked);

        mvc.perform(get("/api/v1/runs/" + run[0]).session(viewer))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.run.startedBy").value(masked));
        mvc.perform(get("/api/v1/runs").session(viewer))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items[0].startedBy").value(masked));
        mvc.perform(get("/api/v1/runs/" + run[0]).session(developer))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.run.startedBy").value(developerLogin));
    }

    @Test
    void anUnknownRunIsNotFound() throws Exception {
        mvc.perform(get("/api/v1/runs/999999999/stream").session(developer).accept(MediaType.TEXT_EVENT_STREAM, MediaType.ALL))
                .andExpect(status().isNotFound());
    }

    @Test
    void everyRoleReadsTheOverview() throws Exception {
        String viewerLogin = TEST_LOGIN_PREFIX + "viewer-" + System.nanoTime();
        userService.create(viewerLogin, null, PASSWORD, Role.VIEWER);

        for (MockHttpSession session : List.of(developer, login(mvc, viewerLogin, PASSWORD))) {
            mvc.perform(get("/api/v1/live/overview").session(session))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.workers.online").isNumber())
                    .andExpect(jsonPath("$.runs").isArray())
                    .andExpect(jsonPath("$.last10s.seconds").value(10))
                    .andExpect(jsonPath("$.last60s.seconds").value(60))
                    .andExpect(jsonPath("$.history.length()").value(60));
        }
    }

    @Test
    void theOverviewStreamStartsWithTheCurrentOverview() throws Exception {
        MvcResult result = mvc.perform(get("/api/v1/live/overview/stream").session(developer))
                .andExpect(request().asyncStarted())
                .andReturn();

        List<Event> events = events(result);
        assertThat(events).extracting(Event::name).startsWith("overview");
        assertThat(json.readTree(events.getFirst().data()).path("history")).hasSize(60);
    }

    // --- Helpers -------------------------------------------------------------------------------------------

    /** One parsed server-sent event. */
    record Event(String name, String id, String data, String retry) {}

    static List<Event> events(MvcResult result) throws Exception {
        return parse(result.getResponse().getContentAsString());
    }

    /**
     * Parses {@code text/event-stream}; comment lines (pings) are skipped. As in a browser, an event counts
     * only once the blank line that ends it has arrived: a poll can see an event that is still being written.
     */
    static List<Event> parse(String body) {
        List<Event> events = new ArrayList<>();
        String text = body.replace("\r\n", "\n");
        String complete = text.substring(0, text.lastIndexOf("\n\n") + 1);
        for (String block : complete.split("\n\n")) {
            String name = "message";
            String id = null;
            String retry = null;
            StringBuilder data = new StringBuilder();
            boolean any = false;
            for (String line : block.split("\n")) {
                if (line.isEmpty() || line.startsWith(":")) {
                    continue;
                }
                int colon = line.indexOf(':');
                String field = colon < 0 ? line : line.substring(0, colon);
                String value = colon < 0 ? "" : line.substring(colon + 1).replaceFirst("^ ", "");
                switch (field) {
                    case "event" -> name = value;
                    case "id" -> id = value;
                    case "retry" -> retry = value;
                    case "data" -> data.append(data.isEmpty() ? "" : "\n").append(value);
                    default -> {}
                }
                any = any || field.equals("data");
            }
            if (any) {
                events.add(new Event(name, id, data.toString(), retry));
            }
        }
        return events;
    }

    double[] latencies(int count) {
        double[] values = new double[count];
        for (int i = 0; i < count; i++) {
            values[i] = 40 * Math.exp(0.45 * random.nextGaussian());
        }
        return values;
    }

    FakeWorker worker() throws Exception {
        return FakeWorker.register(mvc, json, workerProperties.registrationToken(), "it-live-worker-" + System.nanoTime());
    }

    long start(int workers) throws Exception {
        long adminId = users.findActiveByLogin(IntegrationTest.ADMIN_LOGIN).orElseThrow().getId();
        long scenarioId = scenarioService.create("it-live-scenario-" + System.nanoTime(), null, RunApiTests.SCRIPT, adminId).id();
        Map<String, Object> body = RunApiTests.body(scenarioId, workers);
        String response = mvc.perform(post("/api/v1/runs")
                        .session(developer)
                        .with(browserCsrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(body)))
                .andExpect(status().isAccepted())
                .andReturn()
                .getResponse()
                .getContentAsString();
        return json.readTree(response).path("runId").asLong();
    }
}
