# API architecture

Who talks to the API, through what, and what happens inside when a client calls it. The deeper backend
design (layers, SOLID, transactions) is in [backend/architecture.md](../backend/architecture.md); the
containers and networks in [containerization/architecture.md](../containerization/architecture.md).

## System context

```mermaid
flowchart LR
    user(["Person<br/>web browser"])
    ci(["Script / CI job<br/>curl, PowerShell, k6 pipeline"])
    subgraph ltp["LTP stack (Docker Compose)"]
        caddy["Caddy<br/>HTTPS, static web app"]
        control["Control Service<br/>REST API /api/v1, SSE,<br/>scheduler, aggregator"]
        pg[("PostgreSQL")]
        worker["Worker × N"]
        k6["k6 containers"]
    end
    target["System under test<br/>(verified target)"]

    user -->|"HTTPS: web app + /api/v1<br/>session cookie + CSRF"| caddy
    ci -->|"HTTPS: /api/v1<br/>session cookie + CSRF"| caddy
    caddy -->|"/api/*, /v3/api-docs*, /swagger-ui*"| control
    control --> pg
    worker -->|"HTTP /internal/v1<br/>Bearer worker secret"| control
    worker -->|"Docker API (filtering proxy)"| k6
    k6 -->|"HTTP load"| target
    control -.->|"DNS TXT or HTTPS file:<br/>ownership check"| target
```

| Element | Role in the API |
|---|---|
| **Caddy** | The only public entry: TLS, compression, the web app; passes `/api/*`, the OpenAPI document, Swagger UI and the health check to the Control Service. `/internal/*` answers 404 from outside |
| **Control Service** | Serves the whole API: the public `/api/v1` for people and scripts and the internal `/internal/v1` for workers. One instance |
| **PostgreSQL** | Stores everything the API returns; `LISTEN/NOTIFY` carries changes to the live streams |
| **Workers** | Clients of `/internal/v1` only: they never accept connections, they pull their work |
| **k6 containers** | Generate the load; they do not call the API |
| **System under test** | Never calls LTP; LTP checks its ownership before it may be loaded |

## Request flows

### Sign-in and a change

```mermaid
sequenceDiagram
    autonumber
    participant C as Client
    participant P as Caddy
    participant F as Security filters
    participant H as Controller
    participant S as Service
    participant D as PostgreSQL
    C->>P: GET /api/v1/auth/csrf
    P->>F: (proxied)
    F-->>C: 204 + XSRF-TOKEN cookie
    C->>P: POST /api/v1/auth/login + X-XSRF-TOKEN
    P->>F: (proxied)
    F->>F: CorrelationIdFilter (X-Correlation-Id), CSRF check
    F->>H: AuthController.login
    H->>D: user by login, bcrypt check
    alt wrong credentials
        H->>D: audit auth.sign_in_failed
        H-->>C: 401 problem+json
    else
        H-->>C: 200 {id, login, role} + LTP_SESSION cookie
    end
    C->>P: POST /api/v1/scenarios (cookie + X-XSRF-TOKEN)
    P->>F: (proxied)
    F->>F: session → user and role, CSRF check, role ≥ DEVELOPER
    F->>H: ScenarioController.create (@Valid body)
    H->>S: ScenarioService.create
    S->>D: insert scenario + version 1 (one transaction)
    S-->>H: ScenarioDetails
    H-->>C: 201 + Location
    Note over F,H: Any refusal on the way (401, 403, 400, 404, 409) becomes<br/>an RFC 9457 body in ApiExceptionHandler
```

### A distributed run, from start to live results

```mermaid
sequenceDiagram
    autonumber
    participant C as Client
    participant A as Control Service
    participant D as PostgreSQL
    participant W as Worker (× N)
    participant K as k6 container
    C->>A: POST /api/v1/runs {scenarioId, targetUrl, workers, profile}
    A->>D: target verified? within limits? N free workers?
    A->>D: run QUEUED + N segments (one transaction), audit run.started
    A-->>C: 202 {runId, status: QUEUED} + Location
    C->>A: GET /api/v1/runs/{id}/stream
    A-->>C: event status (QUEUED)
    loop every 2 s
        W->>A: POST /internal/v1/workers/{id}/heartbeat
        A-->>W: commands: ASSIGN segment i of N
    end
    W->>A: GET /internal/v1/scenario-versions/{id}/script
    W->>K: start k6 with its execution segment and BASE_URL
    K->>K: load the target
    loop every second
        W->>A: POST /internal/v1/segments/{segmentId}/metrics (t-digest per second)
        A->>D: store, merge the digests of all workers (never average percentiles)
        D-->>A: NOTIFY
        A-->>C: event second {requests, p95, …}
    end
    W->>A: POST /internal/v1/segments/{segmentId}/finish
    A->>D: run COMPLETED, summary from the merged digests
    A-->>C: event summary, stream ends
    C->>A: GET /api/v1/runs/{id}
    A-->>C: 200 run + segments + summary
```

`POST /api/v1/runs/{id}/cancel` puts a `CANCEL` command into the next heartbeat answers; a worker that
stops sending heartbeats for 15 s loses its segment to a free worker (`run.reassigned`).

## Resources

| Resource | Paths | What it is | Changed by |
|---|---|---|---|
| Session | `/api/v1/auth/*` | A signed-in user and the CSRF token | Anyone (sign-in) |
| User | `/api/v1/users` | An account with one role | ADMIN |
| Scenario | `/api/v1/scenarios` | A named k6 script | DEVELOPER |
| Scenario version | `/api/v1/scenarios/{id}/versions` | One immutable script of a scenario; runs point to it | DEVELOPER (new versions only) |
| Target | `/api/v1/targets` | A host whose owner proved control of it | DEVELOPER (own), ADMIN |
| Run | `/api/v1/runs` | One distributed load test: profile, workers, status, summary | DEVELOPER (start, cancel) |
| Run metrics | `/api/v1/runs/{id}/metrics`, `/stream` | Cluster-wide values per second | Workers (internal) |
| Live overview | `/api/v1/live/overview` | All active runs and workers, now | — (read only) |
| Worker | `/api/v1/workers` | A load generator and its state | Workers (internal) |
| Run limits | `/api/v1/settings/limits` | Maximum duration and rate, k6 container resources | ADMIN |
| Audit entry | `/api/v1/admin/audit` | Who did what, when, from where | The platform (read: ADMIN) |
| Segment | `/internal/v1/segments` | One worker's share of a run | Workers |

```mermaid
erDiagram
    SCENARIO ||--|{ SCENARIO_VERSION : "has (immutable)"
    SCENARIO_VERSION ||--o{ RUN : "is run by"
    TARGET ||--o{ RUN : "is loaded by"
    RUN ||--|{ SEGMENT : "is split into"
    WORKER ||--o{ SEGMENT : "runs"
    RUN ||--o{ CLUSTER_SECOND : "has"
    USER ||--o{ RUN : "starts"
    USER ||--o{ TARGET : "adds"
```

## Modules behind the API

| Tag in the reference | Package (`control-service/…/control/`) | Controller | Main service |
|---|---|---|---|
| [Authentication](reference/authentication.md), [Users](reference/users.md) | `auth` | `AuthController`, `UserController` | `UserService` |
| [Scenarios](reference/scenarios.md) | `scenario` | `ScenarioController` | `ScenarioService` |
| [Targets](reference/targets.md) | `target` | `TargetController` | `TargetService` (+ `HttpFileCheck`, `DnsTxtCheck`) |
| [Runs](reference/runs.md) | `run` | `RunController` | `RunService`, `RunCoordinator` |
| [Live](reference/live.md) | `live` | `LiveController` | `LiveHub`, `LiveProcessor` |
| [Workers](reference/workers.md) | `worker` | `WorkerController` | `WorkerService` |
| [Settings](reference/settings.md) | `admin` | `LimitsController` | `LimitsService` |
| [Audit log](reference/audit-log.md) | `audit` | `AuditController` | `Audit` |
| [Worker protocol](reference/worker-protocol-internal.md) | `worker`, `run`, `metrics` | `WorkerProtocolController`, `SegmentProtocolController`, `MetricsProtocolController` | `WorkerService`, `RunCoordinator`, `MetricsService` |
| (every operation) | `config` | — | `SecurityConfig`, `ApiExceptionHandler`, `CorrelationIdFilter`, `OpenApiConfig`, `StandardResponses` |

The worker protocol's data types live in the shared [`common`](../common) module (`WorkerProtocol`), so
the Control Service and the workers compile against the same contract.

## Contract between the Control Service and the workers

The Worker protocol (`/internal/v1`, [reference](reference/worker-protocol-internal.md)) is the only
interface between the two services. Its data types are Java records in `common`
(`dev.ltp.common.protocol.WorkerProtocol`) that both sides compile against, and the same records generate
its part of the OpenAPI document, so code and contract cannot disagree.

| Rule | Contract |
|---|---|
| Direction | Workers always call; the Control Service never connects to a worker. Commands travel in heartbeat answers |
| Identity | `X-Registration-Token` (shared) → `workerId` + a secret per worker → `Authorization: Bearer`. Registering again gives a new secret and voids the old one; any 401 means "register again" |
| Liveness | Heartbeat every 2 s; none for more than 15 s → the worker is `LOST` and its running segment goes to a free worker (`run.reassigned`). `deregister` on shutdown shows it `OFFLINE` at once |
| Commands | `ASSIGN` (run segment *i* of *N*: execution segment, profile, script reference, `BASE_URL`, limits) is repeated until the worker reports the segment as `activeSegment`; `CANCEL` stops a segment that no longer runs. |
| Script | `GET /scenario-versions/{id}/script` only for a worker holding a segment of a run of that version |
| Metrics | About once per second: whole UTC seconds from k6's timestamps, with a t-digest of the response times per second. Resending is safe (a stored second is kept); accepted up to 60 s after the segment ended; counts as a heartbeat |
| End | `finish` once with k6's exit code; a repeat is ignored. A failing code fails the run with a reason naming the worker |
| Egress | `ASSIGN` names the run's verified host (`allowedHost`). The worker reads the `url` of every request k6 reports; on the first other host it stops k6 and names that host in `finish` (`foreignHost`). The run fails and the audit log records `egress.violation`. Detective, not preventive: up to about a second of requests reaches the other host first |
| Clock | Every time-out uses the Control Service's clock; worker clocks only label seconds |
| Versioning | Both services are built from one commit and released together, so the protocol changes without a transition period; it follows the same compatibility rules otherwise ([versioning](guides/versioning.md)) |
