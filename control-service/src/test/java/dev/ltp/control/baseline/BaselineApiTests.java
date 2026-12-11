package dev.ltp.control.baseline;

import static dev.ltp.control.BrowserCsrf.browserCsrf;
import static dev.ltp.control.auth.AuthTestSupport.PASSWORD;
import static dev.ltp.control.auth.AuthTestSupport.TEST_LOGIN_PREFIX;
import static dev.ltp.control.auth.AuthTestSupport.login;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import dev.ltp.control.IntegrationTest;
import dev.ltp.control.auth.Role;
import dev.ltp.control.auth.UserService;
import dev.ltp.control.baseline.BaselineFixture.Results;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * US-11: mark a run as the baseline of its scenario. The acceptance criterion (the only active baseline, the
 * previous one kept in history), and the decisions of 11 Dec: per scenario (runs of every version see it),
 * developers and admins set it (also with an API token), only COMPLETED runs with complete results, no way
 * back to "no baseline". Also: the flag in the run DTO and the run list (RT-1), masking for viewers (RT-2), the
 * audit entry. The database rules are in {@code SchemaV13Tests}.
 *
 * <p>Transactional: every test is rolled back.
 */
@IntegrationTest
@Transactional
class BaselineApiTests {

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

    @BeforeEach
    void aDeveloperAndAScenario() throws Exception {
        fixture = new BaselineFixture(jdbc);
        developerLogin = TEST_LOGIN_PREFIX + "baseline-" + System.nanoTime();
        userService.create(developerLogin, null, PASSWORD, Role.DEVELOPER);
        developerId = jdbc.queryForObject("select id from users where login = ?", Long.class, developerLogin);
        developer = login(mvc, developerLogin, PASSWORD);
        scenarioId = fixture.scenario(developerId);
    }

    // --- Acceptance criterion ------------------------------------------------------------------------

    @Test
    void givenACompletedRunWhenISetItAsBaselineThenItIsTheOnlyActiveBaselineAndThePreviousStaysInHistory() throws Exception {
        long first = completedRun(80.0);
        long second = completedRun(70.0);
        setBaseline(first, developer).andExpect(status().isOk());

        JsonNode answer = read(setBaseline(second, developer).andExpect(status().isOk()));

        assertThat(answer.path("runId").asLong()).isEqualTo(second);
        assertThat(answer.path("active").asBoolean()).isTrue();
        assertThat(answer.path("setBy").asString()).isEqualTo(developerLogin);
        assertThat(answer.path("p95").asDouble()).isEqualTo(70.0);
        assertThat(jdbc.queryForObject("select count(*) from baselines where scenario_id = ? and active", Integer.class, scenarioId))
                .as("the only active baseline")
                .isEqualTo(1);
        JsonNode history = history(developer);
        assertThat(history.size()).isEqualTo(2);
        assertThat(history.get(0).path("runId").asLong()).isEqualTo(second);
        assertThat(history.get(0).path("replacedAt").isNull()).isTrue();
        assertThat(history.get(1).path("runId").asLong()).as("the previous baseline stays in history").isEqualTo(first);
        assertThat(history.get(1).path("active").asBoolean()).isFalse();
        assertThat(history.get(1).path("replacedAt").asString()).isEqualTo(history.get(0).path("setAt").asString());
    }

    @Test
    void theRunShowsWhetherItIsTheBaselineAndEveryRunOfTheScenarioShowsTheBaseline() throws Exception {
        long baseline = completedRun(80.0);
        long other = completedRun(90.0);
        assertThat(details(other).path("baseline").isNull()).as("no baseline yet").isTrue();
        assertThat(details(other).path("run").path("baseline").asBoolean()).isFalse();

        setBaseline(baseline, developer).andExpect(status().isOk());

        assertThat(details(baseline).path("run").path("baseline").asBoolean()).isTrue();
        assertThat(details(baseline).path("baseline").path("runId").asLong()).isEqualTo(baseline);
        JsonNode ofOther = details(other);
        assertThat(ofOther.path("run").path("baseline").asBoolean()).isFalse();
        assertThat(ofOther.path("baseline").path("runId").asLong()).isEqualTo(baseline);
        assertThat(ofOther.path("baseline").path("p95").asDouble()).isEqualTo(80.0);
    }

    @Test
    void theRunListFlagsTheBaseline() throws Exception {
        long baseline = completedRun(80.0);
        long other = completedRun(90.0);
        setBaseline(baseline, developer).andExpect(status().isOk());

        JsonNode items = read(mvc.perform(get("/api/v1/runs?size=100").session(developer))).path("items");

        Map<Long, Boolean> flags = new java.util.HashMap<>();
        items.forEach(item -> flags.put(item.path("id").asLong(), item.path("baseline").asBoolean()));
        assertThat(flags).containsEntry(baseline, true).containsEntry(other, false);
    }

    // --- Decision: per scenario, not per version ------------------------------------------------------

    @Test
    void aRunOfANewerVersionIsComparedWithTheBaselineOfAnOlderVersion() throws Exception {
        long baseline = completedRun(80.0);
        setBaseline(baseline, developer).andExpect(status().isOk());
        fixture.version(scenarioId, 2, developerId);

        long newer = fixture.run(scenarioId, 2, developerId, "RUNNING", Results.NONE, 0);

        JsonNode shown = details(newer).path("baseline");
        assertThat(shown.path("runId").asLong()).isEqualTo(baseline);
        assertThat(shown.path("scenarioVersion").asInt()).as("the UI warns that the versions differ").isEqualTo(1);
        assertThat(details(newer).path("run").path("scenarioVersion").asInt()).isEqualTo(2);
    }

    // --- Decision: COMPLETED with complete results only -------------------------------------------------

    @Test
    void onlyACompletedRunWithCompleteResultsCanBeTheBaselineAndARefusalChangesNothing() throws Exception {
        long good = completedRun(80.0);
        setBaseline(good, developer).andExpect(status().isOk());
        long failed = fixture.run(scenarioId, 1, developerId, "FAILED", Results.COMPLETE, 80.0);
        long running = fixture.run(scenarioId, 1, developerId, "RUNNING", Results.NONE, 0);
        long noResults = fixture.run(scenarioId, 1, developerId, "COMPLETED", Results.NONE, 0);
        long partial = fixture.run(scenarioId, 1, developerId, "COMPLETED", Results.PARTIAL, 80.0);

        setBaseline(failed, developer).andExpect(status().isConflict())
                .andExpect(jsonPath("$.detail").value("Run " + failed + " is FAILED; only a COMPLETED run can be the baseline."));
        setBaseline(running, developer).andExpect(status().isConflict())
                .andExpect(jsonPath("$.detail").value("Run " + running + " is RUNNING; only a COMPLETED run can be the baseline."));
        setBaseline(noResults, developer).andExpect(status().isConflict())
                .andExpect(jsonPath("$.detail").value(org.hamcrest.Matchers.startsWith("Run " + noResults + " has no final results yet")));
        setBaseline(partial, developer).andExpect(status().isConflict())
                .andExpect(jsonPath("$.detail").value(org.hamcrest.Matchers.startsWith("Run " + partial + " has partial results")));

        assertThat(history(developer).size()).isEqualTo(1);
        assertThat(history(developer).get(0).path("runId").asLong()).as("the baseline stays as it was").isEqualTo(good);
        assertThat(auditDetails()).hasSize(1);
    }

    @Test
    void settingTheCurrentBaselineAgainChangesNothing() throws Exception {
        long run = completedRun(80.0);
        JsonNode first = read(setBaseline(run, developer).andExpect(status().isOk()));

        JsonNode again = read(setBaseline(run, developer).andExpect(status().isOk()));

        assertThat(again.path("id").asLong()).isEqualTo(first.path("id").asLong());
        assertThat(history(developer).size()).isEqualTo(1);
        assertThat(auditDetails()).as("audited once").hasSize(1);
    }

    @Test
    void unknownRunsAndScenariosAre404AndAScenarioWithoutBaselineHasAnEmptyHistory() throws Exception {
        setBaseline(Long.MAX_VALUE, developer).andExpect(status().isNotFound())
                .andExpect(jsonPath("$.detail").value("No run with id " + Long.MAX_VALUE));
        mvc.perform(get("/api/v1/scenarios/" + Long.MAX_VALUE + "/baselines").session(developer))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.detail").value("No scenario with id " + Long.MAX_VALUE));
        assertThat(history(developer).isEmpty()).isTrue();
    }

    // --- Decision: developers and admins; viewers read, masked -----------------------------------------

    @Test
    void viewersCannotSetABaselineButReadItWithTheLoginMasked() throws Exception {
        long run = completedRun(80.0);
        String viewerLogin = TEST_LOGIN_PREFIX + "baseline-viewer-" + System.nanoTime();
        userService.create(viewerLogin, null, PASSWORD, Role.VIEWER);
        MockHttpSession viewer = login(mvc, viewerLogin, PASSWORD);

        setBaseline(run, viewer).andExpect(status().isForbidden());
        assertThat(history(viewer).isEmpty()).as("nothing changed").isTrue();

        setBaseline(run, developer).andExpect(status().isOk());
        String masked = developerLogin.charAt(0) + "***";
        assertThat(history(viewer).get(0).path("setBy").asString()).isEqualTo(masked);
        assertThat(read(mvc.perform(get("/api/v1/runs/" + run).session(viewer))).path("baseline").path("setBy").asString())
                .isEqualTo(masked);
    }

    @Test
    void anAdminMaySetItToo() throws Exception {
        String adminLogin = TEST_LOGIN_PREFIX + "baseline-admin-" + System.nanoTime();
        userService.create(adminLogin, null, PASSWORD, Role.ADMIN);
        long run = completedRun(80.0);

        setBaseline(run, login(mvc, adminLogin, PASSWORD)).andExpect(status().isOk())
                .andExpect(jsonPath("$.setBy").value(adminLogin));
    }

    @Test
    void aCiPipelineSetsItWithAnApiTokenAndTheAuditSaysSo() throws Exception {
        long run = completedRun(80.0);
        String token = read(mvc.perform(post("/api/v1/tokens")
                        .session(developer)
                        .with(browserCsrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\": \"ci\"}")))
                .path("value")
                .asString();

        mvc.perform(post("/api/v1/runs/" + run + "/baseline").header(HttpHeaders.AUTHORIZATION, "Bearer " + token))
                .andExpect(status().isOk());

        Map<String, Object> entry = jdbc.queryForMap(
                "select actor_kind, actor from audit_log where action = 'baseline.set' and (details->>'run')::bigint = ?", run);
        assertThat(entry).containsEntry("actor_kind", "TOKEN").containsEntry("actor", developerLogin);
    }

    // --- Audit -----------------------------------------------------------------------------------------

    @Test
    void everyNewBaselineIsAuditedWithTheRunTheScenarioTheVersionAndThePreviousBaseline() throws Exception {
        long first = completedRun(80.0);
        long second = completedRun(70.0);
        setBaseline(first, developer).andExpect(status().isOk());
        setBaseline(second, developer).andExpect(status().isOk());

        List<String> details = auditDetails();

        assertThat(details).containsExactly(
                "{\"run\":" + first + ",\"scenario\":" + scenarioId + ",\"version\":1,\"previous\":null}",
                "{\"run\":" + second + ",\"scenario\":" + scenarioId + ",\"version\":1,\"previous\":" + first + "}");
    }

    // --- helpers ---------------------------------------------------------------------------------------

    long completedRun(double p95) {
        return fixture.run(scenarioId, 1, developerId, "COMPLETED", Results.COMPLETE, p95);
    }

    org.springframework.test.web.servlet.ResultActions setBaseline(long runId, MockHttpSession session) throws Exception {
        return mvc.perform(post("/api/v1/runs/" + runId + "/baseline").session(session).with(browserCsrf()));
    }

    JsonNode history(MockHttpSession session) throws Exception {
        return read(mvc.perform(get("/api/v1/scenarios/" + scenarioId + "/baselines").session(session)).andExpect(status().isOk()));
    }

    JsonNode details(long runId) throws Exception {
        return read(mvc.perform(get("/api/v1/runs/" + runId).session(developer)).andExpect(status().isOk()));
    }

    List<String> auditDetails() {
        return jdbc.queryForList(
                "select details::text from audit_log where action = 'baseline.set' and (details->>'scenario')::bigint = ? order by id",
                String.class, scenarioId);
    }

    JsonNode read(org.springframework.test.web.servlet.ResultActions result) throws Exception {
        return json.readTree(result.andReturn().getResponse().getContentAsString());
    }
}
