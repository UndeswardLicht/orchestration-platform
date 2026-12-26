# Containerization

Every LTP component runs in a Docker container, and the whole stack starts with one `docker compose`
command on any machine with Docker (NFR-09). The four services each have their own image built from this
repository; PostgreSQL, the Docker socket proxy and k6 use official or upstream images with pinned versions.

| | |
|---|---|
| Runtime | Docker Engine 24+ with Docker Compose 5.6 or newer (checked on Docker 29.9, Compose 5.7); older Compose cannot load the stack ([why](environments.md#test)) |
| Our images | `ltp/control`, `ltp/worker`, `ltp/demo-target`, `ltp/web`: one Dockerfile each, all multi-stage; the Java ones on the custom Alpine base `ltp/java-base` |
| Third-party images | `postgres:18.7-alpine`, `tecnativa/docker-socket-proxy:v0.5.0`, `grafana/k6:2.4.0` (started by the worker) |
| Compose file | [`deploy/docker-compose.yml`](../deploy/docker-compose.yml), commented line by line |
| Settings | Environment variables from `deploy/.env` (template: [`deploy/.env.example`](../deploy/.env.example)); passwords and tokens as Docker secrets |
| Environments | One base Compose file plus override files for development, test and production ([Environments](environments.md)) |
| Published ports | Only Caddy: 80 (redirects to HTTPS) and 443 |
| Cold start | All 7 containers healthy **45 s** after `up` (images present; [Metrics](metrics.md#cold-start)) |
| Minimum host | Core stack 2 vCPU / 2 GB RAM; with the demo profile 4 vCPU / 4 GB RAM ([Resources](resources.md)) |

## The most important files for review

| File | What it is |
|---|---|
| [`control-service/Dockerfile`](../control-service/Dockerfile) | Control Service image (Maven build → JRE runtime) |
| [`worker-service/Dockerfile`](../worker-service/Dockerfile) | Worker Service image |
| [`demo-target/Dockerfile`](../demo-target/Dockerfile) | Demo Target image (system under test) |
| [`web/Dockerfile`](../web/Dockerfile) | Web image: React UI built with Node, served by Caddy, which is also the reverse proxy |
| [`.dockerignore`](../.dockerignore) | One file for all images: every build context is the repository root |
| [`docker/java-base/Dockerfile`](../docker/java-base/Dockerfile) | Custom base image of the three Java services: Alpine JRE, security updates, non-root user `ltp` (uid 10001), start command |
| [`deploy/docker-compose.yml`](../deploy/docker-compose.yml) | The whole stack: services, dependencies, networks, volumes, secrets, health checks, limits |
| [`deploy/docker-compose.dev.yml`](../deploy/docker-compose.dev.yml) | Development override: debugger ports (JDWP), database port on localhost, readable logs |
| [`deploy/docker-compose.test.yml`](../deploy/docker-compose.test.yml) | Test override: separate project, database in memory, smoke test container |
| [`deploy/docker-compose.prod.yml`](../deploy/docker-compose.prod.yml) | Production override: pulled images only, secrets from files, log rotation |
| [`deploy/docker-compose.registry.yml`](../deploy/docker-compose.registry.yml) | CI override for the test stack: registry images only, no build sections |
| [`deploy/docker-compose.experiment.yml`](../deploy/docker-compose.experiment.yml) | Experiment override (KPI-3): the parts run on separate machines of a private network |
| [`deploy/images.sh`](../deploy/images.sh) | Build pipeline: build with timing, list, prune old versions, Trivy scan |
| [`deploy/smoke/smoke.sh`](../deploy/smoke/smoke.sh) | Smoke test of a running stack (13 checks, up to a finished load test) |
| [`deploy/secrets/README.md`](../deploy/secrets/README.md) | How to create the secret files on a server |
| [`deploy/.env.example`](../deploy/.env.example) | Every variable with a sample value and a comment; copied to `deploy/.env` |
| [`deploy/Caddyfile`](../deploy/Caddyfile) | Routing: `/api` to the Control Service, everything else to the UI |
| [`deploy/postgres/initdb/`](../deploy/postgres/initdb) | Creates the database roles on the first start ([database roles](../database/roles-and-access.md)) |

## Materials

| Document | Contents |
|---|---|
| [Architecture](architecture.md) | Container and network diagram, who talks to whom, start-up order, build and delivery pipeline |
| [Images](images.md) | Each image: purpose, base image and why, size, optimizations; layer caching strategy |
| [Containers](containers.md) | Each container: role, ports, volumes, variables, health check, resource limits, restart and shutdown |
| [Environment variables](environment.md) | Every variable, which container reads it, default, whether it is required |
| [Resources](resources.md) | Minimum and recommended CPU/RAM/disk, measured usage at idle and under load, cold start |
| [Security](security.md) | Non-root users, Docker secrets, network isolation, vulnerability scan results |
| [Environments](environments.md) | Development, test and production override files; debug mode |
| [Metrics](metrics.md) | Build time, image sizes before and after optimization, cold start, runtime usage |

## Run it

```sh
cp deploy/.env.example deploy/.env      # then replace every value marked REQUIRED
docker compose -f deploy/docker-compose.yml up -d --build                   # caddy + control + postgres
docker compose -f deploy/docker-compose.yml --profile demo up -d --build    # + socket proxy, 2 workers, Demo Target
docker compose -f deploy/docker-compose.yml --profile demo ps               # all "healthy" after about 45 s
```

Other environments add an override file ([Environments](environments.md)):

```sh
docker compose -f deploy/docker-compose.yml -f deploy/docker-compose.dev.yml --profile demo up -d --build   # debugger on 5005-5007
docker compose -f deploy/docker-compose.yml -f deploy/docker-compose.test.yml --profile demo up -d --wait   # separate test stack
docker compose -f deploy/docker-compose.yml -f deploy/docker-compose.test.yml --profile demo run --rm smoke # 13 checks
docker compose -f deploy/docker-compose.yml -f deploy/docker-compose.prod.yml --profile demo up -d          # server: pulled images, secret files
sh deploy/images.sh build | list | prune [KEEP] | scan                                                      # image build pipeline
```

UI: https://localhost (a certificate from Caddy's local CA; the browser warns once). API docs:
https://localhost/swagger-ui.html. Sign in with `LTP_ADMIN_LOGIN` / `LTP_ADMIN_PASSWORD` from `deploy/.env`.

| Task | Command |
|---|---|
| Logs of one service (JSON lines; Caddy's access log too) | `docker compose -f deploy/docker-compose.yml logs -f control` |
| Stop, keep data | `docker compose -f deploy/docker-compose.yml --profile demo down` |
| Stop and delete all data | `docker compose -f deploy/docker-compose.yml --profile demo down -v` |
| More workers | `LTP_WORKER_REPLICAS=4` in `deploy/.env`, then `up -d` again |
| Worker on another machine | `docker compose -f deploy/docker-compose.yml --profile worker up -d worker socket-proxy` (once before it: `docker network create ltp-k6`, which Compose creates only together with the Demo Target) with `LTP_CONTROL_URL=http://<control host>:8080`. The Control Service must then listen on its private address: start it with [`docker-compose.experiment.yml`](environments.md#experiment-separate-machines) and `LTP_PRIVATE_IP` |
| Ports 80/443 taken | `LTP_HTTP_PORT` / `LTP_HTTPS_PORT` in `deploy/.env` |

Profiles keep the core small: `postgres`, `control` and `caddy` always start; `demo` adds the socket
proxy, the workers and the Demo Target; `worker` starts only a worker and its socket proxy.

## Upgrading a stack created before 2026-12-04

The web container now runs as the user `caddy` instead of root. Volumes created by an older version
belong to root, so hand them over once (or delete them: they hold only the local certificate):

```sh
docker compose -f deploy/docker-compose.yml run --rm --no-deps --user root --entrypoint chown caddy -R caddy:caddy /data /config
```
