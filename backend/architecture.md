# Backend architecture

## Services

LTP's backend is three Spring Boot 4 applications (Java 25) and one shared library, built by one Maven
reactor ([`pom.xml`](../pom.xml)). Each application has its own Docker image and is started, scaled and
replaced on its own ([containers](../containerization/containers.md)).

| Module | Kind | Single task | Talks to |
|---|---|---|---|
| [`control-service`](../control-service) | Service, 1 instance | The platform's brain: REST API for the UI and CI, sign-in and roles, scenarios, targets, run scheduling, metrics aggregation, live view (SSE), audit log | PostgreSQL (JPA + JDBC); answers workers and browsers |
| [`worker-service`](../worker-service) | Service, N instances (one per load host) | Runs the k6 segments it is assigned, in resource-limited Docker containers, and reports their metrics | Control Service (HTTP, it always calls), Docker API (through a filtering proxy) |
| [`demo-target`](../demo-target) | Service, optional | The system under test for demos and experiments: endpoints with tunable latency and error rate | Nothing; called by k6 |
| [`common`](../common) | Library | The worker protocol (DTOs), t-digest encoding, execution-segment maths, correlation IDs | Used by control and worker |

```mermaid
flowchart LR
    browser(["Browser · CI job"]) -->|"HTTPS /api/v1 (session or token)"| caddy["Caddy<br/>TLS, static UI"]
    caddy --> control
    subgraph control["control-service"]
        direction TB
        api["Controllers<br/>(presentation)"] --> svc["Services<br/>(business logic)"] --> repo["Repositories / JDBC<br/>(data access)"]
    end
    repo --> pg[("PostgreSQL<br/>Flyway schema")]
    pg -. "LISTEN/NOTIFY<br/>(live view)" .-> svc
    worker["worker-service × N"] -->|"pull protocol /internal/v1<br/>register · heartbeat · script · metrics · finish"| control
    worker -->|"Docker API (proxy)"| k6["k6 containers"] -->|"load"| target["demo-target /<br/>verified target"]
```

**Communication.** Workers never accept connections: they *pull* their work. A heartbeat every 2 s
returns commands (`ASSIGN`, `CANCEL`); metrics arrive in per-second batches; the end of a segment is
reported once. Inside the Control Service, state changes reach the live view through PostgreSQL
`LISTEN/NOTIFY` after the transaction commits ([analytics](../analytics/README.md)), so request threads
never wait for SSE clients. The protocol is in
[`WorkerProtocol`](../common/src/main/java/dev/ltp/common/protocol/WorkerProtocol.java) and ADR-0007.

## Layers inside the Control Service

The code is organized **by feature** (one package per domain area), and **by layer inside each
feature**. A class's role is in its name, and dependencies only go down:

| Layer | Naming | Does | Never does |
|---|---|---|---|
| Presentation | `*Controller` | HTTP mapping, request validation (`@Valid`, Bean Validation), role checks (`@PreAuthorize`), OpenAPI documentation, mapping to response records | Business rules, SQL, transactions |
| Business logic | `*Service`, `RunCoordinator`, `ClusterAggregator`, `TargetService`, … | Use cases, rules, state machines, transactions (`@Transactional`, `TransactionTemplate`), audit entries | HTTP types (`HttpServletRequest`, `ResponseEntity`) |
| Data access | `*Repository` (Spring Data JPA), `*Queries` / `JdbcClient` inside services for set-based SQL | Reading and writing rows | Business decisions |
| Domain | Entities (`Run`, `Scenario`, …) and records (`RunSummary`, `LoadProfile`, …) | State and invariants of one object | I/O |
| Cross-cutting | `config` package | Security, error bodies, OpenAPI, correlation IDs, MVC set-up | Feature logic |

| Package | Presentation | Business logic | Data access |
|---|---|---|---|
| `auth` | `AuthController`, `UserController` | `UserService`, `AdminSeeder`, `DatabaseUserDetailsService` | `UserRepository` |
| `token` | `TokenController`, `ApiTokenAuthenticationFilter` | `TokenService`, `TokenValue` | `ApiTokenRepository` |
| `scenario` | `ScenarioController` | `ScenarioService` | `ScenarioRepository`, `ScenarioVersionRepository` |
| `target` | `TargetController` | `TargetService`, `HttpFileCheck`, `DnsTxtCheck` | `TargetRepository` |
| `run` | `RunController`, `SegmentProtocolController` | `RunService`, `RunCoordinator`, `RunWatchdog`, `RunTransitions` | `RunRepository`, `RunSegmentRepository`, `SegmentAttemptRepository` |
| `baseline` | `BaselineController` | `BaselineService`, `BaselineView` | JDBC (one table, reads joined with runs and summaries) |
| `regression` | `RuleController` | `RuleService`, `Rule` (pure: limit and check of one rule), `RuleView`; `VerdictWatch` (every 0.5 s), `VerdictService`, `RegressionDetector` (pure: the verdict of one run), `VerdictView` | JDBC (rules; insert-only verdicts and rule results) |
| `worker` | `WorkerController`, `WorkerProtocolController` | `WorkerService`, `HeartbeatMonitor` | `WorkerRepository` |
| `metrics` | `MetricsProtocolController` | `MetricsService`, `ClusterService`, `ClusterAggregator` | JDBC (bulk inserts, merges) |
| `live` | `LiveController` | `LiveHub`, `LiveProcessor`, `LiveListener` | `LiveQueries` (JDBC) |
| `audit` | `AuditController` | `Audit`, `AuditRetention` | `AuditQuery` (JDBC) |
| `admin` | `LimitsController` | `LimitsService` | `SettingRepository` |

Why by feature: a change to one feature (a story) touches one package, and package-private classes
(`TargetRepository`, `JndiTxtResolver`, …) cannot be used from another feature by accident. The worker
service follows the same idea: `registration`, `heartbeat`, `runner`, `tailer`, `reporter`, `config`.

## SOLID, with examples from the code

| Principle | Where | How |
|---|---|---|
| **Single responsibility** | `run` package | `RunService` = use cases of the API (start, cancel, read); `RunCoordinator` = what the workers are told and how segments change state; `RunTransitions` = which status changes are allowed; `RunWatchdog` = time-outs on a schedule; `RunMasking` = what a VIEWER may see. Each changes for one reason |
| | Verdicts (US-13) | `RegressionDetector` only decides (a pure function of the run's and the baseline's values and the rules, tested by a decision table); `VerdictService` reads and stores in one transaction; `VerdictWatch` only says when. Each changes for one reason |
| | `config` package | `CorrelationIdFilter` names requests, `LogContextInterceptor` adds run/segment/worker IDs to the log context, `WebConfig` only registers the interceptor, `ApiExceptionHandler` only turns exceptions into problem bodies |
| **Open/closed** | Errors | New refusals are new `ApiException` factory calls; Spring MVC's own errors are handled by the base class `ResponseEntityExceptionHandler`; `ApiExceptionHandler` extends it through its documented hooks (`handleMethodArgumentNotValid`, `createResponseEntity`) without changing it |
| | Target verification | Each method is its own class (`HttpFileCheck`, `DnsTxtCheck`) behind its own small interface (`WellKnownFetcher`, `TxtResolver`); another method is another class, not a change to the existing ones |
| **Liskov substitution** | Worker | `SegmentRunner` has the real `K6ContainerRunner` and a fake in tests; `SegmentWork` has `SegmentExecutor` and `SegmentWork.NONE`. `WorkerAgent` works the same with any of them, which is why it can be tested without Docker |
| | Control | `TxtResolver` (`JndiTxtResolver` or a fake), `WellKnownFetcher` (`JdkWellKnownFetcher` or a fake); `Clock` (system clock or a fixed one in tests) |
| **Interface segregation** | `WorkerCommands` | The worker package needs exactly one thing from runs: "which commands does this heartbeat answer carry?". It declares that one method; `RunCoordinator` implements it |
| | `SegmentWork` | The worker agent sees only `state()`, `handle(commands)`, `prepare()`, not the runner's container API |
| | `run` → `baseline` | `RunService` asks `BaselineService` for the scenario's baseline and the flag of each listed run; `baseline` reads runs with plain SQL and never uses the `run` package's classes, so the dependency goes one way |
| | `baseline` → `regression` | `BaselineService` needs one thing from rules: `addDefaultsIfNone` when a baseline is set. It runs in the caller's transaction (`MANDATORY`), so a baseline and its default rules are saved together or not at all; `regression` never calls `baseline` |
| | `run` → `regression` | `RunService` asks `VerdictService.view` for a run's stored verdict; `VerdictService` reads runs, summaries and baselines with plain SQL and tells the live views through `LiveBus`, so `regression` never uses the `run` package |
| **Dependency inversion** | `worker` → `run` | `WorkerService` depends on its own interface `WorkerCommands`, and the `run` package implements it, so the lower-level worker package does not depend on runs (no cycle) |
| | Everywhere | Constructor injection only (no `@Autowired` fields, no `new` of services); configuration through typed `@ConfigurationProperties` records (`RunProperties`, `WorkerProperties`, `AuditProperties`, `AdminProperties`, `LtpSecurityProperties`) |

## Data access

- **ORM:** Spring Data JPA with Hibernate for entities and simple queries; `ddl-auto: validate`, so the
  schema comes only from Flyway migrations ([database](../database/README.md)), and the application fails
  to start if entities and tables disagree (`EntityMappingTests`).
- **Plain JDBC (`JdbcClient`) where an ORM is the wrong tool:** per-second metrics (thousands of rows,
  batch inserts, `ON CONFLICT DO NOTHING` for repeated batches), cluster aggregation (set-based SQL over
  `t-digest` blobs), the audit log search with optional filters, and `LISTEN/NOTIFY`. These classes stay
  in the data-access role and are covered by integration tests against real PostgreSQL.
- **No accidental eager loading:** every `@ManyToOne` is `FetchType.LAZY`; queries that need related rows
  fetch them in the same statement (`join fetch` in `RunRepository`, `RunSegmentRepository`), so a list
  page is one query, not N+1. `spring.jpa.open-in-view: false`: no lazy loading from controllers.
- **Indexes** for every foreign key and every query path, each with its reason: [indexes](../database/indexes.md).
- **Transactions and locking** (optimistic versions, row locks for dispatch): [integrity and
  transactions](../database/integrity-and-transactions.md).
- **Two database logins**, neither a superuser: `ltp_app` for data, `ltp_migrator` for Flyway
  ([roles](../database/roles-and-access.md)).

## REST conventions

| Rule | Applied as |
|---|---|
| Resources are nouns, plural, versioned | `/api/v1/scenarios`, `/api/v1/scenarios/{id}/versions/{version}`, `/api/v1/runs/{id}/metrics`, `/api/v1/scenarios/{id}/baselines`, `/api/v1/scenarios/{id}/rules/{ruleId}`, `/api/v1/targets`, `/api/v1/users`, `/api/v1/workers`, `/api/v1/settings/limits`, `/api/v1/tokens`, `/api/v1/admin/audit` |
| Methods by meaning | `GET` reads and never changes anything; `POST` creates (`201 Created` + `Location`); `PUT` replaces a whole settings object; `PATCH` changes part of a user (its role); `DELETE` removes a target or revokes an API token (`204`) |
| Actions that are not CRUD | `POST /api/v1/runs/{id}/cancel` (`202 Accepted`: the run goes to CANCELLING; the workers confirm later) and `POST /api/v1/targets/{id}/verify` (runs the ownership check now). Both start a process on the server, so they are `POST` on a sub-resource rather than a `PATCH` of a status field the client may not set directly; `POST /api/v1/runs/{id}/baseline` (`200`: makes the run its scenario's baseline; setting the current one again changes nothing) |
| Starting a run | `POST /api/v1/runs` answers `202 Accepted` + `Location`: the run is QUEUED, its progress is read from `GET /api/v1/runs/{id}` or the SSE stream |
| Status codes | `200`, `201`, `202`, `204`; `400` validation (with the field names), `401` not signed in, `403` role or CSRF, `404` unknown id, `409` conflict (name taken, no free worker, stale version), `503` too many live streams, `500` only for bugs ([error handling](error-handling.md)) |
| Lists | Paged where they grow: `?page=0&size=20` → `{items, page, size, total}` (runs, audit log); filters as query parameters (runs: `status`; audit log: `action`, `actor`, `from`, `to`) |
| JSON only | Requests and answers are JSON (`application/json`); errors `application/problem+json`; the live views `text/event-stream`; the worker's script download `text/plain` |
| Two ways to sign in | A session cookie (browser, with CSRF) or `Authorization: Bearer ltp_…` (an API token for CI, no CSRF, no session). Both reach the same controllers; a token acts as its owner with DEVELOPER rights at most, and user management, the audit log, changing limits and managing tokens stay session-only (US-24) |
| Internal API apart | The worker protocol lives under `/internal/v1/**`, has its own authentication (registration token, per-worker secret), and Caddy answers `404` to it from outside |

Every endpoint is documented in OpenAPI with examples (Swagger UI at `/swagger-ui.html`);
`AllEndpointsRequireSignInTests` checks that every operation in the document refuses anonymous calls.

## Configuration

Nothing environment-specific is in the code: database URL, logins, timeouts, limits, cookie and session
settings come from environment variables or Docker secret files, through `application.yml` and typed
`@ConfigurationProperties`. Secrets have **no defaults**; without them a service refuses to start. Every
variable is listed in [environment variables](../containerization/environment.md) and
[`deploy/.env.example`](../deploy/.env.example).

## Tests

| Module | Tests | Line coverage | Branch coverage |
|---|---:|---:|---:|
| common | 36 | 100 % | 100 % |
| control-service | ≈ 515 | 94 % | 81 % |
| worker-service | 71 | 88 % | 76 % |
| demo-target | 32 | 96 % | 91 % |

Unit tests for rules and maths (state transitions, segment split, t-digest merge, masking, correlation
IDs), integration tests for the API, security and the database (Testcontainers PostgreSQL, real Flyway),
and k6/Docker tests for the worker. JaCoCo fails the build if a module's tests cover less than 70 % of its
lines (`jacoco.minLineCoverage` in the parent POM); the pipeline shows the coverage of every run
([CI/CD](../cicd/README.md)). Numbers from `mvn verify` on 7 Dec 2026.
