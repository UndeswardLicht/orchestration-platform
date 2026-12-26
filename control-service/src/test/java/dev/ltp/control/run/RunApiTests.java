package dev.ltp.control.run;

import static dev.ltp.control.BrowserCsrf.browserCsrf;
import static dev.ltp.control.auth.AuthTestSupport.PASSWORD;
import static dev.ltp.control.auth.AuthTestSupport.TEST_LOGIN_PREFIX;
import static dev.ltp.control.auth.AuthTestSupport.login;
import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.Matchers.matchesPattern;
import static org.hamcrest.Matchers.not;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import dev.ltp.control.IntegrationTest;
import dev.ltp.control.auth.Role;
import dev.ltp.control.auth.UserRepository;
import dev.ltp.control.auth.UserService;
import dev.ltp.control.scenario.ScenarioService;
import dev.ltp.control.worker.WorkerProperties;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * US-03: configure and start a run; it goes QUEUED → RUNNING and appears in the run list. US-22: the
 * administrator's limits (max requests/s, max duration) are checked before the start and enforced while it
 * runs. US-05: the load is split evenly over the workers. Workers are played through the real worker
 * protocol ({@link FakeWorker}).
 *
 * <p>Transactional: every test is rolled back (scenario versions cannot be deleted). Before each test all
 * other workers are set OFFLINE inside the transaction, so only the test's own workers are free. The
 * scheduled watchdog and heartbeat monitor cannot see uncommitted rows; tests call them with a chosen
 * time instead of waiting.
 */
@IntegrationTest
@Transactional
@ExtendWith(OutputCaptureExtension.class)
class RunApiTests {

    static final String SCRIPT = """
            import http from 'k6/http';
            export default function () {
              http.get(__ENV.BASE_URL + '/');
            }
            """;

    static final String TARGET = "http://demo-target:8090";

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
    RunWatchdog watchdog;

    @Autowired
    RunRepository runs;

    MockHttpSession developer;

    @BeforeEach
    void onlyTheTestsOwnWorkersAreFree() throws Exception {
        jdbc.update("update workers set status = 'OFFLINE'");
        developer = signInAs(Role.DEVELOPER);
    }

    // --- Acceptance criterion ------------------------------------------------------------------------

    @Test
    void startedRunIsQueuedThenRunningOnceEveryWorkerStartedK6AndAppearsInTheRunList() throws Exception {
        long scenarioId = scenario();
        FakeWorker one = worker();
        FakeWorker two = worker();

        long runId = idOf(start(developer, body(scenarioId, 2))
                .andExpect(status().isAccepted())
                .andExpect(header().string("Location", matchesPattern("/api/v1/runs/\\d+")))
                .andExpect(jsonPath("$.status").value("QUEUED")));
        assertThat(listedStatus(runId)).isEqualTo("QUEUED");

        JsonNode first = one.takeAssignment();
        JsonNode second = two.takeAssignment();
        one.busy(first.path("segmentId").asLong());
        assertThat(listedStatus(runId)).as("one worker has not started k6 yet").isEqualTo("QUEUED");

        two.busy(second.path("segmentId").asLong());

        assertThat(listedStatus(runId)).isEqualTo("RUNNING");
        JsonNode run = details(runId).path("run");
        assertThat(run.path("startedAt").isNull()).isFalse();
        assertThat(run.path("startedBy").asString()).startsWith(TEST_LOGIN_PREFIX + "developer-");
    }

    @Test
    void runIsCompletedWhenEveryWorkerReportsANormalEnd() throws Exception {
        long scenarioId = scenario();
        FakeWorker one = worker();
        FakeWorker two = worker();
        long runId = idOf(start(developer, body(scenarioId, 2)).andExpect(status().isAccepted()));
        long first = startK6(one);
        long second = startK6(two);

        one.finish(first, 1, 0, null).andExpect(status().isNoContent());
        assertThat(listedStatus(runId)).isEqualTo("RUNNING");
        // 99: the script's own thresholds failed; the platform verdict (US-13) decides, so this is a normal end
        two.finish(second, 1, 99, null).andExpect(status().isNoContent());

        JsonNode details = details(runId);
        assertThat(details.path("run").path("status").asString()).isEqualTo("COMPLETED");
        assertThat(details.path("run").path("finishedAt").isNull()).isFalse();
        assertThat(details.path("segments").valueStream().map(s -> s.path("status").asString()))
                .containsOnly("FINISHED");
        assertThat(one.idle()).as("the worker is free again: nothing to do").isEmpty();
    }

    // --- Roles (US-23) -------------------------------------------------------------------------------

    @Test
    void viewerCannotStartARunAndNoRunIsCreated() throws Exception {
        long scenarioId = scenario();
        worker();
        long before = runs.count();

        start(signInAs(Role.VIEWER), body(scenarioId, 1)).andExpect(status().isForbidden());

        assertThat(runs.count()).isEqualTo(before);
    }

    @Test
    void viewerCanReadRuns() throws Exception {
        long scenarioId = scenario();
        worker();
        long runId = idOf(start(developer, body(scenarioId, 1)).andExpect(status().isAccepted()));
        MockHttpSession viewer = signInAs(Role.VIEWER);

        mvc.perform(get("/api/v1/runs").session(viewer)).andExpect(status().isOk());
        mvc.perform(get("/api/v1/runs/" + runId).session(viewer)).andExpect(status().isOk());
    }

    // --- US-05: even load split ---------------------------------------------------------------------

    /** US-05 AC: 4 workers are online and the run requests 400 VUs → each worker receives 100 VUs (±1). */
    @Test
    void fourHundredVusOnFourWorkersAreAHundredPerWorker() throws Exception {
        setLimits(1000, 1800);
        long scenarioId = scenario();
        List<FakeWorker> workers = List.of(worker(), worker(), worker(), worker());
        Map<String, Object> body = body(scenarioId, 4);
        body.put("profile", Map.of("type", "constant-vus", "vus", 400));
        long runId = idOf(start(developer, body).andExpect(status().isAccepted()));

        JsonNode segments = details(runId).path("segments");
        assertThat(segments.valueStream().map(s -> s.path("segment").asString()))
                .containsExactly("0:1/4", "1/4:2/4", "2/4:3/4", "3/4:1");
        assertThat(segments.valueStream().map(s -> s.path("load").path("type").asString())).containsOnly("constant-vus");
        assertThat(segments.valueStream().map(s -> s.path("load").path("vus").asInt())).containsExactly(100, 100, 100, 100);
        assertThat(segments.valueStream().map(s -> s.path("rpsLimit").asInt())).containsExactly(250, 250, 250, 250);
        assertThat(segments.valueStream().map(s -> s.path("workerName").asString()))
                .containsExactlyInAnyOrderElementsOf(workers.stream().map(w -> w.name).toList());

        List<String> assigned = new ArrayList<>();
        for (FakeWorker worker : workers) {
            JsonNode assign = worker.takeAssignment();
            assigned.add(assign.path("segment").asString());
            // every worker gets the same sequence and the whole run's 400 VUs; k6 runs its segment's part
            assertThat(assign.path("sequence").asString()).isEqualTo("0,1/4,2/4,3/4,1");
            assertThat(assign.path("entryScript").asString()).contains("executor: 'constant-vus', vus: 400,");
        }
        assertThat(assigned).containsExactlyInAnyOrder("0:1/4", "1/4:2/4", "2/4:3/4", "3/4:1");
    }

    @Test
    void vusThatDoNotDivideEvenlyGiveTheFirstWorkersOneMoreLikeK6() throws Exception {
        long scenarioId = scenario();
        worker();
        worker();
        worker();
        worker();
        long runId = idOf(start(developer, body(scenarioId, 4)).andExpect(status().isAccepted()));

        // 10 VUs on 4 workers: k6 2.4.0 runs 3, 3, 2, 2 (SegmentMathTest)
        assertThat(details(runId).path("segments").valueStream().map(s -> s.path("load").path("vus").asInt()))
                .containsExactly(3, 3, 2, 2);
    }

    @Test
    void anArrivalRateIsSplitExactlyAndItsVusLikeK6() throws Exception {
        long scenarioId = scenario();
        worker();
        worker();
        worker();
        worker();
        Map<String, Object> body = body(scenarioId, 4);
        body.put("profile", Map.of("type", "constant-arrival-rate", "rate", 10, "preAllocatedVus", 6, "maxVus", 10));
        long runId = idOf(start(developer, body).andExpect(status().isAccepted()));

        JsonNode segments = details(runId).path("segments");
        assertThat(segments.valueStream().map(s -> s.path("load").path("type").asString())).containsOnly("constant-arrival-rate");
        // k6 starts rate / workers iterations per second in each segment on average; VUs as whole numbers
        assertThat(segments.valueStream().map(s -> s.path("load").path("rate").asDouble())).containsExactly(2.5, 2.5, 2.5, 2.5);
        assertThat(segments.valueStream().map(s -> s.path("load").path("preAllocatedVus").asInt())).containsExactly(2, 2, 1, 1);
        assertThat(segments.valueStream().map(s -> s.path("load").path("maxVus").asInt())).containsExactly(3, 3, 2, 2);
    }

    // --- US-08: k6 container resources ---------------------------------------------------------------

    /**
     * US-08 AC, the Control Service's part: the k6 container of an assigned segment gets the CPU and memory
     * the administrator set, and the run keeps them (KPI-5). That the worker applies them and removes the
     * container is tested against Docker in the worker (K6ContainerRunnerTest).
     */
    @Test
    void eachWorkerGetsTheAdministratorsK6ResourcesAndTheRunKeepsThem(CapturedOutput output) throws Exception {
        setLimits(1000, 1800, "0.5", 256);
        long scenarioId = scenario();
        FakeWorker one = worker();
        FakeWorker two = worker();
        long runId = idOf(start(developer, body(scenarioId, 2)).andExpect(status().isAccepted()));

        for (FakeWorker worker : List.of(one, two)) {
            JsonNode assign = worker.takeAssignment();
            assertThat(assign.path("k6Cpus").asDouble()).isEqualTo(0.5);
            assertThat(assign.path("k6MemoryMb").asInt()).isEqualTo(256);
        }
        JsonNode run = details(runId).path("run");
        assertThat(run.path("k6Cpus").asDouble()).isEqualTo(0.5);
        assertThat(run.path("k6MemoryMb").asInt()).isEqualTo(256);
        assertThat(output.getOut()).containsPattern("action=run\\.started user=\\S+ run=" + runId + " .* k6Cpus=0\\.5 k6MemoryMb=256 ");

        // A later change applies to later runs only; the repeated ASSIGN still carries the run's own values
        setLimits(1000, 1800, "2", 1024);
        assertThat(one.takeAssignment().path("k6MemoryMb").asInt()).isEqualTo(256);
        assertThat(details(runId).path("run").path("k6MemoryMb").asInt()).isEqualTo(256);
        FakeWorker three = worker();
        long later = idOf(start(developer, body(scenarioId, 1)).andExpect(status().isAccepted()));
        assertThat(three.takeAssignment().path("k6Cpus").asDouble()).isEqualTo(2.0);
        assertThat(details(later).path("run").path("k6MemoryMb").asInt()).isEqualTo(1024);
    }

    @Test
    void aWorkerTooSmallForTheK6ResourcesIsNotFreeForTheRunAndTheAnswerSaysWhy() throws Exception {
        setLimits(1000, 1800, "4", 8192);
        long scenarioId = scenario();
        long runsBefore = runs.count();
        worker(2, 4096);
        FakeWorker big = worker(8, 16384);

        start(developer, body(scenarioId, 2))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.detail").value("2 workers were requested, but only 1 of the 2 free workers has"
                        + " the 4 CPUs and 8192 MB that k6 gets on each worker (set by an administrator). Start larger"
                        + " workers, ask for fewer, or ask an administrator to lower the k6 resources."));
        assertThat(runs.count()).as("nothing was saved").isEqualTo(runsBefore);

        long runId = idOf(start(developer, body(scenarioId, 1)).andExpect(status().isAccepted()));
        assertThat(big.takeAssignment().path("runId").asLong()).as("the big worker got it").isEqualTo(runId);
    }

    // --- What a run stores and sends to the workers ---------------------------------------------------

    @Test
    void everyParameterIsStoredAndEachWorkerGetsItsOwnSegmentWithTheTarget() throws Exception {
        long scenarioId = scenario();
        FakeWorker one = worker();
        FakeWorker two = worker();
        long runId = idOf(start(developer, body(scenarioId, 2)).andExpect(status().isAccepted()));

        JsonNode run = details(runId);
        JsonNode summary = run.path("run");
        assertThat(summary.path("scenarioId").asLong()).isEqualTo(scenarioId);
        assertThat(summary.path("scenarioVersion").asInt()).isEqualTo(1);
        assertThat(summary.path("targetUrl").asString()).isEqualTo(TARGET);
        assertThat(summary.path("profile").path("type").asString()).isEqualTo("constant-vus");
        assertThat(summary.path("profile").path("vus").asInt()).isEqualTo(10);
        assertThat(summary.path("durationSec").asInt()).isEqualTo(30);
        assertThat(summary.path("workers").asInt()).isEqualTo(2);
        assertThat(summary.path("source").asString()).isEqualTo("UI");
        assertThat(run.path("segments").valueStream().map(s -> s.path("segment").asString()))
                .containsExactly("0:1/2", "1/2:1");
        assertThat(run.path("segments").valueStream().map(s -> s.path("workerName").asString()))
                .containsExactlyInAnyOrder(one.name, two.name);

        JsonNode assign = one.takeAssignment();
        assertThat(assign.path("runId").asLong()).isEqualTo(runId);
        assertThat(assign.path("attempt").asInt()).isEqualTo(1);
        assertThat(assign.path("scriptRef").asString()).isEqualTo(Long.toString(summary.path("scenarioVersionId").asLong()));
        assertThat(assign.path("sequence").asString()).isEqualTo("0,1/2,1");
        assertThat(assign.path("env").path("BASE_URL").asString()).isEqualTo(TARGET);
        assertThat(assign.path("entryScript").asString())
                .contains("import * as script from './script.js';")
                .contains("executor: 'constant-vus', vus: 10, duration: '30s'");
        JsonNode other = two.takeAssignment();
        assertThat(List.of(assign.path("segment").asString(), other.path("segment").asString()))
                .containsExactlyInAnyOrder("0:1/2", "1/2:1");
    }

    @Test
    void assignIsRepeatedUntilTheWorkerReportsThatK6Started() throws Exception {
        long scenarioId = scenario();
        FakeWorker one = worker();
        start(developer, body(scenarioId, 1)).andExpect(status().isAccepted());

        long segmentId = one.takeAssignment().path("segmentId").asLong();
        // k6 still starting: BUSY without an active segment; the ASSIGN comes again
        assertThat(one.busy(null)).singleElement().satisfies(command ->
                assertThat(command.path("segmentId").asLong()).isEqualTo(segmentId));
        assertThat(one.busy(segmentId)).isEmpty();
        assertThat(one.busy(segmentId)).isEmpty();
    }

    @Test
    void withoutAVersionTheLatestIsRunAndAnExplicitVersionIsKept() throws Exception {
        long scenarioId = scenario();
        long adminId = users.findActiveByLogin(IntegrationTest.ADMIN_LOGIN).orElseThrow().getId();
        scenarioService.saveVersion(scenarioId, SCRIPT + "// v2\n", 1, adminId);
        worker();
        worker();

        long latest = idOf(start(developer, body(scenarioId, 1)).andExpect(status().isAccepted()));
        Map<String, Object> first = body(scenarioId, 1);
        first.put("scenarioVersion", 1);
        long pinned = idOf(start(developer, first).andExpect(status().isAccepted()));

        assertThat(details(latest).path("run").path("scenarioVersion").asInt()).isEqualTo(2);
        assertThat(details(pinned).path("run").path("scenarioVersion").asInt()).isEqualTo(1);
    }

    @Test
    void arrivalRateProfileIsStoredAndReachesK6AsAScenarioOfTheEntryModule() throws Exception {
        long scenarioId = scenario();
        FakeWorker one = worker();
        Map<String, Object> body = body(scenarioId, 1);
        body.put("profile", Map.of("type", "constant-arrival-rate", "rate", 400, "preAllocatedVus", 50));

        long runId = idOf(start(developer, body).andExpect(status().isAccepted()));

        JsonNode profile = details(runId).path("run").path("profile");
        assertThat(profile.path("type").asString()).isEqualTo("constant-arrival-rate");
        assertThat(profile.path("rate").asInt()).isEqualTo(400);
        assertThat(profile.path("preAllocatedVus").asInt()).isEqualTo(50);
        assertThat(profile.path("maxVus").asInt()).as("defaults to preAllocatedVus").isEqualTo(50);
        assertThat(one.takeAssignment().path("entryScript").asString()).contains(
                "executor: 'constant-arrival-rate', rate: 400, timeUnit: '1s', duration: '30s', gracefulStop: '30s', preAllocatedVUs: 50, maxVUs: 50");
    }

    @Test
    void onlyAWorkerWithASegmentOfTheVersionMayLoadTheScript() throws Exception {
        long scenarioId = scenario();
        FakeWorker assigned = worker();
        long runId = idOf(start(developer, body(scenarioId, 1)).andExpect(status().isAccepted()));
        FakeWorker other = worker();
        String scriptRef = Long.toString(details(runId).path("run").path("scenarioVersionId").asLong());

        assigned.script(scriptRef).andExpect(status().isOk()).andExpect(content().string(SCRIPT));
        other.script(scriptRef).andExpect(status().isForbidden());
    }

    // --- Rejected starts -----------------------------------------------------------------------------

    @Test
    void unknownScenarioOrVersionIs404AndNoRunIsCreated() throws Exception {
        long scenarioId = scenario();
        worker();
        long before = runs.count();

        start(developer, body(Long.MAX_VALUE, 1))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.detail").value("No scenario with id " + Long.MAX_VALUE));
        Map<String, Object> missingVersion = body(scenarioId, 1);
        missingVersion.put("scenarioVersion", 5);
        start(developer, missingVersion)
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.detail").value("Scenario " + scenarioId + " has no version 5"));

        assertThat(runs.count()).isEqualTo(before);
    }

    @Test
    void aTargetHostThatIsNotAVerifiedTargetIsRejectedWithTheReason() throws Exception {
        long scenarioId = scenario();
        worker();
        Map<String, Object> body = body(scenarioId, 1);
        body.put("targetUrl", "https://example.com/api");

        start(developer, body)
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errors[0].field").value("targetUrl"))
                .andExpect(jsonPath("$.errors[0].message").value(containsString("'example.com' is not a verified target")))
                .andExpect(jsonPath("$.errors[0].message").value(containsString("Targets page")));
    }

    @Test
    void wrongTargetUrlsAreRejected() throws Exception {
        long scenarioId = scenario();
        worker();
        for (String url : List.of("ftp://demo-target/", "demo-target:8090", "http://user:pw@demo-target:8090", "http:///x")) {
            Map<String, Object> body = body(scenarioId, 1);
            body.put("targetUrl", url);
            start(developer, body)
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.errors[0].field").value("targetUrl"));
        }
    }

    @Test
    void missingOrWrongFieldsAreRejectedNamingTheField() throws Exception {
        long scenarioId = scenario();
        worker();
        Map<String, Object> wrongValues = new HashMap<>();
        wrongValues.put("durationSec", 0);
        wrongValues.put("workers", 0);
        wrongValues.put("profile", Map.of("type", "constant-vus", "vus", 0));
        wrongValues.put("targetUrl", " ");
        wrongValues.put("scenarioId", null);
        Map<String, String> fieldOf = Map.of("profile", "profile.vus");
        for (var wrong : wrongValues.entrySet()) {
            Map<String, Object> body = body(scenarioId, 1);
            body.put(wrong.getKey(), wrong.getValue());
            start(developer, body)
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.errors[*].field").value(hasItem(fieldOf.getOrDefault(wrong.getKey(), wrong.getKey()))));
        }
        for (String required : List.of("profile", "durationSec", "workers", "targetUrl")) {
            Map<String, Object> body = body(scenarioId, 1);
            body.remove(required);
            start(developer, body)
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.errors[*].field").value(hasItem(required)));
        }
    }

    @Test
    void eachWorkerNeedsAtLeastOneVu() throws Exception {
        long scenarioId = scenario();
        worker();
        worker();
        Map<String, Object> body = body(scenarioId, 2);
        body.put("profile", Map.of("type", "constant-vus", "vus", 1));
        start(developer, body)
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errors[0].field").value("profile.vus"))
                .andExpect(jsonPath("$.errors[0].message").value(containsString("number of workers (2)")));

        body.put("profile", Map.of("type", "constant-arrival-rate", "rate", 10, "preAllocatedVus", 1));
        start(developer, body)
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errors[0].field").value("profile.preAllocatedVus"));

        body.put("profile", Map.of("type", "constant-arrival-rate", "rate", 10, "preAllocatedVus", 4, "maxVus", 3));
        start(developer, body)
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errors[0].field").value("profile.maxVus"));
    }

    @Test
    void unknownProfileTypeIsRejected() throws Exception {
        long scenarioId = scenario();
        worker();
        Map<String, Object> body = body(scenarioId, 1);
        body.put("profile", Map.of("type", "ramping-vus", "vus", 10));

        start(developer, body).andExpect(status().isBadRequest());
    }

    @Test
    void moreWorkersThanFreeIs409NamingBothNumbersAndNoRunIsCreated() throws Exception {
        long scenarioId = scenario();
        worker();
        FakeWorker busy = worker();
        busy.busy(null);
        long before = runs.count();

        start(developer, body(scenarioId, 2))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.detail").value(containsString("2 workers were requested, but only 1 is free")));

        assertThat(runs.count()).isEqualTo(before);
    }

    @Test
    void aWorkerWithASegmentIsNotFreeForAnotherRun() throws Exception {
        long scenarioId = scenario();
        worker();
        start(developer, body(scenarioId, 1)).andExpect(status().isAccepted());

        // The worker is still ONLINE (it has not picked the segment up yet), but already booked
        start(developer, body(scenarioId, 1))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.detail").value(containsString("only 0 are free")));
    }

    // --- Failures ------------------------------------------------------------------------------------

    @Test
    void aFailingK6ExitCodeFailsTheRunWithTheReasonAndCancelsTheOtherSegment() throws Exception {
        long scenarioId = scenario();
        FakeWorker one = worker();
        FakeWorker two = worker();
        long runId = idOf(start(developer, body(scenarioId, 2)).andExpect(status().isAccepted()));
        long first = startK6(one);
        long second = startK6(two);

        one.finish(first, 1, 107, null).andExpect(status().isNoContent());

        JsonNode run = details(runId).path("run");
        assertThat(run.path("status").asString()).isEqualTo("FAILED");
        assertThat(run.path("failureReason").asString())
                .contains("'" + one.name + "'")
                .contains("exit code 107")
                .contains("the script threw an error");
        assertThat(two.busy(second)).singleElement().satisfies(command -> {
            assertThat(command.path("type").asString()).isEqualTo("CANCEL");
            assertThat(command.path("segmentId").asLong()).isEqualTo(second);
        });
        assertThat(details(runId).path("segments").valueStream().map(s -> s.path("status").asString()))
                .containsOnly("FAILED");
    }

    @Test
    void aWorkerThatCannotRunItsSegmentFailsTheRunAtOnceWithItsError() throws Exception {
        long scenarioId = scenario();
        FakeWorker one = worker();
        long runId = idOf(start(developer, body(scenarioId, 1)).andExpect(status().isAccepted()));
        long segmentId = one.takeAssignment().path("segmentId").asLong();

        one.finish(segmentId, 1, -1, "Cannot start k6: Docker did not answer this worker").andExpect(status().isNoContent());

        JsonNode run = details(runId);
        assertThat(run.path("run").path("status").asString()).isEqualTo("FAILED");
        assertThat(run.path("run").path("failureReason").asString())
                .isEqualTo("Worker '" + one.name + "' could not run segment 1 of 1: Cannot start k6: Docker did not answer this worker");
        assertThat(run.path("segments").get(0).path("startedAt").isNull()).isTrue();
        assertThat(run.path("segments").get(0).path("exitCode").asInt()).isEqualTo(-1);
    }

    // --- What k6 logged as errors (T-15, R-2) ---------------------------------------------------------

    @Test
    void aFailedRunShowsTheErrorsOfTheSegmentThatFailedIt() throws Exception {
        long scenarioId = scenario();
        FakeWorker one = worker();
        FakeWorker two = worker();
        long runId = idOf(start(developer, body(scenarioId, 2)).andExpect(status().isAccepted()));
        long first = startK6(one);
        long second = startK6(two);
        assertThat(details(runId).path("k6Errors").isNull()).isTrue();

        one.finishWithErrors(first, 0, "TypeError: in one iteration").andExpect(status().isNoContent());
        two.finishWithErrors(second, 107, "ReferenceError: settings is not defined\n  at script.js:2:11(11)\0\n")
                .andExpect(status().isNoContent());

        JsonNode details = details(runId);
        assertThat(details.path("run").path("status").asString()).isEqualTo("FAILED");
        assertThat(details.path("k6Errors").asString())
                .isEqualTo("ReferenceError: settings is not defined\n  at script.js:2:11(11)");
    }

    /** k6 ends with 0 even if the script threw in every iteration, so the run COMPLETES; the errors say what is wrong. */
    @Test
    void aCompletedRunShowsTheFirstErrorsThatAWorkerReported() throws Exception {
        long scenarioId = scenario();
        FakeWorker one = worker();
        FakeWorker two = worker();
        FakeWorker three = worker();
        long runId = idOf(start(developer, body(scenarioId, 3)).andExpect(status().isAccepted()));
        long first = startK6(one);
        long second = startK6(two);
        long third = startK6(three);

        one.finishWithErrors(first, 0, "  ").andExpect(status().isNoContent());
        two.finishWithErrors(second, 0, "TypeError: no items").andExpect(status().isNoContent());
        three.finishWithErrors(third, 99, "TypeError: no stock").andExpect(status().isNoContent());

        JsonNode details = details(runId);
        assertThat(details.path("run").path("status").asString()).isEqualTo("COMPLETED");
        assertThat(details.path("run").path("failureReason").isNull()).isTrue();
        assertThat(details.path("k6Errors").asString()).isEqualTo("TypeError: no items");
    }

    /** RT-2: the errors quote the URLs that the script called; a viewer sees only their hosts. */
    @Test
    void aViewerSeesTheErrorsWithUrlsCutToTheirHost() throws Exception {
        long scenarioId = scenario();
        FakeWorker one = worker();
        long runId = idOf(start(developer, body(scenarioId, 1)).andExpect(status().isAccepted()));
        String errors = "GoError: Get \"http://demo-target:8090/cart?token=s3cret\": timeout";
        one.finishWithErrors(startK6(one), 107, errors).andExpect(status().isNoContent());

        assertThat(details(runId).path("k6Errors").asString()).isEqualTo(errors);
        mvc.perform(get("/api/v1/runs/" + runId).session(signInAs(Role.VIEWER)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.k6Errors").value("GoError: Get \"http://demo-target:8090/…\": timeout"));
    }

    @Test
    void errorsLongerThanTheProtocolAllowsAreRefused() throws Exception {
        long scenarioId = scenario();
        FakeWorker one = worker();
        start(developer, body(scenarioId, 1)).andExpect(status().isAccepted());
        long segmentId = startK6(one);

        one.finishWithErrors(segmentId, 107, "x".repeat(4001))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errors[0].field").value("k6Errors"))
                .andExpect(jsonPath("$.errors[0].message").value("must have at most 4000 characters"));
        one.finishWithErrors(segmentId, 107, "x".repeat(4000)).andExpect(status().isNoContent());
    }

    // --- Refusals in plain words (T-15, R-3) ----------------------------------------------------------

    /** O-1: not Bean Validation's own text, and English like the rest of the API whatever the browser prefers. */
    @Test
    void validationMessagesAreInPlainEnglishWhateverTheRequestsLanguage() throws Exception {
        Map<String, Object> body = body(scenario(), 0);
        body.put("targetUrl", "");

        mvc.perform(post("/api/v1/runs").with(browserCsrf()).session(developer).locale(java.util.Locale.GERMAN)
                        .contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(body)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errors[?(@.field == 'workers')].message").value("must be at least 1"))
                .andExpect(jsonPath("$.errors[?(@.field == 'targetUrl')].message").value("must not be empty"));
    }

    @Test
    void anAddressBodyOrParameterThatCannotBeReadIsNamedInPlainWords() throws Exception {
        mvc.perform(get("/api/v1/runs/abc").session(developer))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.detail").value("'id' in the address must be a whole number, but is 'abc'"));
        mvc.perform(post("/api/v1/runs").with(browserCsrf()).session(developer)
                        .contentType(MediaType.APPLICATION_JSON).content("{\"workers\": \"many\""))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.detail").value(containsString("could not be read")))
                .andExpect(jsonPath("$.detail").value(org.hamcrest.Matchers.not(containsString("Exception"))));
        mvc.perform(get("/api/v1/runs/compare").param("a", "1").session(developer))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errors[0].field").value("b"))
                .andExpect(jsonPath("$.errors[0].message").value("is required"));
    }

    @Test
    void aShortRunThatEndsBeforeItsStartWasReportedStillCompletes() throws Exception {
        long scenarioId = scenario();
        FakeWorker one = worker();
        long runId = idOf(start(developer, body(scenarioId, 1)).andExpect(status().isAccepted()));
        long segmentId = one.takeAssignment().path("segmentId").asLong();

        one.finish(segmentId, 1, 0, null).andExpect(status().isNoContent());

        JsonNode run = details(runId).path("run");
        assertThat(run.path("status").asString()).isEqualTo("COMPLETED");
        assertThat(run.path("startedAt").isNull()).isFalse();
    }

    @Test
    void finishReportsAreChecked() throws Exception {
        long scenarioId = scenario();
        FakeWorker one = worker();
        FakeWorker other = worker();
        long runId = idOf(start(developer, body(scenarioId, 1)).andExpect(status().isAccepted()));
        long segmentId = startK6(one);

        other.finish(segmentId, 1, 0, null).andExpect(status().isForbidden());
        one.finish(segmentId, 2, 0, null).andExpect(status().isConflict());
        one.finish(Long.MAX_VALUE, 1, 0, null).andExpect(status().isNotFound());
        assertThat(listedStatus(runId)).isEqualTo("RUNNING");

        one.finish(segmentId, 1, 0, null).andExpect(status().isNoContent());
        one.finish(segmentId, 1, 1, null).andExpect(status().isNoContent());
        assertThat(listedStatus(runId)).as("the repeated report is ignored").isEqualTo("COMPLETED");
    }

    @Test
    void aRunWhoseWorkersDoNotStartWithin30SecondsFails() throws Exception {
        long scenarioId = scenario();
        FakeWorker one = worker();
        FakeWorker late = worker();
        long runId = idOf(start(developer, body(scenarioId, 2)).andExpect(status().isAccepted()));
        startK6(one);
        late.takeAssignment();

        watchdog.check(Instant.now().plusSeconds(20));
        assertThat(listedStatus(runId)).isEqualTo("QUEUED");
        watchdog.check(Instant.now().plusSeconds(31));

        JsonNode run = details(runId).path("run");
        assertThat(run.path("status").asString()).isEqualTo("FAILED");
        assertThat(run.path("failureReason").asString())
                .startsWith("Not every worker started k6 within 30 s")
                .contains("'" + late.name + "'")
                .doesNotContain("'" + one.name + "'");
        assertThat(late.idle()).as("the late worker gets nothing more to do").isEmpty();
    }

    // A lost, shut down or restarted worker: RunReassignApiTests (US-07)

    @Test
    void aRunWhoseEndIsNeverReportedFailsAfterDurationPlusGrace() throws Exception {
        long scenarioId = scenario();
        FakeWorker one = worker();
        long runId = idOf(start(developer, body(scenarioId, 1)).andExpect(status().isAccepted()));
        startK6(one);

        watchdog.check(Instant.now().plusSeconds(30 + 60));
        assertThat(listedStatus(runId)).isEqualTo("RUNNING");
        watchdog.check(Instant.now().plusSeconds(30 + 121));

        JsonNode run = details(runId).path("run");
        assertThat(run.path("status").asString()).isEqualTo("FAILED");
        assertThat(run.path("failureReason").asString()).contains("did not end within 120 s").contains("'" + one.name + "'");
    }

    // --- Reading -------------------------------------------------------------------------------------

    @Test
    void theRunListIsNewestFirstAndCanBeFilteredByStatus() throws Exception {
        long scenarioId = scenario();
        FakeWorker one = worker();
        worker();
        long older = idOf(start(developer, body(scenarioId, 1)).andExpect(status().isAccepted()));
        long newer = idOf(start(developer, body(scenarioId, 1)).andExpect(status().isAccepted()));
        startK6(one);

        JsonNode page = page("/api/v1/runs");
        assertThat(page.path("items").get(0).path("id").asLong()).isEqualTo(newer);
        assertThat(page.path("items").get(1).path("id").asLong()).isEqualTo(older);
        assertThat(page.path("items").get(0).path("scenarioName").asString()).startsWith("it-run-scenario-");

        long running = runIdOfWorker(one);
        mvc.perform(get("/api/v1/runs").param("status", "RUNNING").session(developer))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items[*].id").value(hasItem((int) running)))
                .andExpect(jsonPath("$.items[*].status").value(not(hasItem("QUEUED"))));
        mvc.perform(get("/api/v1/runs").param("size", "1").session(developer))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items.length()").value(1))
                .andExpect(jsonPath("$.size").value(1));
    }

    @Test
    void wrongListParametersAre400() throws Exception {
        mvc.perform(get("/api/v1/runs").param("size", "0").session(developer)).andExpect(status().isBadRequest());
        mvc.perform(get("/api/v1/runs").param("size", "101").session(developer)).andExpect(status().isBadRequest());
        mvc.perform(get("/api/v1/runs").param("page", "-1").session(developer)).andExpect(status().isBadRequest());
        mvc.perform(get("/api/v1/runs").param("status", "SLEEPING").session(developer)).andExpect(status().isBadRequest());
    }

    @Test
    void unknownRunIs404() throws Exception {
        mvc.perform(get("/api/v1/runs/" + Long.MAX_VALUE).session(developer))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.detail").value("No run with id " + Long.MAX_VALUE));
    }

    // --- US-22: limits ---------------------------------------------------------------------------------

    @Test
    void aRunAskingForMoreRequestsPerSecondThanTheLimitIsRejectedNamingTheLimit(CapturedOutput output) throws Exception {
        setLimits(1000, 1800);
        long scenarioId = scenario();
        worker();
        Map<String, Object> body = body(scenarioId, 1);
        body.put("profile", Map.of("type", "constant-arrival-rate", "rate", 2000, "preAllocatedVus", 100));
        Integer before = jdbc.queryForObject("select count(*) from runs", Integer.class);

        start(developer, body)
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.detail").value(
                        "The run asks for 2000 requests/s, more than the limit of 1000 requests/s per run set by an administrator."))
                .andExpect(jsonPath("$.errors[0].field").value("profile.rate"))
                .andExpect(jsonPath("$.errors[0].message").value(containsString("at most 1000 iterations/s")))
                .andExpect(jsonPath("$.limit.name").value("max_rps"))
                .andExpect(jsonPath("$.limit.value").value(1000))
                .andExpect(jsonPath("$.limit.requested").value(2000));

        assertThat(jdbc.queryForObject("select count(*) from runs", Integer.class)).isEqualTo(before);
        assertThat(output.getOut()).containsPattern(
                "action=run\\.refused user=it-developer-\\d+ reason=max_rps limit=1000 requested=2000");
    }

    @Test
    void aRunLongerThanTheLimitIsRejectedNamingTheLimit(CapturedOutput output) throws Exception {
        setLimits(1000, 1800);
        long scenarioId = scenario();
        worker();
        Map<String, Object> body = body(scenarioId, 1);
        body.put("durationSec", 1801);

        start(developer, body)
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.detail").value("The run is longer than the limit of 30 min per run set by an administrator."))
                .andExpect(jsonPath("$.errors[0].field").value("durationSec"))
                .andExpect(jsonPath("$.errors[0].message").value(containsString("at most 1800 s (30 min)")))
                .andExpect(jsonPath("$.limit.name").value("max_duration_sec"))
                .andExpect(jsonPath("$.limit.value").value(1800))
                .andExpect(jsonPath("$.limit.requested").value(1801));
        assertThat(output.getOut()).containsPattern("action=run\\.refused user=\\S+ reason=max_duration_sec limit=1800 requested=1801");
    }

    @Test
    void aRunExactlyAtTheLimitsIsStarted(CapturedOutput output) throws Exception {
        setLimits(1000, 1800);
        long scenarioId = scenario();
        worker();
        Map<String, Object> body = body(scenarioId, 1);
        body.put("profile", Map.of("type", "constant-arrival-rate", "rate", 1000, "preAllocatedVus", 100));
        body.put("durationSec", 1800);

        long runId = idOf(start(developer, body).andExpect(status().isAccepted()));

        assertThat(details(runId).path("run").path("rpsLimit").asInt()).isEqualTo(1000);
        assertThat(output.getOut()).containsPattern("action=run\\.started user=\\S+ run=" + runId
                + " scenario=" + scenarioId + " version=1 host=demo-target target=\\d+ profile=constant-arrival-rate rate=1000"
                + " durationSec=1800 workers=1 rpsLimit=1000 k6Cpus=1 k6MemoryMb=512 warmupSec=10 source=UI");
    }

    @Test
    void eachWorkerGetsItsShareOfTheRpsLimitAndIsStoppedAfterTheDurationPlusGrace() throws Exception {
        setLimits(1000, 1800);
        long scenarioId = scenario();
        List<FakeWorker> workers = List.of(worker(), worker(), worker());
        long runId = idOf(start(developer, body(scenarioId, 3)).andExpect(status().isAccepted()));

        Map<String, List<String>> argsBySegment = new HashMap<>();
        for (FakeWorker worker : workers) {
            JsonNode assign = worker.takeAssignment();
            argsBySegment.put(
                    assign.path("segment").asString(),
                    assign.path("k6Args").valueStream().map(JsonNode::asString).toList());
            // 30 s duration + 60 s stop grace (ltp.runs.stop-grace)
            assertThat(assign.path("stopAfterSec").asInt()).isEqualTo(90);
        }
        // k6 --rps applies to each k6 and is not split by the segment (ADR-0007): 334 + 333 + 333 = 1000
        assertThat(argsBySegment).containsExactlyInAnyOrderEntriesOf(Map.of(
                "0:1/3", List.of("--rps", "334"),
                "1/3:2/3", List.of("--rps", "333"),
                "2/3:1", List.of("--rps", "333")));
        assertThat(details(runId).path("run").path("rpsLimit").asInt()).isEqualTo(1000);
    }

    @Test
    void aRunKeepsTheLimitsItStartedWithAndNewLimitsApplyToLaterRuns() throws Exception {
        setLimits(1000, 1800);
        long scenarioId = scenario();
        FakeWorker one = worker();
        FakeWorker two = worker();
        long first = idOf(start(developer, body(scenarioId, 2)).andExpect(status().isAccepted()));

        setLimits(100, 60);

        assertThat(details(first).path("run").path("rpsLimit").asInt()).isEqualTo(1000);
        assertThat(one.takeAssignment().path("k6Args").valueStream().map(JsonNode::asString))
                .as("still the share of the old limit")
                .containsExactly("--rps", "500");
        startK6(two);

        Map<String, Object> longer = body(scenarioId, 1);
        longer.put("durationSec", 61);
        start(developer, longer)
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.limit.name").value("max_duration_sec"))
                .andExpect(jsonPath("$.limit.value").value(60));

        FakeWorker three = worker();
        long second = idOf(start(developer, body(scenarioId, 1)).andExpect(status().isAccepted()));
        assertThat(details(second).path("run").path("rpsLimit").asInt()).isEqualTo(100);
        assertThat(three.takeAssignment().path("k6Args").valueStream().map(JsonNode::asString))
                .containsExactly("--rps", "100");
    }

    @Test
    void moreWorkersThanRequestsPerSecondOfTheLimitIsRejected() throws Exception {
        setLimits(2, 1800);
        long scenarioId = scenario();
        worker();
        worker();
        worker();
        Map<String, Object> body = body(scenarioId, 3);

        start(developer, body)
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errors[0].field").value("workers"))
                .andExpect(jsonPath("$.errors[0].message").value(containsString("at least 1 request/s")))
                .andExpect(jsonPath("$.limit.name").value("max_rps"));
    }

    @Test
    void aConstantVuRunHasNoRateToCheckAndIsCappedAtRunTime() throws Exception {
        setLimits(10, 1800);
        long scenarioId = scenario();
        FakeWorker one = worker();
        Map<String, Object> body = body(scenarioId, 1);
        body.put("profile", Map.of("type", "constant-vus", "vus", 500));

        start(developer, body).andExpect(status().isAccepted());

        assertThat(one.takeAssignment().path("k6Args").valueStream().map(JsonNode::asString)).containsExactly("--rps", "10");
    }

    @Test
    void aHostThatIsNotATargetIsWrittenToTheAuditLog(CapturedOutput output) throws Exception {
        long scenarioId = scenario();
        Map<String, Object> body = body(scenarioId, 1);
        body.put("targetUrl", "https://example.com/");

        start(developer, body).andExpect(status().isBadRequest());

        assertThat(output.getOut()).containsPattern("action=run\\.refused user=\\S+ reason=host_unknown host=example\\.com");
    }

    // DEF-09: KPI-6 found that URLs refused before the host check (user info, fragment, scheme) left no audit entry
    @ParameterizedTest
    @CsvSource(delimiter = '|', textBlock = """
            http://demo-target@evil-%s.test     | must not contain a user name or password
            http://evil-%s.test#@demo-target    | must not contain a fragment (#...)
            ftp://demo-target/%s                | must start with http:// or https://
            demo-target:8090/%s                 | must start with http:// or https://
            """)
    void aTargetUrlThatCannotBeUsedIsRefusedAndWrittenToTheAuditLog(String pattern, String error) throws Exception {
        long scenarioId = scenario();
        String url = pattern.formatted(System.nanoTime());
        Map<String, Object> body = body(scenarioId, 1);
        body.put("targetUrl", url);

        start(developer, body)
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errors[0].field").value("targetUrl"))
                .andExpect(jsonPath("$.errors[0].message").value(error));

        Map<String, Object> entry = jdbc.queryForMap(
                "select actor, details::text as details from audit_log"
                        + " where action = 'run.refused' and details->>'targetUrl' = ?",
                url);
        assertThat((String) entry.get("actor")).startsWith(TEST_LOGIN_PREFIX + "developer-");
        assertThat((String) entry.get("details")).contains("\"reason\":\"invalid_target\"").contains(error);
    }

    @Test
    void aRefusedStartStaysInTheAuditLogAlthoughNoRunIsCreated() throws Exception {
        long scenarioId = scenario();
        String host = "refused-" + System.nanoTime() + ".example.com";
        Map<String, Object> body = body(scenarioId, 1);
        body.put("targetUrl", "https://" + host + "/");
        long runsBefore = jdbc.queryForObject("select count(*) from runs", Long.class);

        start(developer, body).andExpect(status().isBadRequest());

        assertThat(jdbc.queryForObject("select count(*) from runs", Long.class)).isEqualTo(runsBefore);
        // Written in its own transaction: committed although the start (and this test) is rolled back
        Map<String, Object> entry = jdbc.queryForMap(
                "select actor_kind, actor, ip, details::text as details from audit_log"
                        + " where action = 'run.refused' and details->>'host' = ?",
                host);
        assertThat(entry.get("actor_kind")).isEqualTo("USER");
        assertThat((String) entry.get("actor")).startsWith(TEST_LOGIN_PREFIX + "developer-");
        assertThat(entry.get("ip")).isEqualTo("127.0.0.1");
        assertThat((String) entry.get("details")).isEqualTo("{\"reason\":\"host_unknown\",\"host\":\"" + host + "\"}");
    }

    @Test
    void anAcceptedStartIsInTheAuditLogWithItsParameters() throws Exception {
        long scenarioId = scenario();
        worker();

        long runId = idOf(start(developer, body(scenarioId, 1)).andExpect(status().isAccepted()));

        Map<String, Object> entry = jdbc.queryForMap(
                "select actor, details::text as details from audit_log"
                        + " where action = 'run.started' and (details->>'run')::bigint = ?",
                runId);
        assertThat((String) entry.get("actor")).startsWith(TEST_LOGIN_PREFIX + "developer-");
        assertThat((String) entry.get("details"))
                .startsWith("{\"run\":" + runId + ",\"scenario\":" + scenarioId + ",\"version\":1,\"host\":\"demo-target\"")
                .contains("\"source\":\"UI\"");
    }

    @Test
    void k6StoppedByTheWorkerAfterDurationPlusGraceFailsTheRunWithTheReason() throws Exception {
        long scenarioId = scenario();
        FakeWorker one = worker();
        long runId = idOf(start(developer, body(scenarioId, 1)).andExpect(status().isAccepted()));
        long segmentId = startK6(one);

        one.finish(segmentId, 1, 105, "k6 was still running 90 s after its start (the run's duration plus the grace period) and was stopped")
                .andExpect(status().isNoContent());

        JsonNode run = details(runId);
        assertThat(run.path("run").path("status").asString()).isEqualTo("FAILED");
        assertThat(run.path("run").path("failureReason").asString()).isEqualTo("k6 on worker '" + one.name
                + "' (segment 1 of 1): k6 was still running 90 s after its start (the run's duration plus the grace"
                + " period) and was stopped");
        assertThat(run.path("segments").get(0).path("status").asString()).isEqualTo("FAILED");
        assertThat(run.path("segments").get(0).path("exitCode").asInt()).isEqualTo(105);
    }

    @Test
    void anEndReportedWithAnErrorFailsTheRunEvenWithExitCodeZero() throws Exception {
        long scenarioId = scenario();
        FakeWorker one = worker();
        long runId = idOf(start(developer, body(scenarioId, 1)).andExpect(status().isAccepted()));
        long segmentId = startK6(one);

        one.finish(segmentId, 1, 0, "k6 was still running 90 s after its start and was stopped").andExpect(status().isNoContent());

        assertThat(details(runId).path("run").path("status").asString()).isEqualTo("FAILED");
    }

    // --- Helpers -------------------------------------------------------------------------------------

    /** The administrator sets the limits (rolled back with the test). */
    /** The run limits with the default k6 resources (1 CPU, 512 MB). */
    void setLimits(int maxRps, int maxDurationSec) throws Exception {
        setLimits(maxRps, maxDurationSec, "1", 512);
    }

    void setLimits(int maxRps, int maxDurationSec, String k6Cpus, int k6MemoryMb) throws Exception {
        setLimits(maxRps, maxDurationSec, k6Cpus, k6MemoryMb, 10);
    }

    void setLimits(int maxRps, int maxDurationSec, String k6Cpus, int k6MemoryMb, int warmupSec) throws Exception {
        MockHttpSession admin = login(mvc, IntegrationTest.ADMIN_LOGIN, IntegrationTest.ADMIN_PASSWORD);
        mvc.perform(put("/api/v1/settings/limits")
                        .session(admin)
                        .with(browserCsrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"maxRps\": " + maxRps + ", \"maxDurationSec\": " + maxDurationSec
                                + ", \"k6Cpus\": " + k6Cpus + ", \"k6MemoryMb\": " + k6MemoryMb
                                + ", \"warmupSec\": " + warmupSec + "}"))
                .andExpect(status().isOk());
    }


    MockHttpSession signInAs(Role role) throws Exception {
        String login = TEST_LOGIN_PREFIX + role.name().toLowerCase() + "-" + System.nanoTime();
        userService.create(login, null, PASSWORD, role);
        return login(mvc, login, PASSWORD);
    }

    long scenario() {
        long adminId = users.findActiveByLogin(IntegrationTest.ADMIN_LOGIN).orElseThrow().getId();
        return scenarioService.create("it-run-scenario-" + System.nanoTime(), null, SCRIPT, adminId).id();
    }

    FakeWorker worker() throws Exception {
        return FakeWorker.register(mvc, json, workerProperties.registrationToken(), "it-run-worker-" + System.nanoTime());
    }

    FakeWorker worker(int cpus, int memMb) throws Exception {
        return FakeWorker.register(
                mvc, json, workerProperties.registrationToken(), "it-run-worker-" + System.nanoTime(), cpus, memMb);
    }

    /** The worker takes its ASSIGN and reports that k6 started; returns the segment id. */
    static long startK6(FakeWorker worker) throws Exception {
        long segmentId = worker.takeAssignment().path("segmentId").asLong();
        assertThat(worker.busy(segmentId)).isEmpty();
        return segmentId;
    }

    static Map<String, Object> body(long scenarioId, int workers) {
        Map<String, Object> body = new HashMap<>();
        body.put("scenarioId", scenarioId);
        body.put("targetUrl", TARGET);
        body.put("profile", Map.of("type", "constant-vus", "vus", 10));
        body.put("durationSec", 30);
        body.put("workers", workers);
        return body;
    }

    ResultActions start(MockHttpSession session, Map<String, Object> body) throws Exception {
        return mvc.perform(post("/api/v1/runs")
                .session(session)
                .with(browserCsrf())
                .contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsString(body)));
    }

    long idOf(ResultActions result) throws Exception {
        return json.readTree(result.andReturn().getResponse().getContentAsString()).path("runId").asLong();
    }

    JsonNode details(long runId) throws Exception {
        String body = mvc.perform(get("/api/v1/runs/" + runId).session(developer))
                .andExpect(status().isOk())
                .andReturn()
                .getResponse()
                .getContentAsString();
        return json.readTree(body);
    }

    JsonNode page(String url) throws Exception {
        return json.readTree(mvc.perform(get(url).session(developer))
                .andExpect(status().isOk())
                .andReturn()
                .getResponse()
                .getContentAsString());
    }

    /** Status of the run as the run list shows it. */
    String listedStatus(long runId) throws Exception {
        return page("/api/v1/runs?size=100").path("items").valueStream()
                .filter(item -> item.path("id").asLong() == runId)
                .findFirst()
                .orElseThrow(() -> new AssertionError("run " + runId + " not in the list"))
                .path("status")
                .asString();
    }

    long runIdOfWorker(FakeWorker worker) {
        return jdbc.queryForObject(
                "select run_id from run_segments where worker_id = ? and status = 'RUNNING'", Long.class, worker.id);
    }
}
