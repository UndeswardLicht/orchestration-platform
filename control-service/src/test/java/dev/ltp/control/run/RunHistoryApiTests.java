package dev.ltp.control.run;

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
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * US-18: the run history of a scenario with filters, through {@code GET /api/v1/runs?scenarioId=…}. The acceptance
 * criterion (a scenario with at least 20 runs, filtered by verdict FAIL: only failed runs, newest first, within 1 s),
 * then each filter on its own and combined, the time range's edges (TS-2: {@code from} included, {@code to} not),
 * a history across versions, refusals in plain words, masking for viewers (RT-2), and the 1 s target on 1 000 runs
 * (the story's dev note). The indexes themselves are checked in {@code SchemaV17Tests}.
 *
 * <p>The runs and their verdicts are written with plain SQL ({@link BaselineFixture}): the history only reads them.
 * Every run gets a fixed request time, one hour apart, so the order and the time filters are exact. Transactional:
 * every test is rolled back.
 */
@IntegrationTest
@Transactional
class RunHistoryApiTests {

    /** The request time of the scenario's first run; run {@code n} (0-based) was requested {@code n} hours later. */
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
    long developerId;
    long scenarioId;
    long baselineId;

    /** The scenario's runs, oldest first, with their verdicts. */
    final List<Long> runs = new ArrayList<>();

    final List<String> verdicts = new ArrayList<>();

    @BeforeEach
    void aScenarioWithABaseline() throws Exception {
        fixture = new BaselineFixture(jdbc);
        String login = TEST_LOGIN_PREFIX + "history-" + System.nanoTime();
        userService.create(login, null, PASSWORD, Role.DEVELOPER);
        developerId = jdbc.queryForObject("select id from users where login = ?", Long.class, login);
        developer = login(mvc, login, PASSWORD);
        scenarioId = fixture.scenario(developerId);
        long baselineRun = fixture.run(scenarioId, 1, developerId, "COMPLETED", Results.COMPLETE, 80);
        at(baselineRun, FIRST.minus(Duration.ofDays(1)));
        noBaseline(baselineRun);
        baselineId = fixture.baseline(scenarioId, baselineRun, developerId);
    }

    // --- Acceptance criterion ------------------------------------------------------------------------

    @Test
    void givenAScenarioWithTwentyRunsWhenFilteredByVerdictFailThenOnlyFailedRunsAreListedNewestFirstWithinOneSecond()
            throws Exception {
        // 21 runs with the baseline run: every third FAIL, the others PASS, one FAILED run (ERROR), one still running
        for (int i = 0; i < 18; i++) {
            history(i % 3 == 0 ? "FAIL" : "PASS");
        }
        history("ERROR");
        history("PENDING");
        assertThat(jdbc.queryForObject("""
                select count(*) from runs r join scenario_versions v on v.id = r.scenario_version_id
                where v.scenario_id = ?""", Long.class, scenarioId)).isGreaterThanOrEqualTo(20);

        long started = System.nanoTime();
        JsonNode page = page(get("/api/v1/runs").param("scenarioId", Long.toString(scenarioId)).param("verdict", "FAIL"));
        Duration took = Duration.ofNanos(System.nanoTime() - started);

        assertThat(ids(page)).as("the FAIL runs, newest first").containsExactlyElementsOf(expected("FAIL"));
        assertThat(page.path("items").valueStream().map(run -> run.path("verdict").asString())).containsOnly("FAIL");
        assertThat(page.path("total").asLong()).isEqualTo(6);
        assertThat(took).as("answered within 1 s").isLessThan(Duration.ofSeconds(1));
    }

    // --- Filters -------------------------------------------------------------------------------------

    @Test
    void theHistoryHoldsEveryVersionsRunsAndNoOtherScenarios() throws Exception {
        long first = history("PASS");
        fixture.version(scenarioId, 2, developerId);
        long onVersion2 = fixture.run(scenarioId, 2, developerId, "COMPLETED", Results.NONE, 0);
        at(onVersion2, FIRST.plus(Duration.ofHours(5)));
        long otherScenario = fixture.scenario(developerId);
        long other = fixture.run(otherScenario, 1, developerId, "COMPLETED", Results.NONE, 0);
        at(other, FIRST.plus(Duration.ofHours(2)));

        JsonNode page = page(get("/api/v1/runs").param("scenarioId", Long.toString(scenarioId)));

        long baselineRun = jdbc.queryForObject("select run_id from baselines where id = ?", Long.class, baselineId);
        assertThat(ids(page)).containsExactly(onVersion2, first, baselineRun);
        assertThat(page.path("items").get(0).path("scenarioVersion").asInt()).isEqualTo(2);
        assertThat(page.path("items").valueStream().map(run -> run.path("scenarioId").asLong())).containsOnly(scenarioId);
    }

    @Test
    void statusAndVerdictCombine() throws Exception {
        history("PASS");
        history("ERROR");
        history("FAIL");
        long running = history("PENDING");

        assertThat(ids(page(history().param("status", "COMPLETED").param("verdict", "FAIL")))).containsExactlyElementsOf(expected("FAIL"));
        assertThat(ids(page(history().param("status", "FAILED")))).containsExactlyElementsOf(expected("ERROR"));
        assertThat(ids(page(history().param("verdict", "PENDING")))).containsExactly(running);
        assertThat(ids(page(history().param("status", "FAILED").param("verdict", "PASS")))).as("no run is both").isEmpty();
    }

    /** TS-2 boundaries: run n was requested at FIRST + n hours; {@code from} is included, {@code to} is not. */
    @ParameterizedTest(name = "from {0} to {1}: runs {2}")
    @CsvSource(delimiter = ';', value = {
        "2026-12-01T01:00:00Z;            ;  1,2,3",
        "2026-12-01T00:59:59.999Z;        ;  1,2,3",
        "2026-12-01T01:00:00.001Z;        ;  2,3",
        "                    ; 2026-12-01T02:00:00Z; 0,1",
        "                    ; 2026-12-01T02:00:00.001Z; 0,1,2",
        "2026-12-01T01:00:00Z; 2026-12-01T03:00:00Z; 1,2",
        "2026-12-01T01:00:00Z; 2026-12-01T01:00:00.001Z; 1",
        "2026-12-05T00:00:00Z;            ;  ''",
    })
    void theTimeRangeIncludesFromAndExcludesTo(String from, String to, String expected) throws Exception {
        for (int i = 0; i < 4; i++) {
            history("PASS");
        }
        // the baseline run (a day before, NO_BASELINE) stays out by its verdict
        MockHttpServletRequestBuilder request = history().param("verdict", "PASS");
        if (from != null) {
            request.param("from", from);
        }
        if (to != null) {
            request.param("to", to);
        }
        List<Long> wanted = new ArrayList<>();
        for (String n : expected.split(",")) {
            if (!n.isBlank()) {
                wanted.addFirst(runs.get(Integer.parseInt(n.trim())));
            }
        }
        assertThat(ids(page(request))).as("newest first").containsExactlyElementsOf(wanted);
    }

    @Test
    void aTimeWithAnOffsetIsTheSameInstant() throws Exception {
        history("PASS");
        long second = history("PASS");

        assertThat(ids(page(history().param("from", "2026-12-01T01:00:00+01:00")))).as("= 00:00Z: both")
                .containsExactly(second, runs.getFirst());
        assertThat(ids(page(history().param("from", "2026-12-01T02:00:00+01:00")))).as("= 01:00Z").containsExactly(second);
    }

    @Test
    void theHistoryIsPagedAndTheTotalCountsEveryMatchingRun() throws Exception {
        for (int i = 0; i < 5; i++) {
            history(i % 2 == 0 ? "FAIL" : "PASS");
        }
        JsonNode first = page(history().param("verdict", "FAIL").param("size", "2"));
        JsonNode second = page(history().param("verdict", "FAIL").param("size", "2").param("page", "1"));

        assertThat(first.path("total").asLong()).isEqualTo(3);
        assertThat(ids(first)).containsExactly(runs.get(4), runs.get(2));
        assertThat(ids(second)).containsExactly(runs.get(0));
        assertThat(ids(page(history().param("verdict", "FAIL").param("size", "2").param("page", "2")))).isEmpty();
    }

    @Test
    void anUnknownScenarioHasNoRuns() throws Exception {
        mvc.perform(get("/api/v1/runs").param("scenarioId", Long.toString(Long.MAX_VALUE)).session(developer))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items.length()").value(0))
                .andExpect(jsonPath("$.total").value(0));
    }

    @Test
    void wrongFiltersAre400NamingTheField() throws Exception {
        refused(history().param("verdict", "BROKEN"), "verdict");
        refused(history().param("from", "yesterday"), "from");
        refused(history().param("to", "2026-12-01"), "to");
        refused(get("/api/v1/runs").param("scenarioId", "twelve"), "scenarioId");
        refused(history().param("from", "2026-12-01T00:00:00Z").param("to", "2026-12-01T00:00:00Z"), "to");
        refused(history().param("from", "2026-12-02T00:00:00Z").param("to", "2026-12-01T00:00:00Z"), "to");
        mvc.perform(history().param("from", "2026-12-02T00:00:00Z").param("to", "2026-12-01T00:00:00Z").session(developer))
                .andExpect(jsonPath("$.errors[0].message").value("must be after 'from'"));
        refused(history().param("page", Integer.toString(Integer.MAX_VALUE)).param("size", "100"), "page");
        mvc.perform(history().param("verdict", "BROKEN").session(developer))
                .andExpect(jsonPath("$.detail").value("Validation failed"))
                .andExpect(jsonPath("$.errors[0].message").value("must be one of PENDING, PASS, WARN, FAIL, NO_BASELINE, ERROR"));
        mvc.perform(history().param("from", "yesterday").session(developer))
                .andExpect(jsonPath("$.errors[0].message").value("must be a time in ISO-8601 with a zone, such as 2026-12-01T00:00:00Z"));
    }

    // --- RT-2 ----------------------------------------------------------------------------------------

    @Test
    void aViewerSeesTheHistoryWithMaskedLogins() throws Exception {
        long run = history("FAIL");
        String viewerLogin = TEST_LOGIN_PREFIX + "history-viewer-" + System.nanoTime();
        userService.create(viewerLogin, null, PASSWORD, Role.VIEWER);
        MockHttpSession viewer = login(mvc, viewerLogin, PASSWORD);
        String login = jdbc.queryForObject("select login from users where id = ?", String.class, developerId);

        JsonNode page = json.readTree(mvc.perform(history().param("verdict", "FAIL").session(viewer))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString());

        assertThat(ids(page)).containsExactly(run);
        assertThat(page.path("items").get(0).path("startedBy").asString()).isEqualTo(login.charAt(0) + "***");
        assertThat(page(history().param("verdict", "FAIL")).path("items").get(0).path("startedBy").asString())
                .as("a developer sees the login").isEqualTo(login);
    }

    // --- 1 000 runs ----------------------------------------------------------------------------------

    /**
     * The story's dev note: 1 000 runs of the scenario (and 1 000 of another one, so the index has to pick), one in
     * five FAIL. The filtered page is answered within 1 s, measured after one warm-up call so that the first
     * Hibernate query plan and the session do not count.
     */
    @Test
    void aThousandRunsAreFilteredByVerdictWithinOneSecond() throws Exception {
        long other = fixture.scenario(developerId);
        manyRuns(scenarioId, 1000);
        manyRuns(other, 1000);
        page(history().param("verdict", "PASS"));

        long started = System.nanoTime();
        JsonNode page = page(history().param("verdict", "FAIL"));
        Duration took = Duration.ofNanos(System.nanoTime() - started);

        assertThat(page.path("total").asLong()).isEqualTo(200);
        assertThat(page.path("items").size()).isEqualTo(20);
        List<Instant> times = page.path("items").valueStream().map(run -> Instant.parse(run.path("createdAt").asString())).toList();
        assertThat(times).as("newest first").isSortedAccordingTo((a, b) -> b.compareTo(a));
        assertThat(took).as("answered within 1 s").isLessThan(Duration.ofSeconds(1));
    }

    // --- Helpers -------------------------------------------------------------------------------------

    /** Adds the scenario's next run, requested one hour after the one before, with this verdict; returns its id. */
    long history(String verdict) {
        String status = switch (verdict) {
            case "ERROR" -> "FAILED";
            case "PENDING" -> "RUNNING";
            default -> "COMPLETED";
        };
        long runId = fixture.run(scenarioId, 1, developerId, status, Results.NONE, 0);
        at(runId, FIRST.plus(Duration.ofHours(runs.size())));
        if (!verdict.equals("PENDING")) {
            verdict(runId, verdict);
        }
        runs.add(runId);
        verdicts.add(verdict);
        return runId;
    }

    /** Stores the run's verdict and its copy on the run, as the verdict pass does. */
    void verdict(long runId, String verdict) {
        boolean compared = verdict.equals("PASS") || verdict.equals("FAIL");
        jdbc.update("insert into verdicts (run_id, verdict, baseline_id, reason) values (?, ?, ?, ?)", runId, verdict,
                compared ? baselineId : null, compared ? null : "The run FAILED, so it is not compared with the baseline.");
        jdbc.update("update runs set verdict = ? where id = ?", verdict, runId);
    }

    /** The verdict of a run that ended before its scenario had a baseline. */
    void noBaseline(long runId) {
        jdbc.update("insert into verdicts (run_id, verdict, reason) values (?, 'NO_BASELINE', 'The scenario has no baseline yet.')",
                runId);
        jdbc.update("update runs set verdict = 'NO_BASELINE' where id = ?", runId);
    }

    void at(long runId, Instant createdAt) {
        jdbc.update("update runs set created_at = ? where id = ?", Timestamp.from(createdAt), runId);
    }

    /** {@code count} ended runs of the scenario, one minute apart, every fifth FAIL and the others PASS. */
    void manyRuns(long scenario, int count) {
        jdbc.update("""
                insert into runs (scenario_version_id, target_url, target_host, profile_type, vus, duration_sec, worker_count,
                                  status, started_by, source, created_at, started_at, finished_at)
                select v.id, 'http://demo-target:8090', 'demo-target', 'constant-vus', 10, 30, 1, 'COMPLETED', ?, 'UI',
                       ?::timestamptz + make_interval(mins => n), ?::timestamptz + make_interval(mins => n, secs => 3),
                       ?::timestamptz + make_interval(mins => n, secs => 40)
                from scenario_versions v cross join generate_series(1, ?) as n
                where v.scenario_id = ? and v.version = 1""",
                developerId, Timestamp.from(FIRST), Timestamp.from(FIRST), Timestamp.from(FIRST), count, scenario);
        jdbc.update("""
                insert into verdicts (run_id, verdict, baseline_id, reason)
                select r.id, case when r.id % 5 = 0 then 'FAIL' else 'PASS' end, ?, null
                from runs r join scenario_versions v on v.id = r.scenario_version_id
                where v.scenario_id = ? and r.verdict = 'PENDING' and r.status = 'COMPLETED'""", baselineId(scenario), scenario);
        jdbc.update("""
                update runs r set verdict = d.verdict from verdicts d, scenario_versions v
                where d.run_id = r.id and v.id = r.scenario_version_id and v.scenario_id = ? and r.verdict = 'PENDING'""",
                scenario);
    }

    /** The scenario's active baseline; one is set (on a run of its own) if it has none. */
    long baselineId(long scenario) {
        List<Long> active = jdbc.queryForList("select id from baselines where scenario_id = ? and active", Long.class, scenario);
        if (!active.isEmpty()) {
            return active.getFirst();
        }
        long run = fixture.run(scenario, 1, developerId, "COMPLETED", Results.COMPLETE, 80);
        noBaseline(run);
        return fixture.baseline(scenario, run, developerId);
    }

    /** The ids of the scenario's runs with this verdict, newest first. */
    List<Long> expected(String verdict) {
        List<Long> found = new ArrayList<>();
        for (int i = runs.size() - 1; i >= 0; i--) {
            if (verdicts.get(i).equals(verdict)) {
                found.add(runs.get(i));
            }
        }
        return found;
    }

    MockHttpServletRequestBuilder history() {
        return get("/api/v1/runs").param("scenarioId", Long.toString(scenarioId));
    }

    JsonNode page(MockHttpServletRequestBuilder request) throws Exception {
        return json.readTree(mvc.perform(request.session(developer))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString());
    }

    void refused(MockHttpServletRequestBuilder request, String field) throws Exception {
        mvc.perform(request.session(developer))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errors[0].field").value(field));
    }

    static List<Long> ids(JsonNode page) {
        return page.path("items").valueStream().map(run -> run.path("id").asLong()).toList();
    }
}
