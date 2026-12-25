package dev.ltp.control.history;

import static dev.ltp.control.auth.AuthTestSupport.PASSWORD;
import static dev.ltp.control.auth.AuthTestSupport.TEST_LOGIN_PREFIX;
import static dev.ltp.control.auth.AuthTestSupport.login;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import dev.ltp.control.IntegrationTest;
import dev.ltp.control.auth.Role;
import dev.ltp.control.auth.UserService;
import dev.ltp.control.baseline.BaselineFixture;
import dev.ltp.control.baseline.BaselineFixture.Results;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * US-20: {@code GET /api/v1/scenarios/{id}/trend?last=N}. The acceptance criterion (a scenario with at least 5 runs: the
 * p95 per run with the baseline marked), which runs are points, how many, and who may read. The rules themselves are in
 * {@link TrendTest}. The runs are written with plain SQL ({@link BaselineFixture}); every test is rolled back.
 */
@IntegrationTest
@Transactional
class TrendApiTests {

    static final Instant FIRST = Instant.parse("2026-12-01T00:00:00Z");

    @Autowired
    MockMvc mvc;

    @Autowired
    JsonMapper json;

    @Autowired
    JdbcTemplate jdbc;

    @Autowired
    UserService userService;

    BaselineFixture fixture;
    MockHttpSession developer;
    String developerLogin;
    long developerId;
    long scenarioId;
    int added;

    @BeforeEach
    void aScenario() throws Exception {
        fixture = new BaselineFixture(jdbc);
        developerLogin = TEST_LOGIN_PREFIX + "trend-" + System.nanoTime();
        userService.create(developerLogin, null, PASSWORD, Role.DEVELOPER);
        developerId = jdbc.queryForObject("select id from users where login = ?", Long.class, developerLogin);
        developer = login(mvc, developerLogin, PASSWORD);
        scenarioId = fixture.scenario(developerId);
    }

    // --- Acceptance criterion ------------------------------------------------------------------------

    @Test
    void givenAScenarioWithFiveRunsThenItsTrendHasTheP95OfEachRunAndTheBaseline() throws Exception {
        long baseline = run(80);
        List<Long> later = List.of(run(82), run(85), run(89), run(94));
        fixture.baseline(scenarioId, baseline, developerId);

        JsonNode trend = trend(20);

        assertThat(ids(trend)).as("oldest first").containsExactly(baseline, later.get(0), later.get(1), later.get(2), later.get(3));
        assertThat(trend.path("points").valueStream().map(point -> point.path("p95").asDouble()))
                .containsExactly(80.0, 82.0, 85.0, 89.0, 94.0);
        assertThat(trend.path("baseline").path("runId").asLong()).isEqualTo(baseline);
        assertThat(trend.path("baseline").path("p95").asDouble()).isEqualTo(80);
        assertThat(trend.path("referenceRunId").asLong()).isEqualTo(baseline);
        assertThat(trend.path("points").get(1).path("createdAt").asString()).isEqualTo("2026-12-01T01:00:00Z");
    }

    // --- Which runs are points -----------------------------------------------------------------------

    @Test
    void endedRunsOfEveryVersionWithResultsArePointsAndPartialOnesSaySo() throws Exception {
        long completed = run(80);
        fixture.version(scenarioId, 2, developerId);
        long cancelled = at(fixture.run(scenarioId, 2, developerId, "CANCELLED", Results.PARTIAL, 120));
        long failed = at(fixture.run(scenarioId, 1, developerId, "FAILED", Results.PARTIAL, 130));
        at(fixture.run(scenarioId, 1, developerId, "RUNNING", Results.NONE, 0));
        at(fixture.run(scenarioId, 1, developerId, "FAILED", Results.NONE, 0));
        at(fixture.run(scenarioId, developerId, "COMPLETED", null, null, null, 0, 0, 0));
        at(fixture.run(fixture.scenario(developerId), 1, developerId, "COMPLETED", Results.COMPLETE, 70));

        JsonNode trend = trend(20);

        assertThat(ids(trend)).as("not running, without results, without requests, or of another scenario")
                .containsExactly(completed, cancelled, failed);
        JsonNode points = trend.path("points");
        assertThat(points.valueStream().map(point -> point.path("partial").asBoolean())).containsExactly(false, true, true);
        assertThat(points.valueStream().map(point -> point.path("status").asString())).containsExactly("COMPLETED", "CANCELLED", "FAILED");
        assertThat(points.valueStream().map(point -> point.path("scenarioVersion").asInt())).containsExactly(1, 2, 1);
        assertThat(trend.path("baseline").isNull()).isTrue();
        assertThat(trend.path("referenceRunId").asLong()).as("without a baseline, the newest point").isEqualTo(failed);
    }

    @Test
    void lastKeepsTheNewestRunsAndTheBaselineStays() throws Exception {
        long baseline = run(80);
        fixture.baseline(scenarioId, baseline, developerId);
        run(81);
        long fourth = run(82);
        long fifth = run(83);

        assertThat(ids(trend(2))).containsExactly(fourth, fifth);
        assertThat(ids(trend(1))).containsExactly(fifth);
        assertThat(trend(2).path("baseline").path("runId").asLong()).isEqualTo(baseline);
    }

    @Test
    void anotherLoadIsNamedAndTheVerdictIsTheStoredOne() throws Exception {
        long baseline = run(80);
        fixture.baseline(scenarioId, baseline, developerId);
        long bigger = run(140);
        jdbc.update("update runs set vus = 400, worker_count = 4 where id = ?", bigger);
        long rate = run(90);
        jdbc.update("""
                update runs set profile_type = 'constant-arrival-rate', vus = null, rate = 50, pre_allocated_vus = 10, max_vus = 20
                where id = ?""", rate);

        JsonNode points = trend(20).path("points");

        assertThat(points.get(0).path("differsIn").isEmpty()).isTrue();
        assertThat(points.get(1).path("differsIn").valueStream().map(JsonNode::asString)).containsExactly("LOAD", "WORKERS");
        assertThat(points.get(2).path("differsIn").valueStream().map(JsonNode::asString)).containsExactly("LOAD");
        String stored = jdbc.queryForObject("select verdict from runs where id = ?", String.class, bigger);
        assertThat(points.get(1).path("verdict").asString(null)).isEqualTo(stored);
    }

    @Test
    void aScenarioWithoutRunsHasAnEmptyTrend() throws Exception {
        JsonNode trend = trend(20);

        assertThat(trend.path("points").isEmpty()).isTrue();
        assertThat(trend.path("baseline").isNull()).isTrue();
        assertThat(trend.path("referenceRunId").isNull()).isTrue();
    }

    // --- How many ------------------------------------------------------------------------------------

    @Test
    void theDefaultIsTwentyAndAHundredAreReadWithinOneSecondFromAThousandRuns() throws Exception {
        jdbc.update("""
                insert into runs (scenario_version_id, target_url, target_host, profile_type, vus, duration_sec, worker_count,
                                  status, started_by, source, created_at, started_at, finished_at)
                select v.id, 'http://demo-target:8090', 'demo-target', 'constant-vus', 10, 30, 1, 'COMPLETED', ?, 'UI',
                       ?::timestamptz + make_interval(mins => n), ?::timestamptz + make_interval(mins => n, secs => 3),
                       ?::timestamptz + make_interval(mins => n, secs => 40)
                from scenario_versions v cross join generate_series(1, 1000) as n
                where v.scenario_id = ?""",
                developerId, Timestamp.from(FIRST), Timestamp.from(FIRST), Timestamp.from(FIRST), scenarioId);
        jdbc.update("""
                insert into run_summary (run_id, window_from, window_to, seconds, warmup_left_out, reqs, failed, rps, error_rate,
                                         p50, p95, p99, mean, max, digest, partial, points, computed_at)
                select r.id, r.started_at, r.finished_at, 25, true, 1250, 5, 50, 0.004, 40, 80, 240, 50, 800, '\\x00', false, 25, now()
                from runs r join scenario_versions v on v.id = r.scenario_version_id where v.scenario_id = ?""", scenarioId);

        JsonNode byDefault = json.readTree(mvc.perform(get("/api/v1/scenarios/{id}/trend", scenarioId).session(developer))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString());
        assertThat(byDefault.path("points").size()).isEqualTo(20);

        long started = System.nanoTime();
        JsonNode trend = trend(100);
        Duration took = Duration.ofNanos(System.nanoTime() - started);

        assertThat(trend.path("points").size()).isEqualTo(100);
        assertThat(trend.path("points").get(99).path("createdAt").asString()).as("the newest one last").isEqualTo("2026-12-01T16:40:00Z");
        assertThat(took).isLessThan(Duration.ofSeconds(1));
    }

    @ParameterizedTest(name = "last={0}")
    @ValueSource(strings = {"0", "101", "-1", "many"})
    void aWrongLastIs400NamingIt(String last) throws Exception {
        mvc.perform(get("/api/v1/scenarios/{id}/trend", scenarioId).param("last", last).session(developer))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errors[0].field").value("last"))
                .andExpect(jsonPath("$.errors[0].message")
                        .value(last.equals("many") ? "must be a whole number" : "must be between 1 and 100"));
    }

    @Test
    void anUnknownScenarioIs404() throws Exception {
        mvc.perform(get("/api/v1/scenarios/{id}/trend", Long.MAX_VALUE).session(developer))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.detail").value("No scenario with id " + Long.MAX_VALUE));
    }

    // --- Who may read --------------------------------------------------------------------------------

    @Test
    void aViewerReadsTheSameTrendWhichHoldsNoLoginAndNoUrl() throws Exception {
        long baseline = run(80);
        fixture.baseline(scenarioId, baseline, developerId);
        jdbc.update("update runs set target_url = 'http://demo-target:8090/shop?key=s3cret' where id = ?", run(90));
        String viewerLogin = TEST_LOGIN_PREFIX + "trend-viewer-" + System.nanoTime();
        userService.create(viewerLogin, null, PASSWORD, Role.VIEWER);

        String body = mvc.perform(get("/api/v1/scenarios/{id}/trend", scenarioId).session(login(mvc, viewerLogin, PASSWORD)))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();

        assertThat(json.readTree(body)).isEqualTo(trend(20));
        assertThat(body).doesNotContain(developerLogin, "s3cret", "demo-target");
        assertThat(json.readTree(body).path("points").get(1).path("differsIn").get(0).asString()).isEqualTo("TARGET");
    }

    // --- Helpers -------------------------------------------------------------------------------------

    /** The scenario's next COMPLETED run, requested an hour after the one before. */
    private long run(double p95) {
        return at(fixture.run(scenarioId, 1, developerId, "COMPLETED", Results.COMPLETE, p95));
    }

    private long at(long runId) {
        jdbc.update("update runs set created_at = ? where id = ?", Timestamp.from(FIRST.plus(Duration.ofHours(added++))), runId);
        return runId;
    }

    private JsonNode trend(int last) throws Exception {
        return json.readTree(mvc.perform(get("/api/v1/scenarios/{id}/trend", scenarioId).param("last", Integer.toString(last)).session(developer))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString());
    }

    private static List<Long> ids(JsonNode trend) {
        return trend.path("points").valueStream().map(point -> point.path("runId").asLong()).toList();
    }
}
