# Logging and request tracing

## Format

In containers the three Java services write **one JSON object per line** on stdout in Elastic Common
Schema (ECS, Spring Boot's built-in structured logging, `LOGGING_STRUCTURED_FORMAT_CONSOLE=ecs`). Any log
store reads it without parsing rules: Loki, Elasticsearch/Kibana, Azure Monitor, or `jq` on the server.
From the IDE, in tests and with `docker-compose.dev.yml` the same events are readable text.

A real line from the worker (test stack, 7 Dec 2026):

```json
{"@timestamp":"2026-12-07T22:09:54.097519033Z",
 "log":{"level":"INFO","logger":"dev.ltp.worker.runner.SegmentExecutor"},
 "process":{"pid":1,"thread":{"name":"worker-agent"}},
 "service":{"name":"worker-service","version":"dev","environment":"test"},
 "message":"Assigned run 1 segment 2 (1/2:1, attempt 1)",
 "correlationId":"db069661-fb79-4e4d-96f0-914af2915b33","workerId":"2","runId":"1","segmentId":"2",
 "ecs":{"version":"8.11"}}
```

| Field | Source |
|---|---|
| `@timestamp`, `log.level`, `log.logger`, `process.thread.name`, `message`, `error.*` (stack trace) | Spring Boot ECS format |
| `service.name` | `spring.application.name`: `control-service`, `worker-service`, `demo-target` |
| `service.version` | `LTP_VERSION`: the image tag (`sha-<commit>` or `v1.2.3`) |
| `service.environment` | `LTP_ENVIRONMENT`: `local`, `test` (pipeline), `production` |
| `correlationId` | The request or unit of work the line belongs to (below) |
| `runId`, `segmentId`, `workerId` | The run, segment or worker the line is about, where known |

The same text format in a terminal shows the correlation ID in brackets:
`… INFO 1 --- [control-service] [nio-8080-exec-3] [it-log-line-7] dev.ltp.control.audit.Audit : action=…`

Production keeps at most 5 × 10 MB of logs per container (Docker `json-file` rotation in
`docker-compose.prod.yml`).

## What is logged

| Event | Level | Service |
|---|---|---|
| Start, database migration, first admin created | INFO | control |
| Every audited action (sign-in failure, user created or changed, limits changed, run refused, target verified, token created or revoked, baseline set, …) as `action=… user=…` (or `login=…`, `by=system`) plus details; through an API token the details carry the token's prefix (`token=ltp_…`, 12 characters) | INFO | control |
| Run state changes: QUEUED → RUNNING → COMPLETED / FAILED / CANCELLED, with the reason | INFO / WARN | control |
| Segment started, finished, lost, reissued to another worker | INFO / WARN | control |
| Worker registered, back, stopped, lost (no heartbeat) | INFO / WARN | control |
| Run summary at the end (p95, p99, requests/s, error rate) | INFO | control |
| Registration and heartbeat problems, retries | WARN / ERROR | worker |
| Segment assigned, k6 container started, k6 exit code, k6 stopped for overrunning | INFO / WARN | worker |
| Metrics delivered / dropped per segment, delivery retries | INFO / WARN / ERROR | worker |
| Leftover k6 containers removed | WARN | worker |
| Latency factor / error rate changed | INFO | demo-target |
| Any unexpected exception, with stack trace, method and path | ERROR | control (catch-all handler, [error handling](error-handling.md)), worker (agent loop) |

**Never logged:** passwords, the worker registration token, worker secrets, API tokens (only their 12-character prefix), session IDs, request bodies.
Sign-in failures log the login that was tried, not the password.

Levels: `INFO` by default; `LOGGING_LEVEL_DEV_LTP=DEBUG` (or any Spring logger) for more detail without a
rebuild ([environments](../containerization/environments.md#debug-mode-in-short)).

## Correlation IDs

One ID ties together everything one request causes, in every service it reaches
([`Correlation`](../common/src/main/java/dev/ltp/common/logging/Correlation.java)).

```mermaid
sequenceDiagram
    autonumber
    participant B as Browser / CI
    participant C as Control Service
    participant W as Worker
    B->>C: POST /api/v1/runs  (X-Correlation-Id: ci-42, optional)
    Note over C: CorrelationIdFilter: ci-42 (or a new UUID)<br/>log lines of the request: correlationId=ci-42
    C-->>B: 202 + X-Correlation-Id: ci-42 (errors: also in the body)
    W->>C: heartbeat  (X-Correlation-Id: h-7, new per step)
    Note over C: logged as h-7, workerId=2
    C-->>W: ASSIGN run 1 segment 2
    Note over W: segment thread keeps h-7<br/>+ runId=1, segmentId=2, workerId=2
    W->>C: GET script · POST metrics · POST finish  (X-Correlation-Id: h-7)
    Note over C: "Run 1 segment … FINISHED", "Run 1 COMPLETED"<br/>logged as h-7, segmentId=2
```

**Control Service**

- [`CorrelationIdFilter`](../control-service/src/main/java/dev/ltp/control/config/CorrelationIdFilter.java)
  runs before every other filter. It takes the caller's `X-Correlation-Id` if it is safe (1–64 characters of
  `A–Z a–z 0–9 . _ -`; anything else could forge log lines and is replaced), otherwise makes a UUID. The ID
  is in the logging context (MDC) while the request runs, and goes back in the `X-Correlation-Id` response
  header of **every** answer, including `401`/`403` from Spring Security and `500`s.
- Every error body repeats it as `correlationId`, so a user or a CI log can quote it.
- [`LogContextInterceptor`](../control-service/src/main/java/dev/ltp/control/config/LogContextInterceptor.java)
  adds `runId` (`/api/v1/runs/{id}/…`), `segmentId` (`/internal/v1/segments/{segmentId}/…`) and `workerId`
  (`/internal/v1/workers/{id}/…`); only numeric IDs are taken from the path.
- Scheduled checks (`RunWatchdog`, `ClusterAggregator`, `VerdictWatch`) log with the `runId` of the run they are
  working on.
- Each verdict (US-13) is one line with the time since the last worker report, which is KPI-4 (at most 5 s):
  `Run 42 verdict FAIL: 1 of 2 rule(s) kept, against baseline 7; 812 ms after the last worker report (KPI-4)`,
  followed by one line per broken rule with its baseline, actual value and limit. The same time is stored as
  `verdicts.computed_at − verdicts.last_report_at`.

**Worker**

- Each step of the agent (registration, one heartbeat, deregistration) is a unit of work with a new ID;
  [`CorrelationIdInterceptor`](../worker-service/src/main/java/dev/ltp/worker/config/CorrelationIdInterceptor.java)
  sends it with every call to the Control Service.
- A segment keeps the ID of the heartbeat that assigned it: its own thread, the metrics thread and the
  cancel thread inherit the logging context (`Correlation.inheriting`), so the script download, every
  metrics batch and the end report carry that ID, and the worker's lines about the segment have `runId`,
  `segmentId` and `workerId`.

So a segment can be followed through both services with one search: by `correlationId`, or by
`segmentId` / `runId`. Checked on a running stack (7 Dec 2026): the worker's lines "Assigned run 1 segment
2", "Started k6 container", "k6 … exited with code 0", "metrics of 11 second(s) sent" and the Control
Service's "Run 1 segment 1 FINISHED" and "Run 1 COMPLETED" all carry the same `correlationId`.

## Finding things

On a server (`F="-f deploy/docker-compose.yml -f deploy/docker-compose.prod.yml"`):

```sh
# Everything about one request or segment, in both services
docker compose $F logs --no-log-prefix control worker | grep '"correlationId":"db069661-fb79-4e4d-96f0-914af2915b33"'
# One run, readable
docker compose $F logs --no-log-prefix control worker | grep '"runId":"42"' | jq -r '[."@timestamp", .service.name, .log.level, .message] | @tsv'
# Errors of the last hour
docker compose $F logs --since 1h --no-log-prefix control | jq -c 'select(.log.level == "ERROR")'
```

## Tests

| What | Test |
|---|---|
| ID accepted / replaced, scopes, inheriting by other threads | `CorrelationTest` (common) |
| Header on every answer, caller's ID kept, unsafe ID replaced, ID in Security / API / MVC error bodies, ID in the request's log lines | `CorrelationIdTests` (control) |
| Which path variables become `runId` / `segmentId` / `workerId` | `LogContextInterceptorTest` (control) |
| A segment's script download and end report carry the ID of the heartbeat that assigned it, a new step gets a new ID; run, segment and worker in the log context | `SegmentCorrelationTest` (worker) |
| `X-Correlation-Id` through Caddy on the deployed stack | Postman folder 1 ([testing/api](../testing/api/README.md)), [`public-check.sh`](../deploy/smoke/public-check.sh) |
