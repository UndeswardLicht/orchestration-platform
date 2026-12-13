package dev.ltp.control.regression;

import static dev.ltp.control.BrowserCsrf.browserCsrf;
import static dev.ltp.control.auth.AuthTestSupport.PASSWORD;
import static dev.ltp.control.auth.AuthTestSupport.TEST_LOGIN_PREFIX;
import static dev.ltp.control.auth.AuthTestSupport.login;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import dev.ltp.control.IntegrationTest;
import dev.ltp.control.auth.Role;
import dev.ltp.control.auth.UserService;
import dev.ltp.control.baseline.BaselineFixture;
import dev.ltp.control.baseline.BaselineFixture.Results;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.hamcrest.Matchers;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * US-12: threshold rules relative to the baseline. The acceptance criterion (a valid rule is attached to the
 * scenario; invalid metrics or values are refused with a message), and the decisions of 11 Dec: rules before a
 * baseline are allowed, the first baseline of a scenario without rules brings the default rules, the last rule of
 * a scenario with a baseline stays, the error rate takes points only, one rule per metric and direction. Also:
 * roles (developers and admins write, also with a token; viewers read, masked, RT-2) and the audit entries. The
 * database rules are in {@code SchemaV14Tests}, the arithmetic and request checks in {@link RuleTest}.
 *
 * <p>Transactional: every test is rolled back.
 */
@IntegrationTest
@Transactional
class RuleApiTests {

    static final String P95_10_PERCENT = """
            {"metric": "P95", "operator": "LTE", "toleranceType": "PERCENT", "tolerance": 10}""";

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
        developerLogin = TEST_LOGIN_PREFIX + "rules-" + System.nanoTime();
        userService.create(developerLogin, null, PASSWORD, Role.DEVELOPER);
        developerId = jdbc.queryForObject("select id from users where login = ?", Long.class, developerLogin);
        developer = login(mvc, developerLogin, PASSWORD);
        scenarioId = fixture.scenario(developerId);
    }

    // --- Acceptance criterion ------------------------------------------------------------------------

    @Test
    void givenAScenarioWithABaselineWhenISaveAValidRuleThenItIsAttachedToTheScenario() throws Exception {
        setBaseline();
        int before = rules(developer).size();

        JsonNode created = read(create(developer, """
                {"metric": "RPS", "operator": "GTE", "toleranceType": "PERCENT", "tolerance": 5}""")
                .andExpect(status().isCreated())
                .andExpect(header().string(HttpHeaders.LOCATION, Matchers.matchesPattern("/api/v1/scenarios/" + scenarioId + "/rules/\\d+"))));

        assertThat(created.path("scenarioId").asLong()).isEqualTo(scenarioId);
        assertThat(created.path("metric").asString()).isEqualTo("RPS");
        assertThat(created.path("operator").asString()).isEqualTo("GTE");
        assertThat(created.path("toleranceType").asString()).isEqualTo("PERCENT");
        assertThat(created.path("tolerance").asDouble()).isEqualTo(5.0);
        assertThat(created.path("condition").asString()).isEqualTo("rps >= baseline - 5 %");
        assertThat(created.path("createdBy").asString()).isEqualTo(developerLogin);
        assertThat(created.path("updatedBy").isNull()).isTrue();
        JsonNode list = rules(developer);
        assertThat(list.size()).as("attached to the scenario").isEqualTo(before + 1);
        assertThat(list.get(list.size() - 1).path("id").asLong()).isEqualTo(created.path("id").asLong());
        mvc.perform(get("/api/v1/scenarios/" + scenarioId + "/rules/" + created.path("id").asLong()).session(developer))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.condition").value("rps >= baseline - 5 %"));
    }

    @Test
    void invalidMetricsOrValuesAreRejectedWithAMessageAndNothingIsSaved() throws Exception {
        create(developer, """
                {"metric": "P90", "operator": "LTE", "toleranceType": "PERCENT", "tolerance": -1}""")
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.detail").value("Validation failed"))
                .andExpect(jsonPath("$.errors[?(@.field == 'metric')].message").value("'P90' is not one of P95, P99, AVG, ERROR_RATE, RPS."))
                .andExpect(jsonPath("$.errors[?(@.field == 'tolerance')].message")
                        .value("The tolerance must be a number from 0 up (0 = no worse than the baseline at all)."));
        create(developer, """
                {"metric": "P95", "operator": "LTE", "toleranceType": "PERCENT", "tolerance": 1000.001}""")
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errors[0].field").value("tolerance"))
                .andExpect(jsonPath("$.errors[0].message").value("The tolerance must be at most 1000 (percent of the baseline)."));
        create(developer, """
                {"metric": "ERROR_RATE", "operator": "LTE", "toleranceType": "PERCENT", "tolerance": 10}""")
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errors[0].field").value("toleranceType"));
        create(developer, "{}").andExpect(status().isBadRequest()).andExpect(jsonPath("$.errors.length()").value(4));

        assertThat(rules(developer).isEmpty()).as("nothing saved").isTrue();
        assertThat(audit("rule.created")).isEmpty();
    }

    @Test
    void boundaryTolerancesAreAccepted() throws Exception {
        create(developer, """
                {"metric": "P99", "operator": "LTE", "toleranceType": "ABSOLUTE", "tolerance": 0}""").andExpect(status().isCreated());
        create(developer, """
                {"metric": "AVG", "operator": "LTE", "toleranceType": "PERCENT", "tolerance": 1000}""").andExpect(status().isCreated());
        create(developer, """
                {"metric": "ERROR_RATE", "operator": "LTE", "toleranceType": "ABSOLUTE", "tolerance": 100}""").andExpect(status().isCreated());
        create(developer, """
                {"metric": "RPS", "operator": "GTE", "toleranceType": "ABSOLUTE", "tolerance": 1000000}""").andExpect(status().isCreated());
        assertThat(rules(developer).size()).isEqualTo(4);
    }

    // --- Decisions of 11 Dec ------------------------------------------------------------------------------

    @Test
    void rulesMayBePreparedBeforeTheScenarioHasABaselineAndThenNoDefaultsAreAdded() throws Exception {
        create(developer, P95_10_PERCENT.replace("10", "20")).andExpect(status().isCreated());

        setBaseline();

        assertThat(conditions(rules(developer)))
                .as("the prepared rule only")
                .containsExactly("p95 <= baseline + 20 %");
    }

    @Test
    void theFirstBaselineOfAScenarioWithoutRulesBringsTheDefaultRulesOnce() throws Exception {
        setBaseline();

        JsonNode list = rules(developer);
        assertThat(conditions(list))
                .containsExactly("p95 <= baseline + 10 %", "error rate <= baseline + 1 pp");
        assertThat(list.get(0).path("createdBy").asString()).as("by who set the baseline").isEqualTo(developerLogin);
        assertThat(audit("rule.created")).containsExactly(
                "{\"rule\":" + list.get(0).path("id").asLong() + ",\"scenario\":" + scenarioId
                        + ",\"condition\":\"p95 <= baseline + 10 %\",\"default\":true}",
                "{\"rule\":" + list.get(1).path("id").asLong() + ",\"scenario\":" + scenarioId
                        + ",\"condition\":\"error rate <= baseline + 1 pp\",\"default\":true}");

        setBaseline();
        assertThat(rules(developer).size()).as("a later baseline adds nothing").isEqualTo(2);
    }

    @Test
    void theLastRuleOfAScenarioWithABaselineStaysAndARefusalChangesNothing() throws Exception {
        setBaseline();
        JsonNode defaults = rules(developer);
        long first = defaults.get(0).path("id").asLong();
        long last = defaults.get(1).path("id").asLong();
        delete(developer, first).andExpect(status().isNoContent());

        delete(developer, last).andExpect(status().isConflict())
                .andExpect(jsonPath("$.detail").value("Rule " + last + " (error rate <= baseline + 1 pp) is the last rule of scenario "
                        + scenarioId + ", which has a baseline. A scenario with a baseline keeps at least one rule, so its runs are "
                        + "always checked: add another rule first, or change this one."));

        assertThat(rules(developer).size()).isEqualTo(1);
        assertThat(audit("rule.deleted")).hasSize(1);
    }

    @Test
    void withoutABaselineTheLastRuleMayGo() throws Exception {
        long id = read(create(developer, P95_10_PERCENT)).path("id").asLong();

        delete(developer, id).andExpect(status().isNoContent());

        assertThat(rules(developer).isEmpty()).isTrue();
    }

    @Test
    void oneRulePerMetricAndDirection() throws Exception {
        long existing = read(create(developer, P95_10_PERCENT)).path("id").asLong();

        create(developer, P95_10_PERCENT.replace("PERCENT", "ABSOLUTE")).andExpect(status().isConflict())
                .andExpect(jsonPath("$.detail").value("Scenario " + scenarioId + " already has a rule for p95 <=: rule " + existing
                        + " (p95 <= baseline + 10 %). Change that rule instead."));
        create(developer, P95_10_PERCENT.replace("LTE", "GTE")).andExpect(status().isCreated()); // the other direction
    }

    // --- Change -----------------------------------------------------------------------------------------

    @Test
    void aChangedRuleSaysWhoAndWhenAndTheAuditKeepsWhatItWas() throws Exception {
        long id = read(create(developer, P95_10_PERCENT)).path("id").asLong();
        String adminLogin = TEST_LOGIN_PREFIX + "rules-admin-" + System.nanoTime();
        userService.create(adminLogin, null, PASSWORD, Role.ADMIN);
        MockHttpSession admin = login(mvc, adminLogin, PASSWORD);

        JsonNode changed = read(update(admin, id, P95_10_PERCENT.replace("10", "15")).andExpect(status().isOk()));

        assertThat(changed.path("condition").asString()).isEqualTo("p95 <= baseline + 15 %");
        assertThat(changed.path("createdBy").asString()).isEqualTo(developerLogin);
        assertThat(changed.path("updatedBy").asString()).isEqualTo(adminLogin);
        assertThat(changed.path("updatedAt").isNull()).isFalse();
        assertThat(audit("rule.updated")).containsExactly("{\"rule\":" + id + ",\"scenario\":" + scenarioId
                + ",\"condition\":\"p95 <= baseline + 15 %\",\"was\":\"p95 <= baseline + 10 %\"}");

        update(admin, id, P95_10_PERCENT.replace("10", "15")).andExpect(status().isOk());
        assertThat(audit("rule.updated")).as("saving it unchanged is not a change").hasSize(1);
    }

    // US-14: on how many runs in a row the rule must be broken before a run fails
    @Test
    void aRuleAsksForOneToFiveRunsInARowAndKeepsItWhenAChangeLeavesItOut() throws Exception {
        JsonNode created = read(create(developer, """
                {"metric": "P95", "operator": "LTE", "toleranceType": "PERCENT", "tolerance": 10, "confirmRuns": 2}""")
                .andExpect(status().isCreated()));
        long id = created.path("id").asLong();
        assertThat(created.path("confirmRuns").asInt()).isEqualTo(2);
        assertThat(created.path("condition").asString()).as("what is checked").isEqualTo("p95 <= baseline + 10 %");
        assertThat(audit("rule.created")).containsExactly("{\"rule\":" + id + ",\"scenario\":" + scenarioId
                + ",\"condition\":\"p95 <= baseline + 10 %, fails on 2 runs in a row\",\"default\":false}");

        JsonNode wider = read(update(developer, id, P95_10_PERCENT.replace("10", "15")).andExpect(status().isOk()));
        assertThat(wider.path("confirmRuns").asInt()).as("left out: unchanged").isEqualTo(2);

        JsonNode three = read(update(developer, id, """
                {"metric": "P95", "operator": "LTE", "toleranceType": "PERCENT", "tolerance": 15, "confirmRuns": 3}""")
                .andExpect(status().isOk()));
        assertThat(three.path("confirmRuns").asInt()).as("a change of the confirmation alone is a change").isEqualTo(3);
        assertThat(audit("rule.updated")).last().isEqualTo("{\"rule\":" + id + ",\"scenario\":" + scenarioId
                + ",\"condition\":\"p95 <= baseline + 15 %, fails on 3 runs in a row\""
                + ",\"was\":\"p95 <= baseline + 15 %, fails on 2 runs in a row\"}");

        // BVA: 0 and 6 just outside, 1 and 5 the edges
        for (int outside : new int[] {0, 6}) {
            update(developer, id, P95_10_PERCENT.replace("}", ", \"confirmRuns\": " + outside + "}"))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.errors[0].field").value("confirmRuns"))
                    .andExpect(jsonPath("$.errors[0].message")
                            .value("Confirmation must be a whole number from 1 to 5 (1 = the first broken run fails)."));
        }
        for (int edge : new int[] {1, 5}) {
            update(developer, id, P95_10_PERCENT.replace("}", ", \"confirmRuns\": " + edge + "}"))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.confirmRuns").value(edge));
        }
        assertThat(read(create(developer, P95_10_PERCENT.replace("P95", "P99")).andExpect(status().isCreated()))
                        .path("confirmRuns").asInt())
                .as("a new rule without it: 1")
                .isEqualTo(1);
    }

    @Test
    void aChangeIsCheckedLikeANewRule() throws Exception {
        long p95 = read(create(developer, P95_10_PERCENT)).path("id").asLong();
        long p99 = read(create(developer, P95_10_PERCENT.replace("P95", "P99"))).path("id").asLong();

        update(developer, p99, P95_10_PERCENT.replace("10", "20")).andExpect(status().isConflict())
                .andExpect(jsonPath("$.detail").value(Matchers.containsString("rule " + p95)));
        update(developer, p99, P95_10_PERCENT.replace("10", "-5")).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errors[0].field").value("tolerance"));
        assertThat(conditions(rules(developer)))
                .containsExactly("p95 <= baseline + 10 %", "p99 <= baseline + 10 %");
    }

    @Test
    void unknownScenariosAndRulesAre404AndARuleOfAnotherScenarioIsNotFoundThroughThisOne() throws Exception {
        long other = fixture.scenario(developerId);
        long ofOther = read(mvc.perform(post("/api/v1/scenarios/" + other + "/rules").session(developer).with(browserCsrf())
                        .contentType(MediaType.APPLICATION_JSON).content(P95_10_PERCENT)))
                .path("id").asLong();

        mvc.perform(get("/api/v1/scenarios/" + Long.MAX_VALUE + "/rules").session(developer)).andExpect(status().isNotFound())
                .andExpect(jsonPath("$.detail").value("No scenario with id " + Long.MAX_VALUE));
        mvc.perform(post("/api/v1/scenarios/" + Long.MAX_VALUE + "/rules").session(developer).with(browserCsrf())
                        .contentType(MediaType.APPLICATION_JSON).content(P95_10_PERCENT))
                .andExpect(status().isNotFound());
        mvc.perform(get("/api/v1/scenarios/" + scenarioId + "/rules/" + ofOther).session(developer)).andExpect(status().isNotFound())
                .andExpect(jsonPath("$.detail").value("Scenario " + scenarioId + " has no rule with id " + ofOther));
        update(developer, ofOther, P95_10_PERCENT).andExpect(status().isNotFound());
        delete(developer, ofOther).andExpect(status().isNotFound());
    }

    // --- Roles and masking (RT-2) --------------------------------------------------------------------------

    @Test
    void viewersReadRulesWithLoginsMaskedButCannotChangeThem() throws Exception {
        long id = read(create(developer, P95_10_PERCENT)).path("id").asLong();
        update(developer, id, P95_10_PERCENT.replace("10", "12")).andExpect(status().isOk());
        String viewerLogin = TEST_LOGIN_PREFIX + "rules-viewer-" + System.nanoTime();
        userService.create(viewerLogin, null, PASSWORD, Role.VIEWER);
        MockHttpSession viewer = login(mvc, viewerLogin, PASSWORD);

        create(viewer, P95_10_PERCENT.replace("P95", "P99")).andExpect(status().isForbidden());
        update(viewer, id, P95_10_PERCENT).andExpect(status().isForbidden());
        delete(viewer, id).andExpect(status().isForbidden());

        String masked = developerLogin.charAt(0) + "***";
        JsonNode seen = rules(viewer).get(0);
        assertThat(seen.path("createdBy").asString()).isEqualTo(masked);
        assertThat(seen.path("updatedBy").asString()).isEqualTo(masked);
        assertThat(seen.path("condition").asString()).isEqualTo("p95 <= baseline + 12 %");
        assertThat(read(mvc.perform(get("/api/v1/scenarios/" + scenarioId + "/rules/" + id).session(viewer))).path("createdBy").asString())
                .isEqualTo(masked);
        assertThat(rules(viewer).size()).as("nothing changed").isEqualTo(1);
    }

    @Test
    void aCiPipelineManagesRulesWithAnApiTokenAndTheAuditSaysSo() throws Exception {
        String token = read(mvc.perform(post("/api/v1/tokens").session(developer).with(browserCsrf())
                        .contentType(MediaType.APPLICATION_JSON).content("{\"name\": \"ci\"}")))
                .path("value").asString();

        mvc.perform(post("/api/v1/scenarios/" + scenarioId + "/rules").header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON).content(P95_10_PERCENT))
                .andExpect(status().isCreated());

        Map<String, Object> entry = jdbc.queryForMap(
                "select actor_kind, actor from audit_log where action = 'rule.created' and (details->>'scenario')::bigint = ?", scenarioId);
        assertThat(entry).containsEntry("actor_kind", "TOKEN").containsEntry("actor", developerLogin);
    }

    // --- helpers ---------------------------------------------------------------------------------------

    void setBaseline() throws Exception {
        long run = fixture.run(scenarioId, 1, developerId, "COMPLETED", Results.COMPLETE, 80.0);
        mvc.perform(post("/api/v1/runs/" + run + "/baseline").session(developer).with(browserCsrf())).andExpect(status().isOk());
    }

    ResultActions create(MockHttpSession session, String body) throws Exception {
        return mvc.perform(post("/api/v1/scenarios/" + scenarioId + "/rules").session(session).with(browserCsrf())
                .contentType(MediaType.APPLICATION_JSON).content(body));
    }

    ResultActions update(MockHttpSession session, long ruleId, String body) throws Exception {
        return mvc.perform(put("/api/v1/scenarios/" + scenarioId + "/rules/" + ruleId).session(session).with(browserCsrf())
                .contentType(MediaType.APPLICATION_JSON).content(body));
    }

    ResultActions delete(MockHttpSession session, long ruleId) throws Exception {
        return mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders
                .delete("/api/v1/scenarios/" + scenarioId + "/rules/" + ruleId).session(session).with(browserCsrf()));
    }

    JsonNode rules(MockHttpSession session) throws Exception {
        return read(mvc.perform(get("/api/v1/scenarios/" + scenarioId + "/rules").session(session)).andExpect(status().isOk()));
    }

    static List<String> conditions(JsonNode rules) {
        List<String> conditions = new ArrayList<>();
        for (int i = 0; i < rules.size(); i++) {
            conditions.add(rules.get(i).path("condition").asString());
        }
        return conditions;
    }

    List<String> audit(String action) {
        return new ArrayList<>(jdbc.queryForList(
                "select details::text from audit_log where action = ? and (details->>'scenario')::bigint = ? order by id",
                String.class, action, scenarioId));
    }

    JsonNode read(ResultActions result) throws Exception {
        return json.readTree(result.andReturn().getResponse().getContentAsString());
    }
}
