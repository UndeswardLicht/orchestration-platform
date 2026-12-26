package dev.ltp.control.run;

import dev.ltp.control.auth.AuthenticatedUser;
import dev.ltp.control.auth.Role;
import dev.ltp.control.regression.Verdict;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.headers.Header;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.ExampleObject;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import java.net.URI;
import java.time.Instant;
import java.util.List;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * Configure, start and cancel runs, and read them (US-03, US-04). Every role may read; starting and
 * cancelling need DEVELOPER or ADMIN (US-23). A start is answered 202: the run is QUEUED, and becomes RUNNING once every worker has started
 * k6. The same endpoint serves CI pipelines with an API token (US-15).
 */
@RestController
@RequestMapping("/api/v1/runs")
@Tag(name = "Runs", description = "Distributed load test runs")
class RunController {

    private static final String START_EXAMPLE = """
            {"scenarioId": 12, "scenarioVersion": 3, "targetUrl": "http://demo-target:8090",
             "profile": {"type": "constant-vus", "vus": 200}, "durationSec": 120, "workers": 4}""";

    private static final String START_RATE_EXAMPLE = """
            {"scenarioId": 12, "targetUrl": "http://demo-target:8090",
             "profile": {"type": "constant-arrival-rate", "rate": 400, "preAllocatedVus": 100, "maxVus": 200},
             "durationSec": 60, "workers": 2}""";

    private static final String SUMMARY_EXAMPLE = """
            {"id": 481, "scenarioId": 12, "scenarioName": "Checkout API", "scenarioVersion": 3, "scenarioVersionId": 31,
             "targetUrl": "http://demo-target:8090", "profile": {"type": "constant-vus", "vus": 200},
             "durationSec": 120, "workers": 4, "rpsLimit": 1000, "k6Cpus": 1.0, "k6MemoryMb": 512, "warmupSec": 10,
             "status": "RUNNING", "failureReason": null, "startedBy": "dana",
             "source": "UI", "createdAt": "2026-11-30T10:00:00Z", "startedAt": "2026-11-30T10:00:03Z", "finishedAt": null,
             "cancelledBy": null, "cancelRequestedAt": null, "reassigned": false, "baseline": false,
             "verdict": "PENDING"}""";

    private static final String CANCELLING_EXAMPLE = """
            {"id": 481, "scenarioId": 12, "scenarioName": "Checkout API", "scenarioVersion": 3, "scenarioVersionId": 31,
             "targetUrl": "http://demo-target:8090", "profile": {"type": "constant-vus", "vus": 200},
             "durationSec": 120, "workers": 4, "rpsLimit": 1000, "k6Cpus": 1.0, "k6MemoryMb": 512, "warmupSec": 10,
             "status": "CANCELLING", "failureReason": null, "startedBy": "dana",
             "source": "UI", "createdAt": "2026-11-30T10:00:00Z", "startedAt": "2026-11-30T10:00:03Z", "finishedAt": null,
             "cancelledBy": "vera", "cancelRequestedAt": "2026-11-30T10:01:10Z", "reassigned": false, "baseline": false,
             "verdict": "PENDING"}""";

    private static final String REASSIGNED_EXAMPLE = """
            {"id": 481, "scenarioId": 12, "scenarioName": "Checkout API", "scenarioVersion": 3, "scenarioVersionId": 31,
             "targetUrl": "http://demo-target:8090", "profile": {"type": "constant-vus", "vus": 200},
             "durationSec": 120, "workers": 4, "rpsLimit": 1000, "k6Cpus": 1.0, "k6MemoryMb": 512, "warmupSec": 10,
             "status": "RUNNING", "failureReason": null, "startedBy": "dana",
             "source": "UI", "createdAt": "2026-11-30T10:00:00Z", "startedAt": "2026-11-30T10:00:03Z", "finishedAt": null,
             "cancelledBy": null, "cancelRequestedAt": null, "reassigned": true, "baseline": false,
             "verdict": "PENDING"}""";

    // Segment 2 was reissued: worker-2 was lost, and worker-5 runs the rest of its load (US-07)
    private static final String DETAILS_EXAMPLE = "{\"run\": " + REASSIGNED_EXAMPLE + """
            , "segments": [
              {"index": 0, "segment": "0:1/4", "workerId": 3, "workerName": "worker-1", "attempt": 1, "status": "RUNNING",
               "assignedAt": "2026-11-30T10:00:00Z", "startedAt": "2026-11-30T10:00:02Z", "finishedAt": null, "exitCode": null,
               "load": {"type": "constant-vus", "vus": 50}, "rpsLimit": 250,
               "metrics": {"seconds": 57, "requests": 2871, "failed": 0, "peakVus": 50, "lastSecond": "2026-11-30T10:00:59Z"},
               "previousAttempts": []},
              {"index": 1, "segment": "1/4:2/4", "workerId": 7, "workerName": "worker-5", "attempt": 2, "status": "RUNNING",
               "assignedAt": "2026-11-30T10:00:48Z", "startedAt": "2026-11-30T10:00:51Z", "finishedAt": null, "exitCode": null,
               "load": {"type": "constant-vus", "vus": 50}, "rpsLimit": 250,
               "metrics": {"seconds": 38, "requests": 1903, "failed": 0, "peakVus": 50, "lastSecond": "2026-11-30T10:00:59Z"},
               "previousAttempts": [{"attempt": 1, "workerId": 4, "workerName": "worker-2", "assignedAt": "2026-11-30T10:00:00Z",
                 "startedAt": "2026-11-30T10:00:02Z", "endedAt": "2026-11-30T10:00:48Z", "endedBecause": "LOST"}]},
              {"index": 2, "segment": "2/4:3/4", "workerId": 5, "workerName": "worker-3", "attempt": 1, "status": "RUNNING",
               "assignedAt": "2026-11-30T10:00:00Z", "startedAt": "2026-11-30T10:00:02Z", "finishedAt": null, "exitCode": null,
               "load": {"type": "constant-vus", "vus": 50}, "rpsLimit": 250,
               "metrics": {"seconds": 57, "requests": 2871, "failed": 0, "peakVus": 50, "lastSecond": "2026-11-30T10:00:59Z"},
               "previousAttempts": []},
              {"index": 3, "segment": "3/4:1", "workerId": 6, "workerName": "worker-4", "attempt": 1, "status": "RUNNING",
               "assignedAt": "2026-11-30T10:00:00Z", "startedAt": "2026-11-30T10:00:03Z", "finishedAt": null, "exitCode": null,
               "load": {"type": "constant-vus", "vus": 50}, "rpsLimit": 250,
               "metrics": {"seconds": 57, "requests": 2871, "failed": 0, "peakVus": 50, "lastSecond": "2026-11-30T10:00:59Z"},
               "previousAttempts": []}],
             "cancelledWithTarget": false,
             "summary": {"p50": 38.2, "p95": 77.4, "p99": 301.9, "mean": 47.1, "max": 1210.5, "rps": 398.6, "errorRate": 0.002,
              "requests": 19930, "failed": 40, "seconds": 50, "from": "2026-11-30T10:00:13Z", "to": "2026-11-30T10:01:02Z",
              "warmupSec": 10, "warmupLeftOut": true, "gapSeconds": 0, "partial": false, "done": false},
             "baseline": {"id": 7, "scenarioId": 12, "runId": 455, "scenarioVersion": 2, "active": true, "setBy": "dana",
                          "setAt": "2026-12-02T16:00:00Z", "replacedAt": null, "p95": 81.0, "p99": 290.2, "rps": 49.1,
                          "errorRate": 0.0},
             "verdict": null}""";

    // A COMPLETED run of the same scenario, compared with its baseline (US-13); the verdict examples differ only in
    // what follows the run
    private static final String ENDED_RUN = """
            {"id": 482, "scenarioId": 12, "scenarioName": "Checkout API", "scenarioVersion": 3, "scenarioVersionId": 31,
             "targetUrl": "http://demo-target:8090", "profile": {"type": "constant-vus", "vus": 200},
             "durationSec": 120, "workers": 1, "rpsLimit": 1000, "k6Cpus": 1.0, "k6MemoryMb": 512, "warmupSec": 10,
             "startedBy": "dana", "source": "API", "createdAt": "2026-12-11T10:00:00Z", "startedAt": "2026-12-11T10:00:03Z",
             "finishedAt": "2026-12-11T10:02:04Z", "cancelledBy": null, "cancelRequestedAt": null, "reassigned": false,
             "baseline": false, """;

    private static final String FINISHED_SEGMENT = """
            , "segments": [
              {"index": 0, "segment": "0:1", "workerId": 3, "workerName": "worker-1", "attempt": 1, "status": "FINISHED",
               "assignedAt": "2026-12-11T10:00:00Z", "startedAt": "2026-12-11T10:00:03Z", "finishedAt": "2026-12-11T10:02:04Z",
               "exitCode": 0, "load": {"type": "constant-vus", "vus": 200}, "rpsLimit": 1000,
               "metrics": {"seconds": 121, "requests": 48210, "failed": 96, "peakVus": 200, "lastSecond": "2026-12-11T10:02:03Z"},
               "previousAttempts": []}],
             "cancelledWithTarget": false""";

    private static final String BASELINE_EXAMPLE = """
            , "baseline": {"id": 7, "scenarioId": 12, "runId": 455, "scenarioVersion": 3, "active": true, "setBy": "dana",
                           "setAt": "2026-12-02T16:00:00Z", "replacedAt": null, "p95": 77.4, "p99": 301.9, "rps": 398.6,
                           "errorRate": 0.002}""";

    private static final String ERROR_RATE_RESULT = """
            {"ruleId": 32, "metric": "ERROR_RATE", "operator": "LTE", "toleranceType": "ABSOLUTE", "tolerance": 1,
             "condition": "error rate <= baseline + 1 pp", "baseline": 0.002, "actual": 0.002, "limit": 0.012, "diff": 0.0,
             "diffPct": 0.0, "status": "PASS", "confirmRuns": 1, "inARow": 0}""";

    // +30 % p95, as the Demo Target's factor 1.3 gives it: "p95 <= baseline + 10 %" is broken
    private static final String FAIL_EXAMPLE = "{\"run\": " + ENDED_RUN + """
            "status": "COMPLETED", "failureReason": null, "verdict": "FAIL"}""" + FINISHED_SEGMENT + """
            , "summary": {"p50": 50.1, "p95": 101.2, "p99": 390.4, "mean": 61.3, "max": 1502.0, "rps": 401.2, "errorRate": 0.002,
              "requests": 44132, "failed": 88, "seconds": 110, "from": "2026-12-11T10:00:13Z", "to": "2026-12-11T10:02:02Z",
              "warmupSec": 10, "warmupLeftOut": true, "gapSeconds": 0, "partial": false, "done": true}""" + BASELINE_EXAMPLE + """
            , "verdict": {"verdict": "FAIL", "reason": null, "baselineId": 7, "baselineRunId": 455,
              "lastReportAt": "2026-12-11T10:02:04Z", "computedAt": "2026-12-11T10:02:05Z", "rules": [
               {"ruleId": 31, "metric": "P95", "operator": "LTE", "toleranceType": "PERCENT", "tolerance": 10,
                "condition": "p95 <= baseline + 10 %", "baseline": 77.4, "actual": 101.2, "limit": 85.14, "diff": 23.8,
                "diffPct": 30.75, "status": "FAIL", "confirmRuns": 1, "inARow": 1},
               """ + ERROR_RATE_RESULT + "]}}";

    private static final String PASS_EXAMPLE = "{\"run\": " + ENDED_RUN + """
            "status": "COMPLETED", "failureReason": null, "verdict": "PASS"}""" + FINISHED_SEGMENT + """
            , "summary": {"p50": 39.0, "p95": 79.0, "p99": 305.2, "mean": 48.0, "max": 1190.0, "rps": 399.1, "errorRate": 0.002,
              "requests": 43901, "failed": 88, "seconds": 110, "from": "2026-12-11T10:00:13Z", "to": "2026-12-11T10:02:02Z",
              "warmupSec": 10, "warmupLeftOut": true, "gapSeconds": 0, "partial": false, "done": true}""" + BASELINE_EXAMPLE + """
            , "verdict": {"verdict": "PASS", "reason": null, "baselineId": 7, "baselineRunId": 455,
              "lastReportAt": "2026-12-11T10:02:04Z", "computedAt": "2026-12-11T10:02:05Z", "rules": [
               {"ruleId": 31, "metric": "P95", "operator": "LTE", "toleranceType": "PERCENT", "tolerance": 10,
                "condition": "p95 <= baseline + 10 %", "baseline": 77.4, "actual": 79.0, "limit": 85.14, "diff": 1.6,
                "diffPct": 2.07, "status": "PASS", "confirmRuns": 1, "inARow": 0},
               """ + ERROR_RATE_RESULT + "]}}";

    // +15 % p95 under a rule that needs 2 runs in a row (US-14): the first broken run only warns
    private static final String WARN_EXAMPLE = "{\"run\": " + ENDED_RUN + """
            "status": "COMPLETED", "failureReason": null, "verdict": "WARN"}""" + FINISHED_SEGMENT + """
            , "summary": {"p50": 45.6, "p95": 88.9, "p99": 341.0, "mean": 55.2, "max": 1330.0, "rps": 400.3, "errorRate": 0.002,
              "requests": 44033, "failed": 88, "seconds": 110, "from": "2026-12-11T10:00:13Z", "to": "2026-12-11T10:02:02Z",
              "warmupSec": 10, "warmupLeftOut": true, "gapSeconds": 0, "partial": false, "done": true}""" + BASELINE_EXAMPLE + """
            , "verdict": {"verdict": "WARN", "reason": null, "baselineId": 7, "baselineRunId": 455,
              "lastReportAt": "2026-12-11T10:02:04Z", "computedAt": "2026-12-11T10:02:05Z", "rules": [
               {"ruleId": 31, "metric": "P95", "operator": "LTE", "toleranceType": "PERCENT", "tolerance": 10,
                "condition": "p95 <= baseline + 10 %", "baseline": 77.4, "actual": 88.9, "limit": 85.14, "diff": 11.5,
                "diffPct": 14.86, "status": "WARN", "confirmRuns": 2, "inARow": 1},
               """ + ERROR_RATE_RESULT + "]}}";

    private static final String NO_BASELINE_EXAMPLE = "{\"run\": " + ENDED_RUN + """
            "status": "COMPLETED", "failureReason": null, "verdict": "NO_BASELINE"}""" + FINISHED_SEGMENT + """
            , "summary": {"p50": 39.0, "p95": 79.0, "p99": 305.2, "mean": 48.0, "max": 1190.0, "rps": 399.1, "errorRate": 0.002,
              "requests": 43901, "failed": 88, "seconds": 110, "from": "2026-12-11T10:00:13Z", "to": "2026-12-11T10:02:02Z",
              "warmupSec": 10, "warmupLeftOut": true, "gapSeconds": 0, "partial": false, "done": true},
             "verdict": {"verdict": "NO_BASELINE",
              "reason": "The scenario has no baseline yet, so there is nothing to compare with. Set a COMPLETED run as its baseline; the runs after it are compared with it.",
              "baselineId": null, "baselineRunId": null, "lastReportAt": "2026-12-11T10:02:04Z",
              "computedAt": "2026-12-11T10:02:05Z", "rules": []}}""";

    private static final String ERROR_EXAMPLE = "{\"run\": " + ENDED_RUN + """
            "status": "FAILED", "verdict": "ERROR",
             "failureReason": "k6 on worker 'worker-1' (segment 1 of 1) ended with exit code 107: the script threw an error"},
             "segments": [
              {"index": 0, "segment": "0:1", "workerId": 3, "workerName": "worker-1", "attempt": 1, "status": "FAILED",
               "assignedAt": "2026-12-11T10:00:00Z", "startedAt": "2026-12-11T10:00:03Z", "finishedAt": "2026-12-11T10:00:40Z",
               "exitCode": 107, "load": {"type": "constant-vus", "vus": 200}, "rpsLimit": 1000,
               "metrics": {"seconds": 37, "requests": 14021, "failed": 3120, "peakVus": 200, "lastSecond": "2026-12-11T10:00:39Z"},
               "previousAttempts": []}],
             "cancelledWithTarget": false,
             "summary": {"p50": 48.2, "p95": 95.0, "p99": 402.7, "mean": 58.8, "max": 1388.0, "rps": 383.9, "errorRate": 0.223,
              "requests": 10364, "failed": 2311, "seconds": 27, "from": "2026-12-11T10:00:13Z", "to": "2026-12-11T10:00:39Z",
              "warmupSec": 10, "warmupLeftOut": true, "gapSeconds": 0, "partial": true, "done": true}""" + BASELINE_EXAMPLE + """
            , "verdict": {"verdict": "ERROR",
              "reason": "The run FAILED, so it is not compared with the baseline. Only a COMPLETED run gets PASS or FAIL.",
              "baselineId": null, "baselineRunId": null, "lastReportAt": "2026-12-11T10:00:40Z",
              "computedAt": "2026-12-11T10:00:40Z", "rules": []}}""";

    private static final String LIST_EXAMPLE = "{\"items\": [" + SUMMARY_EXAMPLE + ", " + ENDED_RUN + """
            "status": "COMPLETED", "failureReason": null, "verdict": "FAIL"}], "page": 0, "size": 20, "total": 2}""";

    // US-18: GET /api/v1/runs?scenarioId=12&verdict=FAIL — the failed runs of one scenario, newest first
    private static final String HISTORY_EXAMPLE = "{\"items\": [" + ENDED_RUN + """
            "status": "COMPLETED", "failureReason": null, "verdict": "FAIL"}], "page": 0, "size": 20, "total": 1}""";

    private static final String EMPTY_LIST_EXAMPLE = """
            {"items": [], "page": 0, "size": 20, "total": 0}""";


    private static final String SECONDS_EXAMPLE = """
            [{"second": "2026-11-30T10:00:15Z", "workers": 4, "requests": 401, "failed": 1, "vus": 400,
              "p50": 38.0, "p95": 76.9, "p99": 290.4, "mean": 46.8},
             {"second": "2026-11-30T10:00:16Z", "workers": 4, "requests": 398, "failed": 0, "vus": 400,
              "p50": 37.6, "p95": 78.1, "p99": 305.2, "mean": 47.3}]""";

    private static final String VALIDATION_EXAMPLE = """
            {"type": "about:blank", "title": "Bad Request", "status": 400, "detail": "Validation failed",
             "instance": "/api/v1/runs", "correlationId": "4f6c1b2e-0d1a-4c9e-9a51-2f0e3c7d8b61",
             "errors": [{"field": "targetUrl", "message": "host 'example.com' is not a verified target. Add it on the Targets page, publish its token as a file or DNS record to prove you control it, verify it, then start the run again."}]}""";

    private static final String LIMIT_EXAMPLE = """
            {"type": "about:blank", "title": "Bad Request", "status": 400,
             "detail": "The run asks for 2000 requests/s, more than the limit of 1000 requests/s per run set by an administrator.",
             "instance": "/api/v1/runs", "correlationId": "4f6c1b2e-0d1a-4c9e-9a51-2f0e3c7d8b61",
             "errors": [{"field": "profile.rate", "message": "must be at most 1000 iterations/s: every iteration sends at least one request, and an administrator allows at most 1000 requests/s per run"}],
             "limit": {"name": "max_rps", "value": 1000, "requested": 2000}}""";

    private static final String FORBIDDEN_EXAMPLE = """
            {"type": "about:blank", "title": "Forbidden", "status": 403,
             "detail": "Your role does not allow this action.", "instance": "/api/v1/runs",
             "correlationId": "4f6c1b2e-0d1a-4c9e-9a51-2f0e3c7d8b61"}""";

    private static final String NOT_FOUND_EXAMPLE = """
            {"type": "about:blank", "title": "Not Found", "status": 404,
             "detail": "Scenario 12 has no version 5", "instance": "/api/v1/runs",
             "correlationId": "4f6c1b2e-0d1a-4c9e-9a51-2f0e3c7d8b61"}""";

    private static final String RUN_NOT_FOUND_EXAMPLE = """
            {"type": "about:blank", "title": "Not Found", "status": 404,
             "detail": "No run with id 481", "instance": "/api/v1/runs/481",
             "correlationId": "4f6c1b2e-0d1a-4c9e-9a51-2f0e3c7d8b61"}""";

    private static final String NO_WORKERS_EXAMPLE = """
            {"type": "about:blank", "title": "Conflict", "status": 409,
             "detail": "4 workers were requested, but only 2 are free (ONLINE and not running another test). Start more workers or ask for fewer.",
             "instance": "/api/v1/runs", "correlationId": "4f6c1b2e-0d1a-4c9e-9a51-2f0e3c7d8b61"}""";

    @Schema(description = "What to run, against which target, how hard, how long and on how many workers")
    record StartRunRequest(
            @Schema(description = "Id of the scenario to run", example = "12") @NotNull Long scenarioId,
            @Schema(example = "3", nullable = true, description = "Version number of the scenario; omitted = the latest")
                    @Min(1)
                    Integer scenarioVersion,
            @Schema(
                            example = "http://demo-target:8090",
                            description = "Base URL of the system under test, passed to the script as BASE_URL. Only "
                                    + "http/https; its host must be a verified target (exactly this host, any port).")
                    @NotBlank
                    String targetUrl,
            @NotNull @Valid LoadProfile profile,
            @Schema(example = "120", description = "Seconds of load; at most the administrator's limit (default 30 min)")
                    @NotNull
                    @Min(1)
                    @Max(86_400)
                    Integer durationSec,
            @Schema(example = "4", description = "Number of workers that share the load; each must be free")
                    @NotNull
                    @Min(1)
                    @Max(1000)
                    Integer workers) {}

    private final RunService runService;

    RunController(RunService runService) {
        this.runService = runService;
    }

    @PostMapping
    @PreAuthorize(Role.IS_DEVELOPER)
    @Operation(
            operationId = "startRun",
            summary = "Start a run",
            description = "Checks the scenario version, the target, the load profile, the administrator's limits "
                    + "(max requests/s and duration, US-22) and that enough workers are free, then saves the run as "
                    + "QUEUED with one execution segment per worker. k6 caps every worker at its share of the RPS "
                    + "limit and is stopped if it still runs 60 s (ltp.runs.stop-grace) after the duration. Each worker gets "
                    + "its segment with its next heartbeat (every 2 s); the run is RUNNING once every worker has "
                    + "started k6, and COMPLETED once all have finished. If not every worker starts within 30 s, "
                    + "the run FAILED. Needs the DEVELOPER or ADMIN role.\n\n"
                    + "**From a pipeline (US-15):** send only `Authorization: Bearer ltp_…` (an API token, no CSRF "
                    + "header and no session). The run is stored with `source: API` and the audit entry `run.started` "
                    + "names the token by its prefix. Each call starts a new run: a retried CI step should first look "
                    + "for its run in `GET /api/v1/runs?status=QUEUED`.",
            requestBody = @io.swagger.v3.oas.annotations.parameters.RequestBody(
                    content = @Content(examples = {
                        @ExampleObject(name = "constant VUs", value = START_EXAMPLE),
                        @ExampleObject(name = "arrival rate", value = START_RATE_EXAMPLE)
                    })))
    @ApiResponse(
            responseCode = "202",
            description = "Accepted and QUEUED; `Location` points at the run (`GET` it with the same token to follow the run)",
            headers = @Header(
                    name = "Location",
                    description = "The run's path",
                    schema = @Schema(type = "string", format = "uri-reference", example = "/api/v1/runs/481")),
            content = @Content(
                    schema = @Schema(implementation = RunStarted.class),
                    examples = @ExampleObject(value = "{\"runId\": 481, \"status\": \"QUEUED\"}")))
    @ApiResponse(
            responseCode = "400",
            description = "A field is missing or wrong, the target host is not a verified target, or a limit is exceeded; "
                    + "`errors` names the field, and `limit` names the exceeded limit",
            content = @Content(
                    mediaType = "application/problem+json",
                    schema = @Schema(implementation = ProblemDetail.class),
                    examples = {
                        @ExampleObject(name = "host not verified", value = VALIDATION_EXAMPLE),
                        @ExampleObject(name = "limit exceeded", value = LIMIT_EXAMPLE)
                    }))
    @ApiResponse(
            responseCode = "403",
            description = "Viewers cannot start runs; no run is created",
            content = @Content(
                    mediaType = "application/problem+json",
                    schema = @Schema(implementation = ProblemDetail.class),
                    examples = @ExampleObject(value = FORBIDDEN_EXAMPLE)))
    @ApiResponse(
            responseCode = "404",
            description = "No such scenario or version",
            content = @Content(
                    mediaType = "application/problem+json",
                    schema = @Schema(implementation = ProblemDetail.class),
                    examples = @ExampleObject(value = NOT_FOUND_EXAMPLE)))
    @ApiResponse(
            responseCode = "409",
            description = "Fewer workers are free than requested",
            content = @Content(
                    mediaType = "application/problem+json",
                    schema = @Schema(implementation = ProblemDetail.class),
                    examples = @ExampleObject(value = NO_WORKERS_EXAMPLE)))
    ResponseEntity<RunStarted> start(
            @Valid @RequestBody StartRunRequest body, @AuthenticationPrincipal AuthenticatedUser user) {
        RunStarted started = runService.start(
                new RunService.StartRun(
                        body.scenarioId(),
                        body.scenarioVersion(),
                        body.targetUrl(),
                        body.profile(),
                        body.durationSec(),
                        body.workers()),
                user.id(),
                // A pipeline signs in with an API token, the web app with a password (US-15)
                user.isToken() ? RunSource.API : RunSource.UI);
        return ResponseEntity.accepted()
                .location(URI.create("/api/v1/runs/" + started.runId()))
                .body(started);
    }

    @PostMapping("/{id}/cancel")
    @PreAuthorize(Role.IS_DEVELOPER)
    @Operation(
            operationId = "cancelRun",
            summary = "Cancel a run",
            description = "Stops a QUEUED or RUNNING run (US-04). The run is CANCELLING at once; each of its workers "
                    + "gets CANCEL with its next heartbeat (every 2 s), stops k6 (3 s to end, then killed), removes the "
                    + "container and confirms. The run is CANCELLED when every worker has confirmed, or 10 s after the "
                    + "cancel at the latest (ltp.runs.cancel-timeout), then naming the workers that did not confirm. "
                    + "What was measured until then stays, and the summary is marked partial. Cancelling a CANCELLING "
                    + "run again changes nothing. Any DEVELOPER or ADMIN may cancel any run; the audit log records who.")
    @ApiResponse(
            responseCode = "202",
            description = "Accepted: the run is CANCELLING",
            content = @Content(
                    schema = @Schema(implementation = RunSummary.class),
                    examples = @ExampleObject(value = CANCELLING_EXAMPLE)))
    @ApiResponse(
            responseCode = "403",
            description = "Viewers cannot cancel runs; nothing changes",
            content = @Content(
                    mediaType = "application/problem+json",
                    schema = @Schema(implementation = ProblemDetail.class),
                    examples = @ExampleObject(value = """
                            {"type": "about:blank", "title": "Forbidden", "status": 403,
                             "detail": "Your role does not allow this action.", "instance": "/api/v1/runs/481/cancel",
                             "correlationId": "4f6c1b2e-0d1a-4c9e-9a51-2f0e3c7d8b61"}""")))
    @ApiResponse(
            responseCode = "404",
            description = "No such run",
            content = @Content(
                    mediaType = "application/problem+json",
                    schema = @Schema(implementation = ProblemDetail.class),
                    examples = @ExampleObject(value = RUN_NOT_FOUND_EXAMPLE)))
    @ApiResponse(
            responseCode = "409",
            description = "The run has already ended",
            content = @Content(
                    mediaType = "application/problem+json",
                    schema = @Schema(implementation = ProblemDetail.class),
                    examples = @ExampleObject(value = """
                            {"type": "about:blank", "title": "Conflict", "status": 409,
                             "detail": "Run 481 has already ended (COMPLETED); only a QUEUED or RUNNING run can be cancelled.",
                             "instance": "/api/v1/runs/481/cancel",
                             "correlationId": "4f6c1b2e-0d1a-4c9e-9a51-2f0e3c7d8b61"}""")))
    ResponseEntity<RunSummary> cancel(
            @Parameter(description = "Run id", example = "481") @PathVariable long id,
            @AuthenticationPrincipal AuthenticatedUser user) {
        return ResponseEntity.accepted().body(runService.cancel(id, user.id()));
    }

    @GetMapping
    @Operation(
            operationId = "listRuns",
            summary = "List runs",
            description = """
                    Runs of every scenario, newest first. Every filter is optional and they combine: `scenarioId` gives \
                    the run history of one scenario (all its versions, US-18), `status` and `verdict` keep runs in that \
                    state, `from` and `to` keep runs requested in that time range (`from` included, `to` not). An \
                    unknown scenario has no runs (an empty page, not 404). For a VIEWER, logins are masked (`d***`) \
                    and target URLs lose user-info, query and fragment.""")
    @ApiResponse(
            responseCode = "200",
            description = "One page of runs",
            content = @Content(
                    schema = @Schema(implementation = RunPage.class),
                    examples = {
                        @ExampleObject(name = "all", summary = "Every run, newest first", value = LIST_EXAMPLE),
                        @ExampleObject(
                                name = "history",
                                summary = "A scenario's failed runs (scenarioId=12&verdict=FAIL)",
                                value = HISTORY_EXAMPLE),
                        @ExampleObject(name = "empty", summary = "No run matches the filters", value = EMPTY_LIST_EXAMPLE)
                    }))
    @ApiResponse(
            responseCode = "400",
            description = "Unknown status or verdict, a time that is not ISO-8601, `to` not after `from`, or page/size "
                    + "out of range",
            content = @Content(
                    mediaType = "application/problem+json",
                    schema = @Schema(implementation = ProblemDetail.class),
                    examples = @ExampleObject(value = """
                            {"type": "about:blank", "title": "Bad Request", "status": 400, "detail": "Validation failed",
                             "instance": "/api/v1/runs",
                             "correlationId": "4f6c1b2e-0d1a-4c9e-9a51-2f0e3c7d8b61", "errors": [{"field": "size", "message": "must be between 1 and 100"}]}""")))
    RunPage list(
            @Parameter(description = "Only the runs of this scenario, of any of its versions (its run history)",
                            example = "12")
                    @RequestParam(required = false)
                    Long scenarioId,
            @Parameter(description = "Only runs in this status", example = "RUNNING") @RequestParam(required = false)
                    RunStatus status,
            @Parameter(description = "Only runs with this verdict (`PENDING` while a run goes and shortly after)",
                            example = "FAIL")
                    @RequestParam(required = false)
                    Verdict verdict,
            @Parameter(description = "Only runs requested at or after this time (ISO-8601)", example = "2026-12-01T00:00:00Z")
                    @RequestParam(required = false)
                    @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME)
                    Instant from,
            @Parameter(description = "Only runs requested before this time (ISO-8601); after `from`",
                            example = "2026-12-24T00:00:00Z")
                    @RequestParam(required = false)
                    @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME)
                    Instant to,
            @Parameter(description = "0-based page", example = "0") @RequestParam(defaultValue = "0") int page,
            @Parameter(description = "Runs per page, 1 to 100", example = "20") @RequestParam(defaultValue = "20")
                    int size,
            @AuthenticationPrincipal AuthenticatedUser user) {
        RunFilter filter = new RunFilter(scenarioId, status, verdict, from, to);
        return RunMasking.mask(runService.list(filter, page, size), user.role());
    }

    @GetMapping("/{id}")
    @Operation(
            operationId = "getRun",
            summary = "Get a run",
            description = "Every parameter of the run and its segments: which worker runs which part, and how far it is. "
                    + "The summary (US-10) covers the steady seconds; it is final (`done`) once the run has ended. "
                    + "The verdict (US-13) compares the run with its scenario's baseline by the threshold rules: `PENDING` "
                    + "while the run goes and for about a second after its end, then `PASS`, `FAIL`, `NO_BASELINE` or "
                    + "`ERROR` (a run that did not COMPLETE, or could not be compared), with one result per rule. It is "
                    + "computed once and never changes. "
                    + "For a VIEWER, logins are masked (`d***`) and the target URL loses user-info, query and fragment. "
                    + "Live updates of the same data: `GET /api/v1/runs/{id}/stream`.")
    @ApiResponse(
            responseCode = "200",
            description = "The run",
            content = @Content(
                    schema = @Schema(implementation = RunDetails.class),
                    examples = {
                        @ExampleObject(name = "running (verdict PENDING)", value = DETAILS_EXAMPLE),
                        @ExampleObject(name = "verdict FAIL", value = FAIL_EXAMPLE),
                        @ExampleObject(name = "verdict PASS", value = PASS_EXAMPLE),
                        @ExampleObject(name = "verdict WARN", value = WARN_EXAMPLE),
                        @ExampleObject(name = "verdict NO_BASELINE", value = NO_BASELINE_EXAMPLE),
                        @ExampleObject(name = "verdict ERROR", value = ERROR_EXAMPLE)
                    }))
    @ApiResponse(
            responseCode = "404",
            description = "No such run",
            content = @Content(
                    mediaType = "application/problem+json",
                    schema = @Schema(implementation = ProblemDetail.class),
                    examples = @ExampleObject(value = RUN_NOT_FOUND_EXAMPLE)))
    RunDetails get(
            @Parameter(description = "Run id", example = "481") @PathVariable long id,
            @AuthenticationPrincipal AuthenticatedUser user) {
        return RunMasking.mask(runService.get(id), user.role());
    }

    @GetMapping("/{id}/metrics")
    @Operation(
            operationId = "getRunMetrics",
            summary = "Get a run's cluster seconds",
            description = "Every UTC second of the run for the whole cluster, oldest first: the workers' t-digests merged "
                    + "(US-10), never their percentiles averaged. A second appears as soon as every worker has reported it, "
                    + "or 1 s after the first worker's report (a late worker's second is merged in later). Every role "
                    + "may read it. Live: the `second` events of `GET /api/v1/runs/{id}/stream`.")
    @ApiResponse(
            responseCode = "200",
            description = "The seconds; empty while none is written",
            content = @Content(
                    array = @io.swagger.v3.oas.annotations.media.ArraySchema(schema = @Schema(implementation = RunResults.Second.class)),
                    examples = @ExampleObject(value = SECONDS_EXAMPLE)))
    @ApiResponse(
            responseCode = "404",
            description = "No such run",
            content = @Content(
                    mediaType = "application/problem+json",
                    schema = @Schema(implementation = ProblemDetail.class),
                    examples = @ExampleObject(value = RUN_NOT_FOUND_EXAMPLE)))
    List<RunResults.Second> seconds(@Parameter(description = "Run id", example = "481") @PathVariable long id) {
        return runService.seconds(id);
    }
}
