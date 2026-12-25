package dev.ltp.control.history;

import static dev.ltp.control.auth.AuthTestSupport.PASSWORD;
import static dev.ltp.control.auth.AuthTestSupport.TEST_LOGIN_PREFIX;
import static dev.ltp.control.auth.AuthTestSupport.login;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import dev.ltp.control.IntegrationTest;
import dev.ltp.control.auth.Role;
import dev.ltp.control.auth.UserService;
import dev.ltp.control.baseline.BaselineFixture;
import dev.ltp.control.baseline.BaselineFixture.Results;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * US-19: {@code GET /api/v1/runs/compare?a=&b=}. The acceptance criterion (two completed runs of one scenario: values
 * and differences in % for p95, p99, error rate and RPS), what is refused and why, what is compared with a warning,
 * and masking for viewers (RT-2). The rules themselves are in {@link RunComparisonTest}. The runs are written with
 * plain SQL ({@link BaselineFixture}); every test is rolled back.
 */
@IntegrationTest
@Transactional
class RunComparisonApiTests {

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
    long before;

    @BeforeEach
    void aScenarioWithACompletedRun() throws Exception {
        fixture = new BaselineFixture(jdbc);
        developerLogin = TEST_LOGIN_PREFIX + "compare-" + System.nanoTime();
        userService.create(developerLogin, null, PASSWORD, Role.DEVELOPER);
        developerId = jdbc.queryForObject("select id from users where login = ?", Long.class, developerLogin);
        developer = login(mvc, developerLogin, PASSWORD);
        scenarioId = fixture.scenario(developerId);
        before = fixture.run(scenarioId, developerId, "COMPLETED", 100.0, 300.0, 40.0, 50, 0.004, 1250);
    }

    // --- Acceptance criterion ------------------------------------------------------------------------

    @Test
    void givenTwoCompletedRunsOfOneScenarioThenEveryMetricHasBothValuesAndTheDifferenceInPercent() throws Exception {
        long after = fixture.run(scenarioId, developerId, "COMPLETED", 130.0, 306.0, 36.0, 45, 0.008, 1125);

        JsonNode compared = compare(before, after);

        assertThat(compared.path("a").path("run").path("id").asLong()).isEqualTo(before);
        assertThat(compared.path("b").path("run").path("id").asLong()).isEqualTo(after);
        assertThat(compared.path("b").path("summary").path("p95").asDouble()).isEqualTo(130);
        metric(compared, "P95", 100, 130, 30, 30, "WORSE");
        metric(compared, "P99", 300, 306, 6, 2, "SAME");
        metric(compared, "ERROR_RATE", 0.004, 0.008, 0.004, 100, "WORSE");
        metric(compared, "RPS", 50, 45, -5, -10, "WORSE");
        metric(compared, "AVG", 40, 36, -4, -10, "BETTER");
        assertThat(compared.path("warnings").isEmpty()).as("set up the same way").isTrue();
    }

    @Test
    void swappingTheRunsTurnsTheDirectionAround() throws Exception {
        long after = fixture.run(scenarioId, developerId, "COMPLETED", 130.0, 300.0, 40.0, 50, 0.004, 1250);

        metric(compare(after, before), "P95", 130, 100, -30, -23.0769230769, "BETTER");
    }

    @Test
    void theP95OfEverySecondIsAlignedByElapsedTime() throws Exception {
        long after = fixture.run(scenarioId, developerId, "COMPLETED", 130.0, 300.0, 40.0, 50, 0.004, 1250);
        jdbc.update("update runs set started_at = started_at - interval '1 hour' where id = ?", before);
        seconds(before, 70);
        seconds(after, 90);

        JsonNode points = compare(before, after).path("p95PerSecond");

        assertThat(points.size()).isEqualTo(3);
        for (int i = 0; i < 3; i++) {
            assertThat(points.get(i).path("second").asInt()).isEqualTo(i);
            assertThat(points.get(i).path("a").asDouble()).isEqualTo(70 + i);
            assertThat(points.get(i).path("b").asDouble()).isEqualTo(90 + i);
        }
    }

    // --- Compared with a warning ---------------------------------------------------------------------

    @Test
    void aCancelledRunOfAnotherVersionIsComparedWithWarnings() throws Exception {
        fixture.version(scenarioId, 2, developerId);
        long cancelled = fixture.run(scenarioId, 2, developerId, "CANCELLED", Results.PARTIAL, 90);

        JsonNode warnings = compare(before, cancelled).path("warnings");

        assertThat(warnings.valueStream().map(w -> w.path("code").asString())).containsExactly("NOT_COMPLETED", "SCENARIO_VERSION");
        assertThat(warnings.get(0).path("message").asString())
                .isEqualTo("Run " + cancelled + " is CANCELLED: its results are partial.");
    }

    @Test
    void aRunThatMeasuredNoResponseTimesHasNoDifferenceForThem() throws Exception {
        long empty = fixture.run(scenarioId, developerId, "COMPLETED", null, null, null, 0, 0, 0);

        JsonNode p95 = find(compare(before, empty), "P95");

        assertThat(p95.path("a").asDouble()).isEqualTo(100);
        assertThat(p95.path("b").isNull()).isTrue();
        assertThat(p95.path("diffPct").isNull()).isTrue();
        assertThat(p95.path("change").asString()).isEqualTo("UNKNOWN");
    }

    // --- Refused -------------------------------------------------------------------------------------

    @Test
    void theSameRunTwiceIs400() throws Exception {
        mvc.perform(request(before, before).session(developer))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errors[0].field").value("b"))
                .andExpect(jsonPath("$.errors[0].message").value("must be another run than 'a'"));
    }

    @Test
    void runsOfTwoScenariosAre400NamingBothScenarios() throws Exception {
        long otherScenario = fixture.scenario(developerId);
        long other = fixture.run(otherScenario, developerId, "COMPLETED", 100.0, 300.0, 40.0, 50, 0.004, 1250);
        String name = jdbc.queryForObject("select name from scenarios where id = ?", String.class, scenarioId);
        String otherName = jdbc.queryForObject("select name from scenarios where id = ?", String.class, otherScenario);

        mvc.perform(request(before, other).session(developer))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errors[0].field").value("b"))
                .andExpect(jsonPath("$.errors[0].message").value("must be a run of the same scenario as 'a': run " + before
                        + " is of '" + name + "', run " + other + " of '" + otherName + "'"));
    }

    @Test
    void aMissingOrWrongIdIs400AndAnUnknownRunIs404() throws Exception {
        mvc.perform(get("/api/v1/runs/compare").param("a", Long.toString(before)).session(developer))
                .andExpect(status().isBadRequest());
        mvc.perform(get("/api/v1/runs/compare").param("a", "first").param("b", "2").session(developer))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errors[0].field").value("a"))
                .andExpect(jsonPath("$.errors[0].message").value("must be a whole number"));
        mvc.perform(request(before, Long.MAX_VALUE).session(developer))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.detail").value("No run with id " + Long.MAX_VALUE));
        mvc.perform(request(Long.MAX_VALUE, before).session(developer)).andExpect(status().isNotFound());
    }

    @Test
    void aRunThatHasNotEndedOrHasNoResultsIs409WithTheReason() throws Exception {
        long running = fixture.run(scenarioId, 1, developerId, "RUNNING", Results.NONE, 0);
        long nothing = fixture.run(scenarioId, 1, developerId, "FAILED", Results.NONE, 0);

        mvc.perform(request(before, running).session(developer))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.detail").value("Run " + running + " is still RUNNING; it can be compared once it has ended."));
        mvc.perform(request(running, before).session(developer)).andExpect(status().isConflict());
        mvc.perform(request(before, nothing).session(developer))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.detail").value("Run " + nothing + " has no results to compare: no worker reported any seconds."));

        // Ended with seconds, but the summary is not stored yet: a moment after the end
        seconds(nothing, 80);
        mvc.perform(request(before, nothing).session(developer))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.detail").value("The results of run " + nothing + " are still being computed; try again in a few seconds."));
    }

    // --- Who may read --------------------------------------------------------------------------------

    @Test
    void aViewerSeesTheSameNumbersWithLoginsAndTargetsMasked() throws Exception {
        long after = fixture.run(scenarioId, developerId, "COMPLETED", 130.0, 300.0, 40.0, 50, 0.004, 1250);
        jdbc.update("update runs set target_url = 'http://demo-target:8090/shop?key=s3cret' where id = ?", after);
        String viewerLogin = TEST_LOGIN_PREFIX + "compare-viewer-" + System.nanoTime();
        userService.create(viewerLogin, null, PASSWORD, Role.VIEWER);

        String body = mvc.perform(request(before, after).session(login(mvc, viewerLogin, PASSWORD)))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();

        JsonNode compared = json.readTree(body);
        metric(compared, "P95", 100, 130, 30, 30, "WORSE");
        assertThat(body).as("nothing masked leaks, in the warnings either").doesNotContain(developerLogin, "s3cret");
        assertThat(compared.path("a").path("run").path("startedBy").asString()).isEqualTo(developerLogin.charAt(0) + "***");
        assertThat(compared.path("warnings").get(0).path("code").asString()).as("the difference is still named").isEqualTo("TARGET");
        assertThat(compare(before, after).path("b").path("run").path("targetUrl").asString())
                .as("a developer sees the full URL").isEqualTo("http://demo-target:8090/shop?key=s3cret");
    }

    // --- Helpers -------------------------------------------------------------------------------------

    private static MockHttpServletRequestBuilder request(long a, long b) {
        return get("/api/v1/runs/compare").param("a", Long.toString(a)).param("b", Long.toString(b));
    }

    private JsonNode compare(long a, long b) throws Exception {
        return json.readTree(mvc.perform(request(a, b).session(developer))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString());
    }

    private static JsonNode find(JsonNode compared, String metric) {
        return compared.path("metrics").valueStream().filter(m -> m.path("metric").asString().equals(metric)).findFirst().orElseThrow();
    }

    private static void metric(JsonNode compared, String name, double a, double b, double diff, double diffPct, String change) {
        JsonNode metric = find(compared, name);
        assertThat(metric.path("a").asDouble()).as(name + " of a").isEqualTo(a);
        assertThat(metric.path("b").asDouble()).as(name + " of b").isEqualTo(b);
        assertThat(metric.path("diff").asDouble()).as(name + " difference").isCloseTo(diff, within(1e-9));
        assertThat(metric.path("diffPct").asDouble()).as(name + " difference in %").isCloseTo(diffPct, within(1e-6));
        assertThat(metric.path("change").asString()).as(name).isEqualTo(change);
    }

    /** Three cluster seconds from the run's start on, with p95 = {@code p95}, +1, +2. */
    private void seconds(long runId, double p95) {
        for (int i = 0; i < 3; i++) {
            jdbc.update("""
                            insert into run_metrics (run_id, second, workers, reqs, failed, vus, p50, p95, p99, mean, digest, updated_at)
                            select r.id, date_trunc('second', r.started_at) + make_interval(secs => ?), 1, 50, 0, 10, ?, ?, ?, ?,
                                   s.digest, now()
                            from runs r cross join (select digest from run_summary where run_id = ?) s where r.id = ?""",
                    i, p95 + i, p95 + i, p95 + i, p95 + i, before, runId);
        }
    }
}
