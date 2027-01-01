# LTP — Distributed Load Testing Orchestration Platform

Self-hosted platform for small teams: versioned k6 scenarios, distributed runs on workers (k6 in
resource-limited Docker containers), cluster-wide aggregation with merged t-digests, live view over
SSE, run history, baseline comparison and a quality-gate REST API for CI.

**All commands in one place** (build, local stack, tests, Google Cloud VM, production, CI): [COMMANDS.md](COMMANDS.md).
What is known and not fixed: [KNOWN_ISSUES.md](KNOWN_ISSUES.md).

## Repository layout

| Path | What |
|------|------|
| `common/` | Worker protocol DTOs, t-digest (de)serialization, execution-segment math |
| `control-service/` | REST API, SSE, scheduler, aggregator, regression detector, security, Flyway migrations |
| `worker-service/` | Registration, heartbeat, k6 container runner, JSON tailer, metrics reporter |
| `demo-target/` | System under test with latency / error / regression knobs |
| `web/` | React + TypeScript + Vite + Mantine UI |
| `experiments/` | Python experiment runner and analysis notebooks |
| `deploy/` | Docker Compose stack with dev/test/prod override files, Caddyfile, `.env.example`, image build script, smoke test |
| `docker/java-base/` | Custom base image of the three Java services (Alpine JRE, non-root user) |
| `*/Dockerfile` | One image per service: `control-service/`, `worker-service/`, `demo-target/`, `web/` |
| `containerization/` | Container documentation: images, containers, environments, variables, architecture, resources, security, metrics |
| `database/` | Database documentation: data dictionary, logical schema, integrity, indexes |
| `.github/workflows/` | CI/CD pipeline (`pipeline.yml`) and a sample performance-gate pipeline; helper scripts in `.github/scripts/` |
| `api-docs/` | API documentation: OpenAPI contract (`reference/openapi.yaml`, linted, kept equal to the code by a test), Markdown reference, getting started, tutorial, authentication, errors, conventions, versioning, architecture, changelog, example clients, documentation strategy |
| `backend/` | Backend documentation: architecture, layers, SOLID, REST conventions, error handling, logging and request tracing, criteria table |
| `frontend/` | Front-end documentation: architecture diagram, structure, state management, error handling and logging, user flows, API used by the UI, criteria table |
| `adaptive-ui/` | Adaptive UI: breakpoints and grid, touch targets, zoom and orientation, contrast, navigation, the mockups PDF (screens in 3 device variants, states, component library), criteria table |
| `cicd/` | CI/CD documentation: pipeline diagram, stages, artifacts, environments, criteria table |
| `analytics/` | Real-time analytics (US-09): event path, what counts as real-time, formats, layers, scaling, security, fault tolerance, latency measurement and results, criteria table |
| `testing/` | Testing: strategy, risk analysis, requirements breakdown, manual cases, Postman/Newman API tests, exploratory and heuristic evaluation, execution cycles and defects, KPI experiments, metrics dashboard, technical report |

## Database

PostgreSQL 18. The schema is created only by Flyway migrations in
[`control-service/src/main/resources/db/migration`](control-service/src/main/resources/db/migration),
which the Control Service applies when it starts. Everything about the database is in
[`database/`](database/README.md):

| Document | Contents |
|---|---|
| [Overview](database/README.md) | Why PostgreSQL, schema areas, data layers, how the schema is versioned, how to connect with `psql` |
| [Logical schema](database/logical-schema.md) | Colour-coded diagram of all tables and relationships |
| [Data dictionary](database/data-dictionary.md) | Tables, columns, types, keys, constraints, data quality expectations |
| [Integrity and transactions](database/integrity-and-transactions.md) | Constraints, triggers, transactions and locking |
| [Indexes](database/indexes.md) | Every index and why it exists |
| [Roles and access](database/roles-and-access.md) | Database roles (none a superuser), privileges per table, passwords |
| [Test data](database/test-data.md) | Reference data, and a demo data script with edge cases ([`database/seed/`](database/seed/demo-data.sql)) |

## Containers

Every component runs in Docker; one Compose command starts the whole stack. Our four services have one
multi-stage Dockerfile each, the Java ones on a custom Alpine base image, and run as non-root users;
PostgreSQL, the Docker socket proxy and k6 use
pinned upstream images. Everything about it is in [`containerization/`](containerization/README.md):

| Document | Contents |
|---|---|
| [Overview](containerization/README.md) | Files, how to run, profiles, upgrading an older stack |
| [Architecture](containerization/architecture.md) | Container and network diagram, start-up order, build and delivery pipeline |
| [Images](containerization/images.md) | Each image: purpose, base image and why, size, optimizations; layer caching strategy |
| [Containers](containerization/containers.md) | Each container: role, ports, volumes, variables, health check, limits, shutdown |
| [Environment variables](containerization/environment.md) | Every variable, default, required or not |
| [Resources](containerization/resources.md) | Minimum CPU/RAM, measured usage, cold start, image sizes |
| [Security](containerization/security.md) | Users, Docker secrets, network isolation, vulnerability scan |
| [Environments](containerization/environments.md) | Development (debugger), test (smoke test) and production override files |
| [Metrics](containerization/metrics.md) | Build time, image sizes before and after optimization, cold start, runtime usage |

## Build and test

Requires JDK 25, Node 24 and Docker (Testcontainers).

```sh
./mvnw verify                 # all Java modules
cd web && npm ci && npm run test
npm run format:check          # Prettier (npm run format fixes); npm run lint, npm run typecheck
npm run e2e                   # Playwright at 360/768/1280 px + axe (needs `npx playwright install chromium`)
```

GitHub Actions runs the same checks on every push and pull request, then packages, deploys and smoke-tests
the stack: see [`cicd/`](cicd/README.md).

How the system is tested beyond these suites (manual cases, API tests with Postman/Newman, exploratory
testing, KPI experiments, metrics per test cycle) is in [`testing/`](testing/README.md); start with the
[technical report](testing/report.md).

## Run locally

Requires Docker Compose 5.6 or newer (`docker compose version`); older versions stop with *declares unknown
service "java-base" as additional contexts* ([why](containerization/environments.md#test)).

```sh
cp deploy/.env.example deploy/.env   # then set every secret marked REQUIRED
docker compose -f deploy/docker-compose.yml up -d                   # caddy + control + postgres
docker compose -f deploy/docker-compose.yml --profile demo up -d    # + 2 workers + Demo Target
```

UI: https://localhost · Swagger UI: https://localhost/swagger-ui.html · API guides: [`api-docs/`](api-docs/README.md)

The repository holds no passwords or tokens, not even defaults: they come only from `deploy/.env`, which
is not in Git. Without them the services refuse to start (postgres on its first start, the Control Service,
the workers). Sign in with `LTP_ADMIN_LOGIN` and `LTP_ADMIN_PASSWORD` from that file.

The database container creates its roles on the first start (`deploy/postgres/initdb/`). A database
volume from before migration V10 needs them created once by hand; see
[Roles and access](database/roles-and-access.md#setting-up-and-changing).

For development, run the Control Service from the IDE (PostgreSQL on `localhost:5432`) and
`cd web && npm run dev`; Vite proxies `/api` to `localhost:8080`.

## Demo Target

The system under test for demos and experiments (`--profile demo`). k6 containers reach it as
`http://demo-target:8090`; it has no port on the host.

| Endpoint | Response time (median) | Slow tail (median 300 ms) |
|----------|------------------------|---------------------------|
| `GET /` | 15 ms | 1 % |
| `GET /products` (reference for experiments) | 40 ms, p95 ≈ 77 ms, p99 ≈ 300 ms | 2 % |
| `GET /products/{id}` (ids 1–20) | 30 ms | 2 % |
| `POST /checkout` `{"items":[{"productId":3,"quantity":2}]}` | 120 ms | 5 % |

Response times are log-normal; the values are in `demo-target/src/main/resources/application.yml`.
While it runs, the admin endpoints change it. They need `X-Admin-Token: $DEMO_ADMIN_TOKEN` and are
switched off when no token is set:

```sh
DT="docker compose -f deploy/docker-compose.yml exec demo-target curl -s -H X-Admin-Token:<token>"
$DT -X POST "localhost:8090/admin/latency?factor=1.2"   # +20 % on every endpoint (p50, p95, p99 × 1.2)
$DT -X POST "localhost:8090/admin/errors?rate=0.05"     # 5 % of requests answer 500
$DT -X POST "localhost:8090/admin/reset"                # back to the configured values
$DT "localhost:8090/admin/settings"                     # current settings
$DT -X POST "localhost:8090/admin/verification-tokens?token=<token>"   # serve a target token on port 80
```

Runs may load only a **verified target** (US-21): the owner of a host proves control of it by publishing
the token the **Targets** page gives, as the file `/.well-known/ltp-verification/<token>` (HTTPS on 443 or
HTTP on 80) or as the DNS TXT record `_ltp-challenge.<host>`. The Demo Target serves that file on port 80
once the token is published with the last command above; then press **Verify now** on its card. The smoke
test and the QA environment do this themselves (`deploy/smoke/verify-demo-target.sh`).

To try it on its own: `./mvnw -pl demo-target spring-boot:run` (set `DEMO_ADMIN_TOKEN` first), then
http://localhost:8090/swagger-ui.html.

## License

Copyright (C) 2026 UndeswardLicht

This program is free software: you can redistribute it and/or modify it under the terms of the GNU
General Public License as published by the Free Software Foundation, either version 3 of the License,
or (at your option) any later version. It is distributed WITHOUT ANY WARRANTY; see [`LICENSE`](LICENSE)
for the full text.

Third-party components keep their own licences. The worker runs the unmodified `grafana/k6` image
(AGPL-3.0) as a separate container; it is not linked into or distributed with this code.
