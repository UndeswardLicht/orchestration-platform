# Containers

All containers are defined in [`deploy/docker-compose.yml`](../deploy/docker-compose.yml) (project name
`ltp`), except the k6 containers, which the worker creates for each run. Every container has a restart
policy, a health check, resource limits and logs to stdout/stderr (no log files inside containers).
Passwords and tokens reach containers only as Docker secrets: files under `/run/secrets`, each mounted
only into the containers that need it ([Security](security.md#secrets)).

## Summary

| Container | Image | Profile | Host port | Internal port | Volumes | Secrets | Health check | CPU / RAM limit |
|---|---|---|---|---|---|---|---|---|
| `postgres` | `postgres:18.7-alpine` | always | — | 5432 | `pgdata`, init script (ro) | 4 database passwords | `pg_isready` every 5 s | 1 / 512 MB |
| `control` | `ltp/control` | always | — | 8080 | — | 2 DB passwords, worker token, admin password | `/actuator/health/readiness` every 10 s | 2 / 1 GB |
| `caddy` | `ltp/web` | always | **80, 443** | 80, 443 | `caddy-data`, `caddy-config` | — | admin API every 10 s | 1 / 256 MB |
| `socket-proxy` | `tecnativa/docker-socket-proxy:v0.5.0` | demo, worker | — | 2375 | Docker socket (ro) | — | `/_ping` every 10 s | 0.5 / 64 MB |
| `worker` (× `LTP_WORKER_REPLICAS`, default 2) | `ltp/worker` | demo, worker | — | 8081 | `ltp-k6-io` | worker token | `/actuator/health` every 10 s | 1 / 512 MB each |
| `demo-target` | `ltp/demo-target` | demo | — | 8090 | — | admin token | `/actuator/health` every 10 s | — / 1 GB |
| k6 (per run segment) | `grafana/k6:2.4.0` | started by a worker | — | — | `ltp-k6-io` | — | exit code, polled by the worker | admin setting, default 1 / 512 MB |

Common to all Compose services:

- **Restart policy** `unless-stopped`: Docker restarts a container that crashes or whose host reboots,
  but not one an operator stopped on purpose.
- **Logs** go to stdout/stderr and are read with `docker compose logs`. The three Java services write
  one JSON object per line (Elastic Common Schema, `LOGGING_STRUCTURED_FORMAT_CONSOLE=ecs`); Caddy
  writes its server log and an access log (one line per request) as JSON. PostgreSQL writes plain text:
  its JSON format (`log_destination=jsonlog`) works only with the logging collector, which writes log
  files inside the container — against the rule "stdout/stderr, not files". Its few lines (start,
  checkpoints, errors) stay readable with `docker compose logs postgres`.
- **Graceful shutdown.** `docker compose stop` sends SIGTERM (PostgreSQL: SIGINT). Every service handles
  it and exits on its own well within its `stop_grace_period`; Docker kills only after that. Measured:
  the whole demo stack stops in 2–3 s, Java services exit with code 143 (= stopped by SIGTERM), the others
  with 0.

---

## `postgres` — database

- **Role.** Stores everything: users, scenarios and versions, runs, segments, per-second metrics,
  baselines, audit log ([database documentation](../database/README.md)). Only the Control Service
  connects to it.
- **Ports.** 5432 inside the `backend` network only. Not published on the host; administrators use
  `docker compose exec postgres psql …`.
- **Volumes.**
  - `pgdata` → `/var/lib/postgresql`: all data. Survives `down`, restarts and image upgrades; removed
    only by `down -v`.
  - `./postgres/initdb` → `/docker-entrypoint-initdb.d` (read-only): creates the database roles on the
    first start ([roles](../database/roles-and-access.md)).
- **Environment.** `POSTGRES_DB`, `POSTGRES_USER`, and `*_FILE` variables that point at the secrets.
  See [Environment variables](environment.md#postgres).
- **Secrets.** `POSTGRES_PASSWORD` (superuser, administration only), `LTP_DB_MIGRATOR_PASSWORD`,
  `LTP_DB_APP_PASSWORD`, `LTP_DB_READONLY_PASSWORD` (login roles created by the init script).
- **Health check.** `pg_isready -U $POSTGRES_USER -d $POSTGRES_DB` every 5 s, timeout 3 s, 20 retries:
  healthy as soon as the server accepts connections. The Control Service waits for it.
- **Limits.** 1 CPU, 512 MB. Peak under a 400 requests/s test: 90 MB (145 MB with the data in memory,
  test environment), 6–9 % CPU.
- **Shutdown.** SIGINT ("fast" shutdown with a checkpoint), up to 30 s.

## `control` — Control Service

- **Role.** REST API, sign-in, scenarios, scheduler, aggregation of worker metrics, SSE live view, run
  history, regression detection, quality gate. Applies database migrations on start.
- **Ports.** 8080 on `frontend` (from Caddy), `backend` (to PostgreSQL) and `workers` (from workers). Not
  published; users reach it through Caddy. Also on `targets`, from where it fetches the verification file of
  the Demo Target (US-21); targets outside the host are checked over the default route of `frontend`.
- **Volumes.** None: all state is in PostgreSQL, so the container can be replaced at any time.
- **Environment.** Database URL and logins (`LTP_DB_URL`, `LTP_DB_USER`, `LTP_DB_MIGRATOR_USER`),
  `LTP_ADMIN_LOGIN`, `LTP_SESSION_TIMEOUT`, `LTP_SECURE_COOKIES`,
  `LTP_AUDIT_RETENTION`, `LTP_VERSION`, `LOGGING_STRUCTURED_FORMAT_CONSOLE`, `LTP_ENVIRONMENT`, `JAVA_OPTS`.
  See [Environment variables](environment.md#control).
- **Secrets.** `LTP_DB_PASSWORD`, `LTP_DB_MIGRATOR_PASSWORD`, `LTP_WORKER_REGISTRATION_TOKEN`,
  `LTP_ADMIN_PASSWORD`, read by Spring from `/run/secrets` (`spring.config.import: configtree`).
- **Health check.** `wget -qO /dev/null http://127.0.0.1:8080/actuator/health/readiness` every 10 s, timeout 3 s,
  12 retries, 30 s start period. *Readiness* (not just *liveness*) turns healthy only after Flyway has
  migrated the database and the application accepts traffic; Caddy starts only then.
- **Limits.** 2 CPUs (NFR-02: 8 workers at < 60 % of 2 vCPU), 1 GB (heap 50 % = 512 MB). Peak under a
  400 requests/s test with 2 workers: 314–331 MB, 30–72 % of one CPU (two runs). With 8 workers and 800 requests/s
  for 15 minutes: 755 MB, p95 33 % of the 2 CPUs ([NFR-02](../testing/experiments/README.md#nfr-02-capacity-of-the-control-service-30-dec-2026)).
- **Shutdown.** `server.shutdown: graceful`: stops accepting requests, finishes open ones for up to 30 s,
  closes the database pool. `stop_grace_period: 40s`.

## `caddy` — web UI and reverse proxy

- **Role.** The only container reachable from outside. Serves the UI, forwards the API, terminates TLS
  ([`Caddyfile`](../deploy/Caddyfile)).
- **Ports.** Host `${LTP_HTTP_PORT:-80}` → 80 (redirects to HTTPS), host `${LTP_HTTPS_PORT:-443}` → 443.
  Internal: 2019 (Caddy admin API, bound to localhost inside the container, used by the health check).
- **Volumes.**
  - `caddy-data` → `/data`: TLS certificates and private keys (Let's Encrypt or the local CA). Kept so
    certificates are not requested again on every start (Let's Encrypt has rate limits).
  - `caddy-config` → `/config`: Caddy's autosaved configuration.
- **Environment.** `LTP_DOMAIN`: the site address; `localhost` gives a local certificate, a real domain
  gets a Let's Encrypt certificate.
- **Health check.** `wget -qO /dev/null http://127.0.0.1:2019/config/` every 10 s, timeout 3 s,
  6 retries: the Caddy process runs and has loaded its configuration.
- **Limits.** 1 CPU, 256 MB. Peak under load: 15 MB.
- **Shutdown.** Caddy finishes open connections on SIGTERM; `stop_grace_period: 15s`.

## `socket-proxy` — filtered Docker API

- **Role.** Gives the workers only the Docker API calls they need (containers, images, POST) and refuses
  everything else (exec, networks, volumes, build, swarm, host info…). Workers never see the real Docker
  socket (risk R5). `SocketProxyTest` starts this container with the settings read from the Compose file
  and checks both what is allowed and what is refused.
- **Ports.** 2375 inside the internal `docker-api` network only.
- **Volumes.** `/var/run/docker.sock` → `/var/run/docker.sock`, **read-only** mount. (Read-only stops
  the socket file being replaced; the API filter is what limits what can be done through it.)
- **Environment.** `CONTAINERS=1`, `IMAGES=1`, `POST=1`, `EVENTS=0`; everything not switched on is
  refused.
- **Health check.** `wget -qO /dev/null http://127.0.0.1:2375/_ping` every 10 s: the proxy runs and
  reaches the Docker Engine. Workers wait for it (`condition: service_healthy`).
- **Limits.** 0.5 CPU, 64 MB. Peak under load: 25–26 MB.
- **Runs as root** inside the container: it needs read access to the Docker socket, which belongs to root
  on the host. It is reachable only from the worker, over an internal network.

## `worker` — Worker Service

- **Role.** Load generator node: registers, sends heartbeats every 2 s, runs its share of a test in a
  k6 container, reports per-second metrics. Several replicas (`LTP_WORKER_REPLICAS`).
- **Ports.** 8081 (actuator health only). Not published, and nothing connects to it: the worker always
  calls out.
- **Volumes.** `ltp-k6-io` → `/k6-io`: scripts the worker writes for k6 and results k6 writes back. The
  same named volume is mounted into every k6 container (host paths would differ between containers).
  Temporary files: each run's directory is deleted after the run.
- **Environment.** `LTP_CONTROL_URL`, `DOCKER_HOST`, `LTP_K6_IO_VOLUME`, `LTP_K6_IO_DIR`,
  `LTP_K6_NETWORK`, `LTP_VERSION`, `LOGGING_STRUCTURED_FORMAT_CONSOLE`, `LTP_ENVIRONMENT`, `JAVA_OPTS`, optional
  `LTP_K6_IMAGE`, `LTP_K6_CPUS`, `LTP_K6_MEMORY_MB`, `LTP_WORKER_NAME`, `LTP_METRICS_GRACE`.
  See [Environment variables](environment.md#worker).
- **Secrets.** `LTP_WORKER_REGISTRATION_TOKEN`.
- **Health check.** `wget -qO /dev/null http://127.0.0.1:8081/actuator/health` every 10 s, timeout 3 s,
  12 retries, 30 s start period.
- **Limits.** 1 CPU, 512 MB per replica. The worker only coordinates; the load itself runs in k6
  containers with their own limits. Peak under load: 187–189 MB, 21–31 % CPU.
- **Shutdown.** On SIGTERM it stops its k6 containers (about 3 s), deregisters (the worker shows OFFLINE
  at once) and exits. `stop_grace_period: 40s`.

## `demo-target` — system under test

- **Role.** A small shop API with configurable response times and error rate, for demos and the
  experiments. Only k6 calls it.
- **Ports.** 8090 inside the `ltp-k6` network. Not published; admin calls via
  `docker compose exec demo-target curl …`.
- **Volumes.** None (its settings are in memory and reset on restart by design).
- **Environment.** `DEMO_LATENCY_FACTOR`, `DEMO_ERROR_RATE`, `LOGGING_STRUCTURED_FORMAT_CONSOLE`, `LTP_ENVIRONMENT`,
  `JAVA_OPTS`. See [Environment variables](environment.md#demo-target).
- **Secrets.** `DEMO_ADMIN_TOKEN` (empty = admin endpoints off).
- **Health check.** `wget -qO /dev/null http://127.0.0.1:8090/actuator/health` every 10 s, timeout 3 s,
  12 retries, 30 s start period.
- **Limits.** 1 GB memory. **No CPU limit on purpose:** the experiments look for the load the platform
  can generate; a capped target would become the bottleneck and hide that. Peak at 400 requests/s: 196–295 MB,
  0.6–1.5 CPUs (two runs).
- **Shutdown.** Graceful, like the Control Service; `stop_grace_period: 40s`.

## k6 containers — created by the worker

Not in the Compose file: a worker creates one per run segment through the socket proxy and removes it
afterwards. A sweeper removes leftovers of a crashed worker.

- **Image** `grafana/k6:2.4.0` (from the parent `pom.xml`, `LTP_K6_IMAGE` to override).
- **Network** `ltp-k6` only, never the host network.
- **Volume** `ltp-k6-io`, the run's directory.
- **Limits** from the administrator's settings (UI → Settings), default 1 CPU and 512 MB (NFR-05),
  `PidsLimit=256`.
- **Hardening** read-only root file system with a `/tmp` tmpfs, all Linux capabilities dropped,
  `no-new-privileges`, not privileged, labels `ltp.*` for clean-up; `K6_AUTO_EXTENSION_RESOLUTION=false`
  (set by the worker, not configurable): k6 runs only the pinned image's binary and never fetches one for
  an extension a script imports (DEF-12)
  (details in [ADR-0007](../docs/decisions/0007-k6-runner-and-per-second-digests.md)).
- **Health** the worker polls the container state every 250 ms and reports k6's exit code to the
  Control Service, which decides the segment's result. A k6 that runs past its planned end plus a grace
  period is stopped.
- Peak under load: 21 MB, 31–45 % CPU each at 200 requests/s.

## Volumes

| Volume | Mounted in | Holds | Lifetime |
|---|---|---|---|
| `ltp_pgdata` | postgres | All application data | Persistent; delete only with `down -v` |
| `ltp_caddy-data` | caddy | TLS certificates and keys | Persistent |
| `ltp_caddy-config` | caddy | Caddy autosaved config | Persistent, can be recreated |
| `ltp-k6-io` (fixed name) | worker, every k6 container | Scripts and results of running segments | Temporary content; fixed name because the worker passes it to Docker by name |

No container keeps state outside a volume: `control`, `worker`, `demo-target` and `socket-proxy` can be
deleted and recreated at any time.
