# Environments: dev, test, prod

One base file describes the stack; one override file per environment changes only what differs.
Compose merges the files given with `-f` in order, so the base stays the single source of truth.

| File | Environment | What it changes |
|---|---|---|
| [`deploy/docker-compose.yml`](../deploy/docker-compose.yml) | Base (also used alone, for a local demo) | Everything: services, networks, volumes, health checks, limits, secrets |
| [`deploy/docker-compose.dev.yml`](../deploy/docker-compose.dev.yml) | Development | Debugger ports, database on localhost, plain-text DEBUG logs, one worker |
| [`deploy/docker-compose.test.yml`](../deploy/docker-compose.test.yml) | Test (local and CI) | Separate project, database in memory, other port, smoke test container |
| [`deploy/docker-compose.prod.yml`](../deploy/docker-compose.prod.yml) | Production (server) | Registry images only, secrets from files, log rotation, secure cookies forced |
| [`deploy/docker-compose.registry.yml`](../deploy/docker-compose.registry.yml) | Test in CI (added after `docker-compose.test.yml`) | Registry images only: no build sections |
| [`deploy/docker-compose.experiment.yml`](../deploy/docker-compose.experiment.yml) | KPI-3 experiment (added after `docker-compose.prod.yml`) | Control Service and Demo Target also listen on the machine's private address, so every part can run on a machine of its own |

```mermaid
flowchart LR
    base["docker-compose.yml<br/>(base)"]
    base --> dev["+ docker-compose.dev.yml<br/>debugger · DB port · DEBUG logs"]
    base --> test["+ docker-compose.test.yml<br/>project ltp-test · tmpfs DB · smoke test"]
    base --> prod["+ docker-compose.prod.yml<br/>registry images · secret files · log rotation"]
```

## Development

```sh
docker compose -f deploy/docker-compose.yml -f deploy/docker-compose.dev.yml --profile demo up -d --build
```

| Added | Where | Why |
|---|---|---|
| **Debugger (JDWP)** | control `localhost:5005`, worker `5006`, demo-target `5007` | Attach the IDE to the running container (IntelliJ: *Run → Edit Configurations → Remote JVM Debug*, host `localhost`, port as listed). `LTP_DEBUG_SUSPEND=y` makes the JVM wait for the debugger before starting, to debug start-up code |
| PostgreSQL port | `localhost:5432` (`LTP_DEV_DB_PORT`) | psql or the IDE database tool. The database is still on the internal `backend` network; dev adds a second network only to publish the port |
| Demo Target port | `localhost:8090` | Call it directly, Swagger UI at http://localhost:8090/swagger-ui.html |
| Plain-text logs, `DEBUG` for `dev.ltp` | Java services | Easier to read in a terminal than JSON |
| One worker | `deploy.replicas: 1` | One debug port; scale up with `--scale worker=2` if the ports are not needed |
| Longer health check retries | control | A paused debugger does not get the container marked unhealthy |

All published ports are bound to `127.0.0.1`, so a laptop on a shared network exposes nothing.

## Test

```sh
F="-f deploy/docker-compose.yml -f deploy/docker-compose.test.yml --profile demo"
docker compose $F up -d --build --wait     # build, start, wait until every container is healthy
docker compose $F run --rm smoke           # end-to-end smoke test; its exit code is the result
docker compose $F down -v                  # remove everything, data included
```

`docker-compose.test.yml` is an override: without `-f deploy/docker-compose.yml` before it, Compose stops
with *service "postgres" has neither an image nor a build context specified*.

**Smoke test of a stack that is already running** (started from `docker-compose.yml` alone, e.g. project
`ltp`): give its project name and `--no-deps`. Only the smoke container is created; the running containers
are not changed, and the test leaves one scenario and one finished run in that stack's database.

```sh
docker compose -p ltp -f deploy/docker-compose.yml -f deploy/docker-compose.test.yml --profile demo run --rm --no-deps smoke
```

Without `--no-deps`, Compose would apply the test settings to that stack (database in memory, HTTPS on
port 18443) and recreate its containers.

**In CI** (job "5 · Deploy · test environment") the test stack runs the images stage 4 pushed, so a third
file, [`deploy/docker-compose.registry.yml`](../deploy/docker-compose.registry.yml), removes the build
sections (`build: !reset null`, as in production):

```sh
F="-f deploy/docker-compose.yml -f deploy/docker-compose.test.yml -f deploy/docker-compose.registry.yml --profile demo"
LTP_IMAGE_PREFIX=ghcr.io/<owner>/ltp LTP_VERSION=sha-<commit> docker compose $F pull
```

It is also what lets the runner's Docker Compose (2.38) load the project at all. The Java services build
`FROM` the `java-base` service (`additional_contexts: service:java-base`), which is in the `build-only`
profile; Compose before 5.6 stops with *service "worker" declares unknown service "java-base" as additional
contexts* when that profile is off. That is why the project requires Compose 5.6 or newer on a developer
machine; with it, the commands above work as they are.

| Changed | Why |
|---|---|
| Project name `ltp-test`, k6 network `ltp-test-k6`, volume `ltp-test-k6-io` | Runs next to a dev or demo stack on the same machine without sharing anything |
| PostgreSQL data on `tmpfs` | Every test run starts from an empty database; nothing remains after `down` |
| HTTPS only on `127.0.0.1:18443` (`LTP_TEST_HTTPS_PORT`) | Ports 80/443 stay free |
| `smoke` service ([`deploy/smoke/smoke.sh`](../deploy/smoke/smoke.sh), `curlimages/curl:8.23.0`) | Checks the running stack end to end, through Caddy like a browser |

What the smoke test checks, in order (stops at the first failure, exit code 1):

1. HTTP redirects to HTTPS; the UI loads; health, OpenAPI document reachable through the proxy.
2. The API refuses anonymous calls (401); the worker protocol `/internal/**` is hidden (404).
3. The admin signs in (password from the Docker secret) and calls the API.
4. All workers register and are ONLINE.
5. A 10-second load test on 2 workers against the Demo Target finishes `COMPLETED`.

Last result (2026-12-04): 13 of 13 checks passed.

## Production

The server itself (a Google Cloud VM, created by script, first boot by cloud-init, secrets generated on the
VM) and switching CD on: [deploy/server/README.md](../deploy/server/README.md) (step 1 per cloud:
[Google Cloud](../deploy/gcp/README.md), [Azure](../deploy/azure/README.md)). On the server, with images from the
registry:

```sh
docker compose -f deploy/docker-compose.yml -f deploy/docker-compose.prod.yml pull
docker compose -f deploy/docker-compose.yml -f deploy/docker-compose.prod.yml up -d --no-build
```

| Changed | Why |
|---|---|
| `build: !reset null` on every LTP service | The server never builds; it runs exactly the image CD pushed (`LTP_IMAGE_PREFIX=ghcr.io/<owner>/ltp`, `LTP_VERSION=sha-<commit>` or `v1.2.3`) |
| Secrets from files in `deploy/secrets/` | No password in `.env` on the server; files in a folder only the deploy user can open ([`deploy/secrets/README.md`](../deploy/secrets/README.md)) |
| Log rotation (`json-file`, 5 × 10 MB per container) | Logs cannot fill the disk |
| `LTP_SECURE_COOKIES=true` | Session cookies only over HTTPS, whatever `.env` says |
| `LTP_ENVIRONMENT=production` | Every JSON log line says which stack wrote it (`service.environment`) |

## Experiment: separate machines

For KPI-3 the platform, the Demo Target and each worker run on a VM of their own. The same Compose files start each
part; [`deploy/docker-compose.experiment.yml`](../deploy/docker-compose.experiment.yml) adds what they need to find each
other: the Control Service listens on port 8080 and the Demo Target on 80 and 8090 of the machine's **private** address
(`LTP_PRIVATE_IP`; without it only on `127.0.0.1`). This is the one exception to "only Caddy publishes ports": it lasts
for the hours of the experiment, and the network's firewall admits only the experiment's own machines.

```sh
F="-f deploy/docker-compose.yml -f deploy/docker-compose.prod.yml -f deploy/docker-compose.experiment.yml"
docker compose $F up -d --no-build --no-deps control                # platform (Caddy and PostgreSQL already run)
docker compose $F up -d --no-build --no-deps demo-target            # the target's machine
docker network create ltp-k6                                       # a worker's machine: none of its services is in k6's network, so Compose does not create it
docker compose $F up -d --no-build --no-deps socket-proxy worker    # a worker's machine: LTP_CONTROL_URL=http://<platform>:8080
```

[`deploy/gcp/experiment-vms.sh`](../deploy/gcp/experiment-vms.sh) does all of this on Google Cloud
([runbook](../testing/experiments/runbook-vms.md)).

## Debug mode in short

| Want to | Do |
|---|---|
| Step through Control Service code | Start with the dev override, attach the debugger to `localhost:5005` |
| Debug start-up (Flyway, configuration) | `LTP_DEBUG_SUSPEND=y`, start with the dev override, attach to `5005` |
| More log detail without a debugger | `LOGGING_LEVEL_DEV_LTP=DEBUG` (any Spring logger works this way) |
| Look inside a running container | `docker compose -f deploy/docker-compose.yml exec control sh` |
