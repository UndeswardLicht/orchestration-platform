# Backend

The backend of LTP: three Spring Boot services and a shared library in one Maven build. This folder
explains how it is built and maps every criterion of the backend review to where it is met and how to
check it.

| Document | Contents |
|---|---|
| [Architecture](architecture.md) | Services and how they talk, layers, SOLID with examples, data access, REST conventions, configuration, tests and coverage |
| [Error handling](error-handling.md) | The error body (RFC 9457), the global handler, status codes, input validation |
| [Logging and request tracing](logging.md) | JSON logs (ECS), what is logged, correlation IDs across Control Service and workers, searching logs |
| [Production server](../deploy/server/README.md) | Runbook: create the VM ([Google Cloud](../deploy/gcp/README.md), [Azure](../deploy/azure/README.md)), prepare it, switch CD on, operate |

## Stack

| Part | Choice | Why |
|---|---|---|
| Language, framework | Java 25, Spring Boot 4.2 (Web MVC, Security, Validation, Data JPA, Actuator) | Virtual threads for many open SSE streams and blocking Docker calls; mature security (sessions, CSRF, method security); one framework for API, scheduling, persistence |
| Database | PostgreSQL 18, Flyway | Relational data with constraints (runs, segments, versions), `LISTEN/NOTIFY` for the live view, partial and expression indexes ([database](../database/README.md)) |
| ORM | Hibernate via Spring Data JPA; `JdbcClient` for bulk metrics | [Data access](architecture.md#data-access) |
| API description | springdoc-openapi (OpenAPI 3.0), Swagger UI | Generated from the code; a committed copy with guides in [`api-docs/`](../api-docs/README.md), kept equal by a test |
| Metrics maths | t-digest (`com.tdunning`) | Percentiles of many workers are merged, never averaged |
| Load generator | k6 (pinned image, separate containers) | Run by workers, never linked into our code |
| Tests | JUnit 5, Spring Boot Test, Testcontainers, JaCoCo | Integration tests against real PostgreSQL, Docker and k6 |

All libraries are free and open source; there are no paid components.

## Criteria

**How to check everything at once:** `./mvnw verify` (all tests, coverage gate), the pipeline runs on the
repository's *Actions* tab ([CI/CD](../cicd/README.md)), and a local stack with
`docker compose -f deploy/docker-compose.yml --profile demo up -d` (UI at https://localhost, API docs at
https://localhost/swagger-ui.html).

Legend: ✅ met · ◐ partly · ✗ not done

### Minimum

| Criterion | | Where | How to verify |
|---|---|---|---|
| Modern framework | ✅ | Spring Boot 4.2 in every service ([`pom.xml`](../pom.xml)) | `./mvnw -v`, the POMs |
| Database for state | ✅ | PostgreSQL 18; schema only from Flyway migrations V1–V11 ([database](../database/README.md)) | `docker compose … exec postgres psql -U ltp ltp -c '\dt'` |
| ORM | ✅ | Spring Data JPA / Hibernate entities and repositories; `ddl-auto: validate` ([data access](architecture.md#data-access)) | `*Repository.java`, `EntityMappingTests` |
| Layered architecture, modularity | ✅ | 3 services + library; per feature: controller → service → repository ([layers](architecture.md#layers-inside-the-control-service)) | Package tables in architecture.md |
| SOLID | ✅ | [Examples per principle](architecture.md#solid-with-examples-from-the-code) | Classes named there |
| API description | ✅ | OpenAPI 3.0 with an example for every operation and every error; Swagger UI | https://localhost/swagger-ui.html; [`api-docs/`](../api-docs/README.md); `OpenApiDocumentTests`, `AllEndpointsRequireSignInTests` read the document |
| Global error handling | ✅ | `ApiExceptionHandler` (catch-all included), `ProblemResponseWriter` ([error handling](error-handling.md)) | `ApiExceptionHandlerTest`, `CorrelationIdTests` |
| Structured logging | ✅ | JSON lines (ECS) with correlation, run, segment and worker IDs ([logging](logging.md)) | `docker compose … logs control` |
| Production deployment, reachable by external users | ◐ | Ready, not live yet: images in GHCR, production override, SSH deploy job with a public check, runbook and scripts for the Google Cloud host ([deploy/server](../deploy/server/README.md), [deploy/gcp](../deploy/gcp/README.md)). Live once the VM is created and CD switched on | After the VM exists: the production job's run page, `sh deploy/smoke/public-check.sh <url>` |
| Unit tests, ≥ 70 % coverage | ✅ | Line coverage 94 % control, 88 % worker, 96 % demo-target, 100 % common; JaCoCo gate at 70 % per module ([tests](architecture.md#tests)) | `./mvnw verify` → `*/target/site/jacoco/index.html`; the run summary in Actions |
| No paid libraries | ✅ | Apache-2.0 / MIT / EPL libraries; k6 AGPL as a separate container | `pom.xml`, [LICENSE](../README.md#license) |
| No vulnerable packages | ✅ | `npm audit`; Trivy on the Java libraries in the jars and on every image; the pipeline fails on high/critical findings with a fix | Stage 3 and 4 reports in Actions |
| Version control | ✅ | Git, one pull request per story | Repository history |
| JSON | ✅ | All API bodies JSON; errors `application/problem+json` | Swagger UI |
| No secrets in the repository | ✅ | Secrets only in `deploy/.env` / `deploy/secrets/` (ignored) or GitHub Secrets; no defaults anywhere ([environment](../containerization/environment.md)) | `git grep -i password` finds only placeholders and docs |
| Automatic deployment from the repository | ✅ | Every push to `main` builds, tests, packages and deploys the stack (test environment; production when switched on) | Actions → CI/CD runs |
| No custom crypto | ✅ | bcrypt via Spring Security's `DelegatingPasswordEncoder`; SHA-256 for random worker secrets; sessions and CSRF from Spring Security; TLS by Caddy | `SecurityConfig`, `WorkerSecrets` |
| No outdated / educational libraries | ✅ | Current Spring Boot, Tomcat, Hibernate | `pom.xml` |
| No stubs | ✅ | Every endpoint reads or writes PostgreSQL or the workers | API tests against the real database |

### Maximum

| Criterion | | Where | Gap |
|---|---|---|---|
| CI/CD: image → registry → deploy with injected secrets | ✅ | `pipeline.yml`: GHCR, test deploy with generated secrets, production job over SSH with secrets from files on the server ([CI/CD](../cicd/README.md)) | Production job switched on with the VM |
| Microservices, independently deployable | ◐ | Control, worker (scaled 1…N, also on other hosts) and demo-target: own images, own release cycle, own Compose services | The Control Service holds several domains in one service (by design, one developer) |
| Asynchronous communication | ◐ | Workers pull work and push metrics in batches; state changes reach the live view through PostgreSQL `LISTEN/NOTIFY` after commit | No message broker (RabbitMQ / Kafka) |
| Caching | ✗ | — | Planned: immutable data (scenario versions, finished run results) |
| Monitoring (Prometheus, Grafana) | ◐ | `/actuator/prometheus` on all Java services | Prometheus and Grafana containers, dashboards |
| Log management (Loki / ELK) | ◐ | Logs are already JSON (ECS) with correlation fields, ready for a log store | Loki (or ELK) container and its queries |
| Request tracing with a correlation ID | ✅ | `X-Correlation-Id` from the caller through the Control Service to the worker and back ([logging](logging.md#correlation-ids)) | — |
| Alerting | ✗ | — | Alertmanager rules and notifications |
| Quality gates in CI/CD | ◐ | Format, lint, type checks, all tests and a 70 % coverage gate must pass before anything is packaged or deployed | Static analysis (Sonar or similar); gate at 80 % (coverage already above it) |

### Common mistakes (deductions)

| Mistake | Status | Where |
|---|---|---|
| Insecure hashing | none | bcrypt for passwords; SHA-256 only for 256-bit random worker secrets, where a slow hash adds nothing (`WorkerSecrets`) |
| Sensitive data in plain text | none | Only hashes are stored; the database login of the app cannot read hash columns ([roles](../database/roles-and-access.md)) |
| Missing input validation | none | [Input validation](error-handling.md#input-validation) |
| Missing error handling | none | [Error handling](error-handling.md) |
| Wrong HTTP status codes | none | [Status codes](error-handling.md#status-codes); every code is tested in the API tests and Postman |
| Database inconsistency | none | `ddl-auto: validate`; schema tests per migration; [data dictionary](../database/data-dictionary.md) |
| Missing API documentation | none | OpenAPI + Swagger UI; reference, guides and changelog in [`api-docs/`](../api-docs/README.md) |
| Poor code quality, no comments | none | Javadoc on every class; readable names; oxlint/Prettier/tsc for the web part |
| Inefficient queries | none | Lazy relations + `join fetch`, batch inserts, an index for every query path ([indexes](../database/indexes.md)) |
| Hardcoded configuration | none | [Configuration](architecture.md#configuration) |
| No modularity | none | [Services and layers](architecture.md) |
| Magic strings | none | Roles as `Role` constants (also in `@PreAuthorize`), header and MDC names as constants (`Correlation`, `SecurityConfig`), settings keys in `SettingKeys` |
| Code duplication | none known | Shared protocol and maths in `common`; one error format for all entry points |
| Test coverage < 70 % | none | 88–100 % per module |
| Not RESTful | none | [REST conventions](architecture.md#rest-conventions) |
