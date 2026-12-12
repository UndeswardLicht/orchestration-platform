package dev.ltp.control.live;

import dev.ltp.control.auth.AuthenticatedUser;
import dev.ltp.control.regression.Verdict;
import dev.ltp.control.run.RunDetails;
import dev.ltp.control.run.RunMasking;
import dev.ltp.control.run.RunService;
import dev.ltp.control.run.RunStatus;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.ExampleObject;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.tags.Tag;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.springframework.http.MediaType;
import org.springframework.http.ProblemDetail;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

/**
 * Live data over server-sent events (US-09): a run's stream and the platform overview, plus the overview's
 * current state. Every signed-in role may read; the session cookie authenticates, so the browser's native
 * {@code EventSource} works. A VIEWER gets logins masked and target URLs without user-info, query or
 * fragment ({@link RunMasking}).
 */
@RestController
@RequestMapping("/api/v1")
@Tag(name = "Live", description = "Live run metrics and the platform overview over server-sent events")
class LiveController {

    private static final String RUN_STREAM_EXAMPLE = """
            retry: 2000
            event: status
            data: {"run": {"id": 481, "status": "RUNNING", "startedBy": "dana", "...": "..."}, "segments": [...], "summary": {...}}

            id: 1764496815
            event: second
            data: {"metrics": {"second": "2026-11-30T10:00:15Z", "workers": 4, "requests": 401, "failed": 1, "vus": 400, "p50": 38.0, "p95": 76.9, "p99": 290.4, "mean": 46.8}, "segments": [{"index": 0, "requests": 101, "failed": 0}, {"index": 1, "requests": 99, "failed": 1}, {"index": 2, "requests": 100, "failed": 0}, {"index": 3, "requests": 101, "failed": 0}], "workerReportedAt": "2026-11-30T10:00:16.310Z", "closedAt": "2026-11-30T10:00:16.912Z", "emittedAt": "2026-11-30T10:00:16.925Z", "last10s": {"seconds": 10, "requests": 3990, "failed": 7, "rps": 399.0, "errorRate": 0.0018, "p95": 77.2}}

            event: second-updated
            data: {"metrics": {"second": "2026-11-30T10:00:14Z", "workers": 4, "...": "..."}, "...": "..."}

            :ping

            event: summary
            data: {"run": {"id": 481, "status": "COMPLETED", "verdict": "PASS", "...": "..."}, "segments": [...], "summary": {"p95": 77.4, "done": true, "...": "..."}, "verdict": {"verdict": "PASS", "rules": [...], "...": "..."}}
            """;

    private static final String OVERVIEW_EXAMPLE = """
            {"at": "2026-11-30T10:00:20.104Z", "upTo": "2026-11-30T10:00:17Z",
             "workers": {"online": 1, "busy": 4, "lost": 0, "offline": 2},
             "runs": [{"id": 481, "scenarioName": "Checkout API", "status": "RUNNING", "workers": 4, "startedBy": "dana",
                       "target": "http://demo-target:8090", "startedAt": "2026-11-30T10:00:03Z", "durationSec": 120,
                       "lastSecond": "2026-11-30T10:00:17Z", "requests": 398, "errorRate": 0.0025, "p95": 77.4}],
             "last10s": {"seconds": 10, "requests": 3981, "failed": 8, "rps": 398.1, "errorRate": 0.002, "p95": 77.9},
             "last60s": {"seconds": 60, "requests": 5570, "failed": 11, "rps": 92.8, "errorRate": 0.002, "p95": 78.3},
             "eventsPerSecond": 6.4,
             "history": [{"second": "2026-11-30T10:00:16Z", "requests": 401, "failed": 1, "p95": 76.9},
                         {"second": "2026-11-30T10:00:17Z", "requests": 398, "failed": 0, "p95": 78.1}]}""";

    private static final String OVERVIEW_STREAM_EXAMPLE = """
            retry: 2000
            event: overview
            data: {"at": "2026-11-30T10:00:20.104Z", "upTo": "2026-11-30T10:00:17Z", "workers": {"online": 1, "busy": 4, "lost": 0, "offline": 2}, "runs": [...], "last10s": {"seconds": 10, "requests": 3981, "failed": 8, "rps": 398.1, "errorRate": 0.002, "p95": 77.9}, "last60s": {...}, "eventsPerSecond": 6.4, "history": [...]}

            :ping
            """;

    private static final String NOT_FOUND_EXAMPLE = """
            {"type": "about:blank", "title": "Not Found", "status": 404,
             "detail": "No run with id 481", "instance": "/api/v1/runs/481/stream",
             "correlationId": "4f6c1b2e-0d1a-4c9e-9a51-2f0e3c7d8b61"}""";

    private static final String UNAVAILABLE_EXAMPLE = """
            {"type": "about:blank", "title": "Service Unavailable", "status": 503,
             "detail": "Too many live streams are open (at most 1000). Reload the page later; until then it shows the values as they were read.",
             "instance": "/api/v1/runs/481/stream", "correlationId": "4f6c1b2e-0d1a-4c9e-9a51-2f0e3c7d8b61"}""";

    private final LiveHub hub;
    private final LiveProcessor processor;
    private final LiveQueries queries;
    private final RunService runService;

    LiveController(LiveHub hub, LiveProcessor processor, LiveQueries queries, RunService runService) {
        this.hub = hub;
        this.processor = processor;
        this.queries = queries;
        this.runService = runService;
    }

    @GetMapping(value = "/runs/{id}/stream", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    @Operation(
            operationId = "streamRun",
            summary = "Stream a run live",
            description = """
                    Server-sent events of one run (US-09). On connect: a `status` event with the run as `GET /api/v1/runs/{id}` \
                    shows it, then every cluster second stored so far (or only those after `Last-Event-ID`). Then, as they \
                    happen: `second` (a new cluster second, `id` = its epoch second, with the run's rolling 10-second \
                    window), `second-updated` (a second merged again after a late worker row), `status` (the run, a \
                    segment or a worker changed: QUEUED → RUNNING, cancel, reassignment; and at most every 5 s while \
                    seconds arrive, with the summary so far; after the end, with the verdict once it is stored) and finally \
                    `summary` (the run ended, its summary is stored and its verdict (US-13) is no longer `PENDING`), after \
                    which the \
                    server ends the stream. A second is pushed about 1 s after the first worker's report of it, at most \
                    about 1.25 s (NFR-01: 2 s). A comment line `:ping` every 15 s keeps proxies from closing the stream; \
                    it is closed after 30 min and the browser reconnects with `Last-Event-ID`.""")
    @ApiResponse(
            responseCode = "200",
            description = "The event stream",
            content = @Content(
                    mediaType = MediaType.TEXT_EVENT_STREAM_VALUE,
                    schema = @Schema(implementation = LiveSecond.class, description = "Data of a `second` event; `status` "
                            + "and `summary` carry a RunDetails"),
                    examples = @ExampleObject(value = RUN_STREAM_EXAMPLE)))
    @ApiResponse(
            responseCode = "404",
            description = "No such run",
            content = @Content(
                    mediaType = "application/problem+json",
                    schema = @Schema(implementation = ProblemDetail.class),
                    examples = @ExampleObject(value = NOT_FOUND_EXAMPLE)))
    @ApiResponse(
            responseCode = "503",
            description = "Too many open streams on this instance",
            content = @Content(
                    mediaType = "application/problem+json",
                    schema = @Schema(implementation = ProblemDetail.class),
                    examples = @ExampleObject(value = UNAVAILABLE_EXAMPLE)))
    SseEmitter runStream(
            @Parameter(description = "Run id", example = "481") @PathVariable long id,
            @Parameter(description = "Sent by the browser on reconnect: the epoch second of the last `second` it got",
                            example = "1764496815")
                    @RequestHeader(value = "Last-Event-ID", required = false)
                    String lastEventId,
            @AuthenticationPrincipal AuthenticatedUser user) {
        // Registered before reading, so nothing that changes after the read is missed; a duplicate second is
        // harmless (the browser keeps one value per second)
        Subscriber subscriber = hub.openRun(id, user.role());
        try {
            RunDetails details = runService.get(id);
            subscriber.sendNow(new LiveEvent("status", null, role -> RunMasking.mask(details, role)));
            List<LiveQueries.SecondRow> missed = queries.secondsAfter(id, after(lastEventId));
            if (!missed.isEmpty()) {
                long from = missed.getFirst().metrics().second().getEpochSecond();
                long to = missed.getLast().metrics().second().getEpochSecond();
                Map<Long, List<LiveSecond.SegmentShare>> shares = queries.shares(id, from, to);
                Instant now = Instant.now();
                for (LiveQueries.SecondRow row : missed) {
                    long second = row.metrics().second().getEpochSecond();
                    subscriber.sendNow(LiveEvent.of("second", Long.toString(second), new LiveSecond(
                            row.metrics(), shares.getOrDefault(second, List.of()), row.firstReport(), row.closedAt(), now,
                            processor.runWindow(id, second))));
                }
            }
            if (finished(details)) {
                subscriber.sendNow(new LiveEvent("summary", null, role -> RunMasking.mask(details, role)));
                subscriber.emitter().complete();
            } else {
                subscriber.start();
            }
            return subscriber.emitter();
        } catch (IOException e) {
            hub.remove(id, subscriber);
            throw new UncheckedIOException(e);
        } catch (RuntimeException e) {
            hub.remove(id, subscriber);
            throw e;
        }
    }

    @GetMapping("/live/overview")
    @Operation(
            operationId = "getLiveOverview",
            summary = "Get the live overview",
            description = """
                    The current state of the whole platform: workers by status, the active runs with their newest second, \
                    and rolling windows over the last 10 and 60 seconds of all runs (requests/s, error rate, p95 from the \
                    merged t-digests). The same object the overview stream pushes.""")
    @ApiResponse(
            responseCode = "200",
            description = "The overview",
            content = @Content(
                    schema = @Schema(implementation = OverviewSnapshot.class),
                    examples = @ExampleObject(value = OVERVIEW_EXAMPLE)))
    OverviewSnapshot overview(@AuthenticationPrincipal AuthenticatedUser user) {
        return processor.snapshot().forRole(user.role());
    }

    @GetMapping(value = "/live/overview/stream", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    @Operation(
            operationId = "streamLiveOverview",
            summary = "Stream the live overview",
            description = """
                    Server-sent `overview` events with the object of `GET /api/v1/live/overview`: one on connect, then when \
                    something changes (at most every 0.5 s), and once a second while the windows still hold data, as they \
                    slide with time. Nothing is sent while nothing changes, except `:ping` every 15 s.""")
    @ApiResponse(
            responseCode = "200",
            description = "The event stream",
            content = @Content(
                    mediaType = MediaType.TEXT_EVENT_STREAM_VALUE,
                    schema = @Schema(implementation = OverviewSnapshot.class),
                    examples = @ExampleObject(value = OVERVIEW_STREAM_EXAMPLE)))
    @ApiResponse(
            responseCode = "503",
            description = "Too many open streams on this instance",
            content = @Content(
                    mediaType = "application/problem+json",
                    schema = @Schema(implementation = ProblemDetail.class),
                    examples = @ExampleObject(value = UNAVAILABLE_EXAMPLE)))
    SseEmitter overviewStream(@AuthenticationPrincipal AuthenticatedUser user) {
        Subscriber subscriber = hub.openOverview(user.role());
        try {
            OverviewSnapshot snapshot = processor.snapshot();
            subscriber.sendNow(new LiveEvent("overview", null, snapshot::forRole));
            subscriber.start();
            return subscriber.emitter();
        } catch (IOException e) {
            hub.removeOverview(subscriber);
            throw new UncheckedIOException(e);
        }
    }

    /** The run has ended, its summary is final and its verdict stored (US-13): nothing will follow. */
    private static boolean finished(RunDetails details) {
        RunStatus status = details.run().status();
        boolean ended = status != RunStatus.QUEUED && status != RunStatus.RUNNING && status != RunStatus.CANCELLING;
        return ended && details.summary() != null && details.summary().done() && details.run().verdict() != Verdict.PENDING;
    }

    /** The epoch second from {@code Last-Event-ID}; 0 (everything) if missing or not a number. */
    static long after(String lastEventId) {
        if (lastEventId == null || lastEventId.isBlank()) {
            return 0;
        }
        try {
            return Math.max(0, Long.parseLong(lastEventId.strip()));
        } catch (NumberFormatException e) {
            return 0;
        }
    }
}
