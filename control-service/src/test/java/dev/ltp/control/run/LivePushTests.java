package dev.ltp.control.run;

import static dev.ltp.control.BrowserCsrf.browserCsrf;
import static dev.ltp.control.auth.AuthTestSupport.login;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.request;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import dev.ltp.control.DatabaseOwner;
import dev.ltp.control.IntegrationTest;
import dev.ltp.control.auth.UserRepository;
import dev.ltp.control.scenario.ScenarioService;
import dev.ltp.control.worker.WorkerProperties;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.Predicate;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * US-09 acceptance, end to end inside the Control Service with committed data: workers report through the
 * worker API, the aggregation closes the second, PostgreSQL NOTIFY carries the signal, the listener and the
 * processor turn it into an event, and the open stream gets it. AC: values reach the client at least every
 * 2 s; NFR-01: within 2 s of the worker's report. Not rolled back (NOTIFY is delivered on commit), so it
 * deletes the runs and workers it made; its scenario stays (versions are immutable, as in RunConcurrencyTests).
 * Its name does not start with "it-", so the scenario list test, which counts those, does not see it.
 */
@IntegrationTest
class LivePushTests {

    static final Duration NFR_01 = Duration.ofSeconds(2);

    @Autowired
    MockMvc mvc;

    @Autowired
    JsonMapper json;

    @Autowired
    JdbcTemplate jdbc;

    @Autowired
    DatabaseOwner owner;

    @Autowired
    UserRepository users;

    @Autowired
    ScenarioService scenarioService;

    @Autowired
    WorkerProperties workerProperties;

    final List<Long> runs = new ArrayList<>();
    final List<String> workers = new ArrayList<>();

    @AfterEach
    void deleteWhatTheTestMade() {
        for (long runId : runs) {
            for (String table : List.of("run_summary", "run_metrics", "metric_points")) {
                owner.update("delete from " + table + " where run_id = ?", runId);
            }
            owner.update("delete from run_segment_attempts where run_segment_id in (select id from run_segments where run_id = ?)", runId);
            owner.update("delete from run_segments where run_id = ?", runId);
            owner.update("delete from runs where id = ?", runId);
        }
        workers.forEach(name -> owner.update("delete from workers where name = ?", name));
    }

    @Test
    void aSecondReachesTheOpenStreamWithinTwoSecondsOfTheLastReportAndTheSummaryEndsIt() throws Exception {
        // Workers left ONLINE by other tests must not take a segment that nobody here starts
        jdbc.update("update workers set status = 'OFFLINE' where status in ('ONLINE', 'BUSY')");
        MockHttpSession admin = login(mvc, IntegrationTest.ADMIN_LOGIN, IntegrationTest.ADMIN_PASSWORD);
        FakeWorker one = worker();
        FakeWorker two = worker();
        long runId = start(admin, 2);
        long segmentOne = RunApiTests.startK6(one);
        long segmentTwo = RunApiTests.startK6(two);

        MvcResult stream = mvc.perform(get("/api/v1/runs/" + runId + "/stream").session(admin).accept(MediaType.TEXT_EVENT_STREAM))
                .andExpect(request().asyncStarted())
                .andReturn();
        assertThat(waitFor(stream, events -> !events.isEmpty(), Duration.ofSeconds(5)).getFirst().name()).isEqualTo("status");

        long s = Instant.now().getEpochSecond() - 1;
        one.metrics(segmentOne, 1, List.of(FakeWorker.second(s, 3, 0, 5, 40, 42, 44))).andExpect(status().isNoContent());
        two.metrics(segmentTwo, 1, List.of(FakeWorker.second(s, 2, 1, 5, 50, 300))).andExpect(status().isNoContent());
        Instant lastReport = Instant.now();

        List<LiveStreamApiTests.Event> events = waitFor(stream, all -> all.stream().anyMatch(e -> e.name().equals("second")), NFR_01.plusSeconds(3));
        Duration delay = Duration.between(lastReport, Instant.now());
        assertThat(delay).as("NFR-01: the second reaches the client within 2 s of the last worker's report").isLessThan(NFR_01);
        LiveStreamApiTests.Event second = events.stream().filter(e -> e.name().equals("second")).findFirst().orElseThrow();
        assertThat(second.id()).isEqualTo(Long.toString(s));
        JsonNode data = json.readTree(second.data());
        assertThat(data.path("metrics").path("workers").asInt()).as("closed on the last report, not by the grace").isEqualTo(2);
        assertThat(data.path("metrics").path("requests").asLong()).isEqualTo(5);
        assertThat(data.path("metrics").path("failed").asLong()).isEqualTo(1);
        Instant reported = Instant.parse(data.path("workerReportedAt").asString());
        Instant emitted = Instant.parse(data.path("emittedAt").asString());
        assertThat(Duration.between(reported, emitted)).as("server side of NFR-01").isLessThan(NFR_01);

        // Both workers finish: the run COMPLETES, its summary and its verdict are stored, the stream says so and ends
        one.finish(segmentOne, 1, 0, null).andExpect(status().is2xxSuccessful());
        two.finish(segmentTwo, 1, 0, null).andExpect(status().is2xxSuccessful());
        events = waitFor(stream, all -> all.stream().anyMatch(e -> e.name().equals("summary")), Duration.ofSeconds(10));
        assertThat(events).extracting(LiveStreamApiTests.Event::name).contains("status");
        JsonNode summary = json.readTree(events.getLast().data());
        assertThat(events.getLast().name()).isEqualTo("summary");
        assertThat(summary.path("run").path("status").asString()).isEqualTo("COMPLETED");
        assertThat(summary.path("summary").path("done").asBoolean()).isTrue();
        // US-13: the stream ends only once the verdict is stored, so the open page gets it live (RT-1)
        assertThat(summary.path("run").path("verdict").asString()).isEqualTo("NO_BASELINE");
        assertThat(summary.path("verdict").path("verdict").asString()).isEqualTo("NO_BASELINE");
        assertThat(summary.path("verdict").path("reason").asString()).contains("no baseline yet");
        stream.getAsyncResult(5_000);
    }

    /** Polls the stream's body until the events match, at most {@code timeout}. */
    static List<LiveStreamApiTests.Event> waitFor(MvcResult stream, Predicate<List<LiveStreamApiTests.Event>> done, Duration timeout)
            throws Exception {
        Instant until = Instant.now().plus(timeout);
        List<LiveStreamApiTests.Event> events = LiveStreamApiTests.events(stream);
        while (!done.test(events) && Instant.now().isBefore(until)) {
            Thread.sleep(20);
            events = LiveStreamApiTests.events(stream);
        }
        assertThat(done.test(events)).as("events within %s: %s", timeout, events).isTrue();
        return events;
    }

    FakeWorker worker() throws Exception {
        String name = "it-live-push-worker-" + System.nanoTime();
        workers.add(name);
        return FakeWorker.register(mvc, json, workerProperties.registrationToken(), name);
    }

    long start(MockHttpSession session, int workerCount) throws Exception {
        long adminId = users.findActiveByLogin(IntegrationTest.ADMIN_LOGIN).orElseThrow().getId();
        long scenarioId = scenarioService.create("live-push-" + System.nanoTime(), null, RunApiTests.SCRIPT, adminId).id();
        Map<String, Object> body = RunApiTests.body(scenarioId, workerCount);
        String response = mvc.perform(post("/api/v1/runs")
                        .session(session)
                        .with(browserCsrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(body)))
                .andExpect(status().isAccepted())
                .andReturn()
                .getResponse()
                .getContentAsString();
        long runId = json.readTree(response).path("runId").asLong();
        runs.add(runId);
        return runId;
    }
}
