package dev.ltp.control.run;

import static dev.ltp.control.BrowserCsrf.browserCsrf;
import static dev.ltp.control.auth.AuthTestSupport.PASSWORD;
import static dev.ltp.control.auth.AuthTestSupport.TEST_LOGIN_PREFIX;
import static dev.ltp.control.auth.AuthTestSupport.login;
import static dev.ltp.control.run.RunApiTests.body;
import static dev.ltp.control.run.RunApiTests.startK6;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import dev.ltp.control.IntegrationTest;
import dev.ltp.control.audit.Audit;
import dev.ltp.control.auth.Role;
import dev.ltp.control.auth.UserRepository;
import dev.ltp.control.auth.UserService;
import dev.ltp.control.scenario.ScenarioService;
import dev.ltp.control.worker.WorkerProperties;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * T-06 egress control on the Control Service side: the ASSIGN command names the run's verified host, and a
 * worker that reports a request to another host fails the run with a reason that names both hosts; the
 * other workers get CANCEL, and the audit log records {@code egress.violation}. The detection itself (k6's
 * output, stopping k6) is the worker's: {@code EgressCheckTest}, {@code K6JsonTailerTest}, {@code
 * SegmentExecutorTest}.
 *
 * <p>Transactional like {@link RunApiTests}: only the test's own workers are free.
 */
@IntegrationTest
@Transactional
class RunEgressApiTests {

    static final String FOREIGN_ERROR = "k6 sent a request to 'api.example.org', which is not the run's target host 'demo-target'";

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

    MockHttpSession developer;

    @BeforeEach
    void onlyTheTestsOwnWorkersAreFree() throws Exception {
        jdbc.update("update workers set status = 'OFFLINE'");
        String login = TEST_LOGIN_PREFIX + "developer-" + System.nanoTime();
        userService.create(login, null, PASSWORD, Role.DEVELOPER);
        developer = login(mvc, login, PASSWORD);
    }

    @Test
    void theAssignCommandNamesTheRunsVerifiedHost() throws Exception {
        FakeWorker worker = worker();
        start(1);

        JsonNode assign = worker.takeAssignment();

        assertThat(assign.path("allowedHost").asString()).isEqualTo("demo-target");
        assertThat(assign.path("env").path("BASE_URL").asString()).isEqualTo(RunApiTests.TARGET);
    }

    @Test
    void aRequestToAnotherHostFailsTheRunWithTheReasonStopsTheOtherWorkersAndIsAudited() throws Exception {
        FakeWorker one = worker();
        FakeWorker two = worker();
        long runId = start(2);
        long first = startK6(one);
        long second = startK6(two);

        one.finish(first, 1, 105, FOREIGN_ERROR, "api.example.org").andExpect(status().isNoContent());

        JsonNode run = run(runId);
        assertThat(run.path("status").asString()).isEqualTo("FAILED");
        assertThat(run.path("failureReason").asString())
                .isEqualTo("The script sent a request to 'api.example.org', which is not this run's verified target "
                        + "host 'demo-target', so worker '" + one.name + "' stopped k6 (segment 1 of 2) and the run "
                        + "was aborted. A redirect to another host counts too: start the run against the host it "
                        + "redirects to, or set redirects: 0 in the script");
        assertThat(details(runId).path("segments")).extracting(segment -> segment.path("status").asString())
                .containsExactly("FAILED", "FAILED");
        // The other worker stops its k6 with its next heartbeat
        assertThat(two.busy(second)).extracting(command -> command.path("type").asString()).containsExactly("CANCEL");

        assertThat(audit(runId)).singleElement().satisfies(entry -> {
            assertThat(entry.toString()).isEqualTo("{\"run\":" + runId + ",\"segment\":1,\"worker\":\"" + one.name
                    + "\",\"host\":\"api.example.org\",\"target\":\"demo-target\"}");
        });
        assertThat(jdbc.queryForObject(
                        "select actor_kind from audit_log where action = ? and details->>'run' = ?",
                        String.class, Audit.EGRESS_VIOLATION, Long.toString(runId)))
                .isEqualTo("SYSTEM");
    }

    @Test
    void aForeignHostFailsTheRunEvenWithExitCodeZeroAndNoError() throws Exception {
        // A request in k6's last lines, read after k6 ended normally
        FakeWorker worker = worker();
        long runId = start(1);
        long segment = startK6(worker);

        worker.finish(segment, 1, 0, null, "10.0.0.7").andExpect(status().isNoContent());

        assertThat(run(runId).path("status").asString()).isEqualTo("FAILED");
        assertThat(run(runId).path("failureReason").asString()).startsWith("The script sent a request to '10.0.0.7'");
        assertThat(audit(runId)).hasSize(1);
    }

    @Test
    void theSecondWorkersReportOfTheSameRunIsNotAuditedAgain() throws Exception {
        FakeWorker one = worker();
        FakeWorker two = worker();
        long runId = start(2);
        long first = startK6(one);
        long second = startK6(two);
        one.finish(first, 1, 105, FOREIGN_ERROR, "api.example.org").andExpect(status().isNoContent());
        String reason = run(runId).path("failureReason").asString();

        two.finish(second, 1, 105, FOREIGN_ERROR, "api.example.org").andExpect(status().isNoContent());

        assertThat(run(runId).path("failureReason").asString()).as("the first reason stays").isEqualTo(reason);
        assertThat(audit(runId)).as("its segment had already failed with the run").hasSize(1);
    }

    @Test
    void aRunThatIsBeingCancelledIsStillCancelledButTheViolationIsAudited() throws Exception {
        FakeWorker worker = worker();
        long runId = start(1);
        long segment = startK6(worker);
        mvc.perform(post("/api/v1/runs/" + runId + "/cancel").session(developer).with(browserCsrf()))
                .andExpect(status().isAccepted());

        worker.finish(segment, 1, 105, FOREIGN_ERROR, "api.example.org").andExpect(status().isNoContent());

        assertThat(run(runId).path("status").asString()).isEqualTo("CANCELLED");
        assertThat(audit(runId)).singleElement()
                .satisfies(entry -> assertThat(entry.path("host").asString()).isEqualTo("api.example.org"));
    }

    @Test
    void aForeignHostLongerThanADnsNameIsRefused() throws Exception {
        FakeWorker worker = worker();
        long runId = start(1);
        long segment = startK6(worker);

        worker.finish(segment, 1, 105, FOREIGN_ERROR, "a".repeat(254))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errors[0].field").value("foreignHost"));

        assertThat(run(runId).path("status").asString()).isEqualTo("RUNNING");
        assertThat(audit(runId)).isEmpty();
    }

    // --- helpers -------------------------------------------------------------------------------------

    FakeWorker worker() throws Exception {
        return FakeWorker.register(mvc, json, workerProperties.registrationToken(), "it-egress-worker-" + System.nanoTime());
    }

    long scenario;

    long start(int workers) throws Exception {
        if (scenario == 0) {
            long adminId = users.findActiveByLogin(IntegrationTest.ADMIN_LOGIN).orElseThrow().getId();
            scenario = scenarioService.create("it-egress-scenario-" + System.nanoTime(), null, RunApiTests.SCRIPT, adminId).id();
        }
        String answer = mvc.perform(post("/api/v1/runs")
                        .session(developer)
                        .with(browserCsrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(body(scenario, workers))))
                .andExpect(status().isAccepted())
                .andReturn()
                .getResponse()
                .getContentAsString();
        return json.readTree(answer).path("runId").asLong();
    }

    JsonNode details(long runId) throws Exception {
        return json.readTree(mvc.perform(get("/api/v1/runs/" + runId).session(developer))
                .andExpect(status().isOk())
                .andReturn()
                .getResponse()
                .getContentAsString());
    }

    JsonNode run(long runId) throws Exception {
        return details(runId).path("run");
    }

    /** The details of the run's {@code egress.violation} entries, oldest first. */
    List<JsonNode> audit(long runId) {
        return jdbc.queryForList(
                        "select details::text from audit_log where action = ? and details->>'run' = ? order by id",
                        String.class, Audit.EGRESS_VIOLATION, Long.toString(runId))
                .stream()
                .map(json::readTree)
                .toList();
    }
}
