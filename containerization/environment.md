# Environment variables

Every setting of every container comes from a variable in `deploy/.env` (not in Git; template with
comments: [`deploy/.env.example`](../deploy/.env.example)). Compose passes each container only what it
needs, in one of two ways:

- **settings** as environment variables;
- **secrets** (marked 🔒 below) as Docker secrets: Compose writes the value into a file that is mounted
  only into the containers that need it, at `/run/secrets/<NAME>`. The value is not an environment
  variable of any container, so `docker inspect` and `/proc/<pid>/environ` do not show it. The Java
  services read these files as settings of the same name (`spring.config.import: configtree`), PostgreSQL
  and its init script through `*_FILE` variables. In production the values come from files in
  `deploy/secrets/` instead of `.env` ([Environments](environments.md#production)).

Nothing secret has a default anywhere in the repository: a container that needs a secret refuses to start
without it.

**Required** = the stack does not start without it. Defaults are those of the Compose file (or of the
application, where Compose does not set the variable).

## Compose-level (read by Compose itself)

| Variable | Default | Description |
|---|---|---|
| `LTP_IMAGE_PREFIX` | `ltp` | Registry and namespace of the LTP images. Local builds: `ltp`; a server: `ghcr.io/<owner>/ltp` |
| `LTP_VERSION` | `dev` | Image tag to run. A server uses `sha-<commit>` or `v1.2.3`, never `latest` |
| `LTP_WORKER_REPLICAS` | `2` | Number of worker containers (profiles `demo`, `worker`) |
| `LTP_HTTP_PORT` | `80` | Host port for HTTP (redirects to HTTPS) |
| `LTP_HTTPS_PORT` | `443` | Host port for HTTPS |
| `LTP_PRIVATE_IP` | `127.0.0.1` | Experiment override only: this machine's address in the private network, on which the Control Service (8080) and the Demo Target (80, 8090) are published |
| `LTP_DEV_DB_PORT` | `5432` | Dev override only: host port of PostgreSQL (localhost) |
| `LTP_DEBUG_SUSPEND` | `n` | Dev override only: `y` = Java services wait for a debugger before starting |
| `LTP_TEST_HTTPS_PORT` | `18443` | Test override only: host port of HTTPS (localhost) |
| `LTP_SECRETS_DIR` | `/run/secrets/` | Java services: where they read secret files (rarely changed) |

## postgres

| Variable | Default | Required | Description |
|---|---|---|---|
| `POSTGRES_DB` | `ltp` | | Database name; also used by `control` in its JDBC URL |
| `POSTGRES_USER` | `ltp` | | Superuser, for administration only; no service signs in with it |
| 🔒 `POSTGRES_PASSWORD` | — | **yes** (first start) | Superuser password; the image does not create the database without it. In the container: `POSTGRES_PASSWORD_FILE=/run/secrets/POSTGRES_PASSWORD` |
| 🔒 `LTP_DB_MIGRATOR_PASSWORD` | — | **yes** (first start) | Password of `ltp_migrator` (runs Flyway migrations), set by the init script (`LTP_DB_MIGRATOR_PASSWORD_FILE`) |
| 🔒 `LTP_DB_APP_PASSWORD` | — | **yes** (first start) | Password of `ltp_app` (the Control Service at run time) (`LTP_DB_APP_PASSWORD_FILE`) |
| 🔒 `LTP_DB_READONLY_PASSWORD` | — | **yes** (first start) | Password of `ltp_readonly` (reports, support) (`LTP_DB_READONLY_PASSWORD_FILE`) |

The passwords are applied when the data volume is created. To change one later, edit `deploy/.env` and
run the init script again ([roles and access](../database/roles-and-access.md)).

## control

| Variable | Value in Compose | Required | Description |
|---|---|---|---|
| `LTP_DB_URL` | `jdbc:postgresql://postgres:5432/${POSTGRES_DB}` | | JDBC URL of the database |
| `LTP_DB_USER` | `ltp_app` | | Database login for data access (not the superuser) |
| 🔒 `LTP_DB_PASSWORD` | secret from `LTP_DB_APP_PASSWORD` | **yes** | Its password |
| `LTP_DB_MIGRATOR_USER` | `ltp_migrator` | | Database login Flyway uses for migrations |
| 🔒 `LTP_DB_MIGRATOR_PASSWORD` | secret | **yes** | Its password |
| 🔒 `LTP_WORKER_REGISTRATION_TOKEN` | secret | **yes** | Shared secret; workers exchange it for a per-worker secret when they register. Same value on every host |
| `LTP_ADMIN_LOGIN` | `admin` | | Login of the first administrator, created on start if no admin exists |
| 🔒 `LTP_ADMIN_PASSWORD` | secret | **yes**, until an admin exists | That administrator's password (12 characters or more recommended; shorter ones log a warning) |
| `LTP_SESSION_TIMEOUT` | `8h` | | Sign-out after this much inactivity (`30m`, `8h`, `1d`) |
| `LTP_SECURE_COOKIES` | `true` | | Session and CSRF cookies only over HTTPS. `false` only for plain HTTP on a host other than localhost |
| `LTP_AUDIT_RETENTION` | `90d` | | Audit log entries older than this are deleted (at least `1d`) |
| `LTP_VERSION` | `dev` | | Version shown in the UI |
| `LOGGING_STRUCTURED_FORMAT_CONSOLE` | `ecs` | | Log format on stdout: JSON lines in Elastic Common Schema, with the request's `correlationId` (and `runId`, `segmentId`, `workerId` where known) as fields ([backend/logging.md](../backend/logging.md)). Remove for plain text when debugging |
| `LTP_ENVIRONMENT` | `local`; `test` in the test override, `production` in the production override | | Name of the environment in every JSON log line (`service.environment`), so logs of several stacks can be told apart in one log store |
| `JAVA_OPTS` | `-XX:MaxRAMPercentage=50` (image) | | JVM options; the heap is at most half of the container memory limit, because the JVM needs about 290 MB besides it |

## caddy

| Variable | Default | Required | Description |
|---|---|---|---|
| `LTP_DOMAIN` | `localhost` | | Address of the site. `localhost`: certificate from Caddy's local CA. A real domain (DNS pointing at the host, ports 80/443 open): automatic Let's Encrypt certificate |

## socket-proxy

Fixed in the Compose file, not in `.env`: they are a security boundary, and `SocketProxyTest` checks
exactly these values.

| Variable | Value | Description |
|---|---|---|
| `CONTAINERS` | `1` | Allow `/containers/**` (create, start, inspect, stop, remove, list) |
| `IMAGES` | `1` | Allow `/images/**` (inspect, pull the k6 image) |
| `POST` | `1` | Allow write requests for the allowed paths |
| `EVENTS` | `0` | Refuse the event stream |
| (all others) | `0` | exec, networks, volumes, build, swarm, info, … are refused |

## worker

| Variable | Value in Compose | Required | Description |
|---|---|---|---|
| `LTP_CONTROL_URL` | `http://control:8080` | | Where the Control Service is. On a worker-only host: `http://<control host>:8080` |
| 🔒 `LTP_WORKER_REGISTRATION_TOKEN` | secret | **yes** | Same value as on the Control Service |
| `LTP_VERSION` | `dev` | | Version the worker reports when it registers |
| `DOCKER_HOST` | `tcp://socket-proxy:2375` | | Docker API endpoint: the socket proxy, never the raw socket |
| `LTP_K6_IO_VOLUME` | `ltp-k6-io` | | Name of the volume the worker mounts into k6 containers |
| `LTP_K6_IO_DIR` | `/k6-io` | | Where that volume is mounted in the worker |
| `LTP_K6_NETWORK` | `ltp-k6` | | Docker network for k6 containers |
| `LOGGING_STRUCTURED_FORMAT_CONSOLE` | `ecs` | | JSON logs, as for `control` |
| `LTP_ENVIRONMENT` | `local` (test: `test`, production: `production`) | | As for `control` |
| `JAVA_OPTS` | `-XX:MaxRAMPercentage=75` (image) | | JVM options |
| `LTP_WORKER_NAME` | container host name | | Name shown in the UI |
| `LTP_K6_IMAGE` | `grafana/k6:2.4.0` (from `pom.xml`) | | k6 image; change only together with the pinned version |
| `LTP_K6_CPUS` | `1.0` | | k6 CPU limit if an assignment carries none (normally the admin setting is sent) |
| `LTP_K6_MEMORY_MB` | `512` | | k6 memory limit in MB, same rule |
| `LTP_METRICS_GRACE` | `500ms` | | How long after a second ends the worker waits for k6's samples of it before reporting that second |
| `LTP_RAW_ARCHIVE_DIR` | empty (off) | | Experiment mode: folder in which the worker keeps k6's complete output of every segment (gzip). Only the QA stack sets it (KPI-2); `LTP_QA_RAW_ARCHIVE_DIR=` switches it off there for KPI-3 |

The last six are not set in the Compose file; the defaults come from the application.

## demo-target

| Variable | Default | Required | Description |
|---|---|---|---|
| 🔒 `DEMO_ADMIN_TOKEN` | — | | Token for `/admin/**` (inject latency or errors). Empty switches the admin endpoints off |
| `DEMO_LATENCY_FACTOR` | `1.0` | | Start value: every response time × this factor |
| `DEMO_ERROR_RATE` | `0.0` | | Start value: share of requests answering 500 |
| `DEMO_VERIFICATION_PORT` | `0` (off); Compose sets `80` | | Second port that serves only `/.well-known/ltp-verification/<token>`, so the Demo Target can be verified like any host (US-21: the platform checks HTTPS on 443, then HTTP on 80). Tokens are published with `POST /admin/verification-tokens`. Port 80 inside the container needs the sysctl `net.ipv4.ip_unprivileged_port_start=0` the Compose file sets, because the image runs as a non-root user |
| `LOGGING_STRUCTURED_FORMAT_CONSOLE` | `ecs` | | JSON logs |
| `LTP_ENVIRONMENT` | `local` (test: `test`, production: `production`) | | As for `control` |
| `JAVA_OPTS` | `-XX:MaxRAMPercentage=75` (image) | | JVM options |

## Overriding other Spring settings

Any other Spring Boot property can be set as an environment variable in relaxed form, without a new
image, for example `SERVER_PORT=9090` or `LOGGING_LEVEL_DEV_LTP=DEBUG`. Ports in the Compose health checks
assume the defaults above.
