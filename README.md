# LTP — Distributed Load Testing Orchestration Platform

Self-hosted platform for small teams: versioned k6 scenarios, distributed runs on workers (k6 in
resource-limited Docker containers), cluster-wide aggregation with merged t-digests, live view over
SSE, run history, baseline comparison and a quality-gate REST API for CI.

## Repository layout

| Path | What |
|------|------|
| `common/` | Worker protocol DTOs, t-digest (de)serialization, execution-segment math |
| `control-service/` | REST API, SSE, scheduler, aggregator, regression detector, security, Flyway migrations |
| `worker-service/` | Registration, heartbeat, k6 container runner, JSON tailer, metrics reporter |
| `demo-target/` | System under test with latency / error / regression knobs |
| `web/` | React + TypeScript + Vite + Mantine UI |
| `experiments/` | Python experiment runner and analysis notebooks |
| `deploy/` | Docker Compose stack, Caddyfile, `.env.example` |
| `.github/workflows/` | CI, CD and a sample performance-gate pipeline |

## Build and test

Requires JDK 25, Node 24 and Docker (Testcontainers).

```sh
./mvnw verify                 # all Java modules
cd web && npm ci && npm run test
npm run e2e                   # Playwright at 360/768/1280 px + axe (needs `npx playwright install chromium`)
```

## Run locally

```sh
cp deploy/.env.example deploy/.env   # then change the secrets
docker compose -f deploy/docker-compose.yml up -d                   # caddy + control + postgres
docker compose -f deploy/docker-compose.yml --profile demo up -d    # + 2 workers + Demo Target
```

UI: https://localhost · API docs: https://localhost/swagger-ui.html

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
```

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
