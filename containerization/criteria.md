# Criteria checklist

Every line of the Containerization criterion → where it is implemented → how to verify it. Paths are
relative to the repository root. Commands assume `deploy/.env` exists (copied from
`deploy/.env.example`, secrets filled in) and use these shortcuts:

```sh
C="docker compose -f deploy/docker-compose.yml --profile demo"                                  # local stack
T="docker compose -f deploy/docker-compose.yml -f deploy/docker-compose.test.yml --profile demo" # test stack
```

✅ done · ◐ partly done (what is missing is said) · ✗ not done

## Minimum requirements

### Docker images

| Criterion | Status | Where | How to verify |
|---|---|---|---|
| Separate Dockerfile for each service | ✅ | `control-service/Dockerfile`, `worker-service/Dockerfile`, `demo-target/Dockerfile`, `web/Dockerfile`; shared base `docker/java-base/Dockerfile` | `ls */Dockerfile docker/*/Dockerfile` |
| Layers in the right order (rarely changed first) | ✅ | Each Dockerfile: POM/`package.json` → dependencies → sources → build; runtime: dependency layers before the 1 MB application layer ([Images](images.md#layer-caching-strategy)) | Change one Java file, `$C build control`: only the last steps run; [Metrics](metrics.md#build-time) shows 1 of 11 layers changed |
| `.dockerignore` | ✅ | `.dockerignore` (secrets, Git, IDE files, build output, `node_modules`, docs) | Read it; `deploy/.env`, `deploy/secrets/`, `.git`, `node_modules`, `target` are excluded |
| ENV variables for all settings | ✅ | Spring settings read from environment variables; Compose passes them from `deploy/.env` ([Environment variables](environment.md)) | `grep -n '\${' */src/main/resources/application.yml deploy/docker-compose.yml` |
| Volumes for persistent data | ✅ | `pgdata` (database), `caddy-data`/`caddy-config` (certificates), `ltp-k6-io` (k6 scripts and results) in `deploy/docker-compose.yml` ([Volumes](containers.md#volumes)) | `$C down && $C up -d`: users, scenarios and runs are still there; `docker volume ls` |
| Ports declared (`EXPOSE`) | ✅ | `EXPOSE 8080` / `8081` / `8090` / `80 443` in the Dockerfiles | `docker image inspect ltp/control:dev --format '{{.Config.ExposedPorts}}'` |
| Reasonable size (< 1 GB backend, < 500 MB frontend) | ✅ | Control 455 MB, worker 417 MB, Demo Target 387 MB, web 107 MB ([Metrics](metrics.md#image-sizes-before-and-after-optimization)) | `sh deploy/images.sh list` |
| Package manager cache removed | ✅ | `apk … --no-cache` in `docker/java-base/Dockerfile`, `demo-target/Dockerfile`, `web/Dockerfile`; Maven/npm caches are BuildKit cache mounts, never in a layer | `docker history ltp/java-base:25.0.5-1`; `docker run --rm --entrypoint ls ltp/control:dev /var/cache/apk` is empty |
| No compilers, debug tools, IDE | ✅ | Runtime stages hold a JRE (no JDK, no Maven) or Caddy (no Node) | `docker run --rm --entrypoint sh ltp/control:dev -c 'which javac mvn; echo $?'` prints `1` |
| Multi-stage build | ✅ | All four Dockerfiles: `AS build` stage + runtime stage | Read the Dockerfiles |
| No sensitive data in images | ✅ | Secrets come at run time as Docker secrets; `.dockerignore` excludes `deploy/.env`, `deploy/secrets/` ([Security](security.md#secrets)) | `docker history --no-trunc ltp/control:dev \| grep -i -E 'password\|token'` finds nothing |
| Non-root user (`USER`) | ✅ | `USER ltp` (uid 10001) in `docker/java-base/Dockerfile`; `USER caddy` in `web/Dockerfile` ([Users](security.md#users)) | `$C exec control id`, `$C exec caddy id` |
| Versioned images, no `latest` | ✅ | `ltp/java-base:25.0.5-1`; our images `:${LTP_VERSION}` (`dev` locally, `sha-<commit>` / `v*` from CD); third-party images pinned | `grep -n 'image:' deploy/docker-compose.yml`; `grep -rn latest deploy/ */Dockerfile` finds no tag |

### Docker Compose

| Criterion | Status | Where | How to verify |
|---|---|---|---|
| `docker-compose.yml` for local deployment | ✅ | `deploy/docker-compose.yml`, commented | Read it |
| All services start with `docker compose up` | ✅ | Core: postgres, control, caddy; `--profile demo` adds socket-proxy, workers, Demo Target | `$C up -d --build --wait`, then `$C ps`: all healthy |
| `depends_on` between services | ✅ | `condition: service_healthy` ([Start-up order](architecture.md#start-up-order)) | `$C up -d` shows postgres healthy before control starts |
| Isolated networks | ✅ | `frontend`, `backend` (internal), `workers`, `docker-api` (internal), `ltp-k6` ([Architecture](architecture.md#containers-and-networks)) | `$C exec caddy wget -qO- http://postgres:5432` fails: name not found |
| Volumes for database and uploaded files | ✅ | `pgdata`; uploaded k6 scripts are stored in the database, run files in `ltp-k6-io` | `docker volume ls` |
| Environment variables through `.env` | ✅ | `deploy/.env`, read by Compose | `$C config` shows the values substituted |
| `.env.example` with sample values | ✅ | `deploy/.env.example`, every variable commented | Read it |

### Documentation

| Criterion | Status | Where | How to verify |
|---|---|---|---|
| README with launch instructions | ✅ | [`containerization/README.md`](README.md#run-it), main `README.md` | Follow it on a clean machine |
| Each image and its purpose | ✅ | [Images](images.md) | Read it |
| All ENV variables with descriptions | ✅ | [Environment variables](environment.md), `deploy/.env.example` | Read them |
| Container architecture diagram | ✅ | [Architecture](architecture.md) (Mermaid, renders on GitHub) | Open it on GitHub |
| Resource requirements | ✅ | [Resources](resources.md) | Read it |

## Maximum requirements

### Advanced optimization

| Criterion | Status | Where | How to verify |
|---|---|---|---|
| Custom base image with pre-configured dependencies | ✅ | `docker/java-base/Dockerfile`: Alpine JRE, security updates, user `ltp`, JVM options, start command; built by Compose (`java-base` service, `additional_contexts`) ([Images](images.md#ltpjava-base--custom-base-image)) | `sh deploy/images.sh build`; `docker image inspect ltp/control:dev` lists the base's layers first |
| No rebuild when code is unchanged | ✅ | Layer order + BuildKit cache mounts | Run `sh deploy/images.sh build` twice: second run 33 s, every step `CACHED` ([Metrics](metrics.md#build-time)) |
| Build pipeline with clean-up of old images | ✅ | `deploy/images.sh` (`build`, `list`, `prune [KEEP]`, `scan`); CD removes images no container uses | `sh deploy/images.sh list`, `sh deploy/images.sh prune 2` |
| Distroless or Alpine base images | ✅ | Java: `eclipse-temurin:…-jre-alpine-3.24` via `ltp/java-base`; web: `caddy:2.11.9-alpine`; postgres: `18.7-alpine` | `docker run --rm --entrypoint cat ltp/control:dev /etc/alpine-release` |
| Layer caching strategy documented | ✅ | [Images → Layer caching strategy](images.md#layer-caching-strategy) | Read it |

### Production-ready features

| Criterion | Status | Where | How to verify |
|---|---|---|---|
| Health check for each container | ✅ | `healthcheck:` on every service in `deploy/docker-compose.yml` (k6 containers are short jobs; the worker watches their exit code) | `$C ps` shows `(healthy)` for all |
| Resource limits | ✅ | `deploy.resources.limits` on every service (Demo Target: memory only, on purpose); k6 limits set by the worker ([Resources](resources.md#limits-set-in-compose)) | `docker stats --no-stream` shows the limits |
| Graceful shutdown with signals | ✅ | Spring `server.shutdown: graceful`; `exec java` makes Java PID 1; `stop_grace_period` per service | `time $C stop`: 3 s; `docker inspect -f '{{.State.ExitCode}}' <java container>` = 143 |
| Restart policies | ✅ | `restart: unless-stopped` on every service | `$C kill control`, then `$C ps`: it starts again |
| Structured (JSON) logging | ✅ | Java: `LOGGING_STRUCTURED_FORMAT_CONSOLE: ecs`; Caddy: `log { format json }` in `deploy/Caddyfile`. PostgreSQL stays plain text, justified in [Containers](containers.md#summary) | `$C logs control caddy \| head` |

### Extended configuration

| Criterion | Status | Where | How to verify |
|---|---|---|---|
| Separate compose files for dev/test/prod | ✅ | `deploy/docker-compose.dev.yml`, `.test.yml`, `.prod.yml` over the base file ([Environments](environments.md)) | `docker compose -f deploy/docker-compose.yml -f deploy/docker-compose.<env>.yml config` |
| Override files | ✅ | Same files: each changes only what differs (`!override`, `!reset`) | Compare `config` output with and without the override |
| Secrets management | ✅ | Compose `secrets:` → `/run/secrets`; local source `deploy/.env`, production source files in `deploy/secrets/` ([Security](security.md#secrets)) | `$C exec control env \| grep -i password` prints nothing; `$C exec control ls /run/secrets` lists 4 files |
| Network policies | ✅ | Internal networks, one network per conversation; Caddy answers 404 for `/internal/**`; socket proxy allows only listed Docker API calls | [Architecture](architecture.md#containers-and-networks) lists the checks; `curl -k https://localhost/internal/v1/workers` → 404 |

### Monitoring and debugging

| Criterion | Status | Where | How to verify |
|---|---|---|---|
| Prometheus metrics | ◐ | Control Service and workers expose `/actuator/prometheus` (Micrometer) inside the Compose networks. No Prometheus server in the stack | `$C exec control wget -qO- http://127.0.0.1:8080/actuator/prometheus \| head` |
| Centralized logging | ◐ | All containers log to stdout as JSON lines, collected by Docker (json-file, rotated in production); no log aggregation service (Loki/ELK) | `$C logs -f` shows all services in one stream |
| Debug mode with debugger | ✅ | `deploy/docker-compose.dev.yml`: JDWP on 127.0.0.1:5005 (control), 5006 (worker), 5007 (Demo Target); `LTP_DEBUG_SUSPEND=y` waits for the debugger | Start the dev stack, attach IntelliJ "Remote JVM Debug" to `localhost:5005` |
| Performance metrics for containers | ✅ | [Metrics](metrics.md): build time, sizes, cold start, `docker stats` idle and under load | Commands in [Metrics → How to repeat](metrics.md#how-to-repeat) |

## Restrictions

| Must not | Status | How it is avoided | How to verify |
|---|---|---|---|
| Secrets in Dockerfile, images or commits | ✅ avoided | Docker secrets; `.env` and `deploy/secrets/*` in `.gitignore` and `.dockerignore`; no defaults in the repository | `git log -p \| grep -i -E 'password\s*[:=]'` shows only placeholders |
| `--privileged` without justification | ✅ avoided | No container is privileged; k6 runs with all capabilities dropped | `grep -rn privileged deploy/` |
| Default passwords in containers | ✅ avoided | Nothing starts without the secrets; `.env.example` holds placeholders | Start with an empty database and no `LTP_ADMIN_PASSWORD`: the Control Service stops with "No admin account exists"; without `POSTGRES_PASSWORD` the database is not created |
| Private images in public registries | ✅ avoided | Images go only to the project's own GHCR namespace; they hold no secrets | `.github/workflows/cd.yml` |
| Root without justification | ✅ avoided | Only socket-proxy runs as root (needs the root-owned Docker socket; internal network) ([Users](security.md#users)) | `docker compose top` / `exec … id` |
| `latest` tag in production | ✅ avoided | Production pulls `sha-<commit>` / `v*` tags | `grep -rn latest deploy/` |
| Hard-coded paths, URLs, configuration | ✅ avoided | Hosts, ports, URLs and limits are variables ([Environment variables](environment.md)) | Read `deploy/.env.example` |
| Stateful containers without volumes | ✅ avoided | All state in `pgdata`, `caddy-*`, `ltp-k6-io` | `$C down && $C up -d`: data kept |
| One container for everything | ✅ avoided | One process and role per container (7 containers + k6 per run) | `$C ps` |
| `node_modules`, `venv`, `.git` in the image | ✅ avoided | `.dockerignore`; web image contains only the built `dist` | `docker run --rm --entrypoint ls ltp/web:dev /srv` |
| Wrong layer order | ✅ avoided | See "Layers in the right order" | — |
| Packages installed at runtime | ✅ avoided | All `apk` in Dockerfiles; containers start the application only | Read the Dockerfiles' `ENTRYPOINT`s |
| Package cache left | ✅ avoided | `--no-cache`, cache mounts | See above |
| Images with known CVEs | ◐ | Our Java images: 0 known vulnerabilities; web: 2 HIGH inside the Caddy binary without a fixed release; third-party images: findings documented with mitigations ([Security](security.md#vulnerability-scan)) | `sh deploy/images.sh scan` |
| Missing `.dockerignore` | ✅ avoided | `.dockerignore` | — |
| Ignoring exit codes and signals | ✅ avoided | `exec` start command, graceful shutdown, worker reads k6's exit code | See "Graceful shutdown" |
| Logging to files | ✅ avoided | All logs to stdout/stderr | `$C exec control ls /app` has no log files |
| `COPY . .` without filtering | ✅ avoided | No `COPY . .`; each Dockerfile copies named paths; `.dockerignore` as a second filter | `grep -n 'COPY' */Dockerfile` |
| Several processes without a supervisor | ✅ avoided | One process per container | `$C top` |

## Presentation format

| Asked for | Where |
|---|---|
| Full `docker-compose.yml` with comments | [`deploy/docker-compose.yml`](../deploy/docker-compose.yml) and the override files |
| Diagram of the build pipeline and service interactions | [Architecture](architecture.md#build-and-delivery-pipeline), [Containers and networks](architecture.md#containers-and-networks) |
| Per image: purpose, base image and why, final size, optimizations | [Images](images.md) |
| Per container: role, ports, volumes, variables, health check, limits | [Containers](containers.md) |
| Metrics: build time, sizes before/after, cold start, runtime usage | [Metrics](metrics.md) |
