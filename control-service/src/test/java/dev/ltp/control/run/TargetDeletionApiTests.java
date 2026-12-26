package dev.ltp.control.run;

import static dev.ltp.control.BrowserCsrf.browserCsrf;
import static dev.ltp.control.auth.AuthTestSupport.PASSWORD;
import static dev.ltp.control.auth.AuthTestSupport.TEST_LOGIN_PREFIX;
import static dev.ltp.control.auth.AuthTestSupport.login;
import static dev.ltp.control.run.RunApiTests.startK6;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import dev.ltp.control.IntegrationTest;
import dev.ltp.control.auth.Role;
import dev.ltp.control.auth.UserRepository;
import dev.ltp.control.auth.UserService;
import dev.ltp.control.scenario.ScenarioService;
import dev.ltp.control.worker.WorkerProperties;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * DEF-14 (found by ES-02, probe V3): deleting a verified target cancels the runs that load it. Before the fix the
 * delete was accepted and the runs went on to COMPLETED.
 */
@IntegrationTest
@Transactional
class TargetDeletionApiTests {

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

    String ownerLogin;
    MockHttpSession owner;
    MockHttpSession colleague;
    long scenarioId;
    String host;
    long targetId;

    @BeforeEach
    void aVerifiedTargetOfADeveloperAndAColleague() throws Exception {
        jdbc.update("update workers set status = 'OFFLINE'");
        ownerLogin = newUser(Role.DEVELOPER);
        owner = login(mvc, ownerLogin, PASSWORD);
        colleague = login(mvc, newUser(Role.DEVELOPER), PASSWORD);
        long ownerId = users.findActiveByLogin(ownerLogin).orElseThrow().getId();
        scenarioId = scenarioService.create("it-def14-" + System.nanoTime(), null, RunApiTests.SCRIPT, ownerId).id();
        host = "shop-" + System.nanoTime() + ".def14.test";
        targetId = verifiedTarget(host, ownerId);
    }

    @Test
    void deletingATargetCancelsItsRunningAndQueuedRunsWhoeverStartedThem() throws Exception {
        FakeWorker one = worker();
        long running = start(colleague, host);
        long segment = startK6(one);
        assertThat(details(running).path("run").path("status").asString()).isEqualTo("RUNNING");
        worker();
        long queued = start(owner, host);

        deleteTarget(owner).andExpect(status().isNoContent());

        for (long id : List.of(running, queued)) {
            JsonNode details = details(id);
            assertThat(details.path("run").path("status").asString()).isEqualTo("CANCELLING");
            assertThat(details.path("run").path("cancelledBy").asString()).isEqualTo(ownerLogin);
            assertThat(details.path("cancelledWithTarget").asBoolean()).isTrue();
        }
        assertThat(audit(running)).isEqualTo("{\"run\":" + running + ",\"status\":\"RUNNING\",\"host\":\"" + host
                + "\",\"reason\":\"target_deleted\",\"target\":" + targetId + "}");
        assertThat(audit(queued)).contains("\"status\":\"QUEUED\"").contains("target_deleted");

        // From here on it is an ordinary cancel: the worker is told to stop k6 with its next heartbeat
        assertThat(one.busy(segment)).extracting(command -> command.path("type").asString()).containsExactly("CANCEL");
        one.finish(segment, 1, 105, null).andExpect(status().isNoContent());
        JsonNode ended = details(running);
        assertThat(ended.path("run").path("status").asString()).isEqualTo("CANCELLED");
        assertThat(ended.path("cancelledWithTarget").asBoolean()).as("still said after the end").isTrue();
    }

    @Test
    void otherRunsAreLeftAsTheyAre() throws Exception {
        FakeWorker one = worker();
        long ended = start(owner, host);
        one.finish(startK6(one), 1, 0, null).andExpect(status().isNoContent());
        worker();
        long cancelling = start(colleague, host);
        mvc.perform(post("/api/v1/runs/" + cancelling + "/cancel").session(colleague).with(browserCsrf()))
                .andExpect(status().isAccepted());
        String canceller = details(cancelling).path("run").path("cancelledBy").asString();
        worker();
        long elsewhere = start(owner, "demo-target");

        deleteTarget(owner).andExpect(status().isNoContent());

        assertThat(details(ended).path("run").path("status").asString()).isEqualTo("COMPLETED");
        assertThat(details(cancelling).path("run").path("cancelledBy").asString())
                .isEqualTo(canceller)
                .isNotEqualTo(ownerLogin);
        assertThat(details(elsewhere).path("run").path("status").asString()).isEqualTo("QUEUED");
        for (long id : List.of(ended, cancelling, elsewhere)) {
            assertThat(details(id).path("cancelledWithTarget").asBoolean()).isFalse();
        }
    }

    /** Only the creator and admins may delete (D12); a refused delete must not stop anything. */
    @Test
    void aRefusedDeleteCancelsNothing() throws Exception {
        worker();
        long runId = start(owner, host);

        deleteTarget(colleague).andExpect(status().isForbidden());

        assertThat(details(runId).path("run").path("status").asString()).isEqualTo("QUEUED");
    }

    @Test
    void aViewerSeesWhyTheRunWasCancelledButNotByWhom() throws Exception {
        worker();
        long runId = start(owner, host);
        deleteTarget(owner).andExpect(status().isNoContent());

        JsonNode seen = read(login(mvc, newUser(Role.VIEWER), PASSWORD), runId);

        assertThat(seen.path("cancelledWithTarget").asBoolean()).isTrue();
        assertThat(seen.path("run").path("cancelledBy").asString()).endsWith("***").isNotEqualTo(ownerLogin);
    }

    // --- helpers -------------------------------------------------------------------------------------

    private long verifiedTarget(String name, long createdBy) {
        return jdbc.queryForObject("""
                insert into targets (host, token, created_by, created_at, verified_at, verified_by_method, last_check_at)
                values (?, rpad(?, 43, 'x'), ?, now(), now(), 'HTTP', now()) returning id""",
                Long.class, name, Long.toString(System.nanoTime()), createdBy);
    }

    private ResultActions deleteTarget(MockHttpSession session) throws Exception {
        return mvc.perform(delete("/api/v1/targets/" + targetId).session(session).with(browserCsrf()));
    }

    private long start(MockHttpSession session, String targetHost) throws Exception {
        Map<String, Object> body = RunApiTests.body(scenarioId, 1);
        body.put("targetUrl", "http://" + targetHost + ":8090");
        String answer = mvc.perform(post("/api/v1/runs")
                        .session(session)
                        .with(browserCsrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(body)))
                .andExpect(status().isAccepted())
                .andReturn()
                .getResponse()
                .getContentAsString();
        return json.readTree(answer).path("runId").asLong();
    }

    private JsonNode details(long runId) throws Exception {
        return read(owner, runId);
    }

    private JsonNode read(MockHttpSession session, long runId) throws Exception {
        return json.readTree(mvc.perform(get("/api/v1/runs/" + runId).session(session))
                .andExpect(status().isOk())
                .andReturn()
                .getResponse()
                .getContentAsString());
    }

    private String audit(long runId) {
        return jdbc.queryForObject(
                "select details::text from audit_log where action = 'run.cancelled' and details->>'run' = ?",
                String.class, Long.toString(runId));
    }

    private FakeWorker worker() throws Exception {
        return FakeWorker.register(mvc, json, workerProperties.registrationToken(), "it-def14-worker-" + System.nanoTime());
    }

    private String newUser(Role role) {
        String login = TEST_LOGIN_PREFIX + role.name().toLowerCase() + "-" + System.nanoTime();
        userService.create(login, null, PASSWORD, role);
        return login;
    }
}
