# Images

Five images are built from this repository: a shared Java runtime base and one image per service, each
from its own Dockerfile. The service images use a **multi-stage build**: the first stage has the build
tools (JDK and Maven, or Node and npm) and is thrown away; the image that runs contains only the runtime
and the built application.

Sizes are as reported by `docker image ls` on 2026-12-04 (Docker 29.9, linux/amd64). How they shrank
step by step is in [Metrics](metrics.md#image-sizes-before-and-after-optimization).

| Image | Dockerfile | Runtime based on | Size | Limit |
|---|---|---|---|---|
| `ltp/java-base:25.0.5-1` | [`docker/java-base/Dockerfile`](../docker/java-base/Dockerfile) | `eclipse-temurin:25.0.5.1_2-jre-alpine-3.24` | 327 MB | — |
| `ltp/control` | [`control-service/Dockerfile`](../control-service/Dockerfile) | `ltp/java-base` | 455 MB | < 1 GB |
| `ltp/worker` | [`worker-service/Dockerfile`](../worker-service/Dockerfile) | `ltp/java-base` | 417 MB | < 1 GB |
| `ltp/demo-target` | [`demo-target/Dockerfile`](../demo-target/Dockerfile) | `ltp/java-base` | 387 MB | < 1 GB |
| `ltp/web` | [`web/Dockerfile`](../web/Dockerfile) | `caddy:2.11.9-alpine` | 107 MB | < 500 MB |

The three Java images share the base layers (327 MB), which are stored and downloaded once. What each
service image adds on top is small:

| Layer added by the service image | control | worker | demo-target | web |
|---|---|---|---|---|
| Service-specific setup | — | `/k6-io` mount point (0 MB) | `curl` (4.5 MB) | `apk upgrade`, user (8.5 MB) |
| Third-party libraries (`dependencies`) | 66.5 MB | 47.3 MB | 27.7 MB | — |
| Spring Boot loader | 0.7 MB | 0.7 MB | 0.7 MB | — |
| Our code (`application`) | 1.1 MB | 0.3 MB | 0.2 MB | 2 MB UI files + Caddyfile |

## `ltp/java-base` — custom base image

**Purpose.** Everything the three Java services have in common, set up once: the Java 25 runtime,
current Alpine security fixes, the non-root user `ltp` (uid 10001), the working directory `/app`, the
JVM options and the start command. A service Dockerfile then only adds its application layers and its
port, so the three stay short and identical where they should be, and a security fix in the base is made
in one place.

**Base: `eclipse-temurin:25.0.5.1_2-jre-alpine-3.24`.** Why:

- **JRE, not JDK:** no compiler, `jshell` or `jdb` in production; smaller, and fewer tools for an
  attacker.
- **Eclipse Temurin** is the most widely used OpenJDK build, with a TCK-certified Java 25 and quick
  security releases; the same distribution the CI uses (`actions/setup-java` with `temurin`).
- **Alpine** (pinned to 3.24): the smallest official Temurin variant — the Java images are 120–140 MB
  smaller than on Ubuntu ([Metrics](metrics.md#image-sizes-before-and-after-optimization)) — and BusyBox
  `wget` is already there for the health checks, so no `curl` is installed. Temurin publishes and tests
  the Alpine (musl) build for x64 and arm64. Risk checked: the whole stack runs on it end to end, the
  smoke test and a 60-second load test pass ([Environments](environments.md#test)).
- **Not distroless:** distroless images have no shell, so the health checks and `exec java $JAVA_OPTS`
  would need replacing; Alpine already meets the size limits with a shell for operations.

**How it is built.** Compose builds it first, automatically: the service builds name it as an
additional build context (`ltp/java-base:25.0.5-1: service:java-base`), so `docker compose build` or
`up --build` works on a fresh clone with no extra step. The `java-base` service has the profile
`build-only`, so `up` never starts it. By hand: `docker build -t ltp/java-base:25.0.5-1 docker/java-base`.

**Versioning.** Tag = Java version + revision of the Dockerfile (`25.0.5-1`). A change to the base gets
a new revision in its tag and in `JAVA_BASE` of the three service Dockerfiles; an existing tag is never
rebuilt with different content.

**Optimizations:** `apk upgrade --no-cache` (fixes without a package index left behind); no extra
packages; one `RUN` for all setup (one layer, 8.9 MB).

## `ltp/control` — Control Service

**Purpose.** The brain of the platform: REST API and OpenAPI docs, sign-in and sessions, scenarios and
versions, the run scheduler, aggregation of worker metrics (merged t-digests), live view over SSE, run
history, regression detection, quality gate, audit log. On start it applies the Flyway migrations.

**Stage 1 — build:** `maven:3.9.16-eclipse-temurin-25-noble`. Maven and JDK 25 in one official image;
same Java version as the runtime, so the bytecode matches. (Its Ubuntu base does not matter: nothing of
this stage except the built classes reaches the image.)

**Stage 2 — runtime:** `ltp/java-base` (above).

**Optimizations:**

- Multi-stage: Maven, the JDK, sources and the `~/.m2` repository never reach the final image.
- POMs are copied before sources, so dependency resolution is reused while only code changes.
- `RUN --mount=type=cache,target=/root/.m2`: downloaded dependencies stay in a BuildKit cache between
  builds and are never part of a layer.
- The Spring Boot fat jar is **split into layers** (`java -Djarmode=tools … extract --layers`) and copied
  in four steps: third-party libraries → Spring Boot loader → snapshot libraries → our code. A code change
  replaces only the last layer (about 1 MB) instead of a 70 MB jar; pushes and pulls send only that.
- Unpacked classes also start a little faster than a nested jar.
- Only the modules this image needs are copied (`common/`, `control-service/`), never `COPY . .`.

**Runs as** `ltp` (uid 10001, from the base), no home directory, no login shell. The application files
belong to root, so the process cannot change its own code.

**Port:** `EXPOSE 8080`. **JVM:** `JAVA_OPTS="-XX:MaxRAMPercentage=50"` (the base has 75), so the heap
follows the container memory limit (512 MB of a 1 GB limit) and leaves room for the rest of the JVM (about 290 MB). **Start:** `exec java …` (from the base), so
Java is PID 1 and receives SIGTERM itself (graceful shutdown).

## `ltp/worker` — Worker Service

**Purpose.** A load generator node. It registers with the Control Service, sends heartbeats, receives
run segments, starts each segment as a resource-limited `grafana/k6` container through the Docker socket
proxy, reads k6's JSON output, and sends per-second metrics (t-digests) back. Run as many replicas as
needed (`LTP_WORKER_REPLICAS`).

**Base images:** same as `ltp/control`.

**Optimizations:** same as `ltp/control`. Specific to the worker:

- Creates the mount point `/k6-io` for the volume shared with its k6 containers (sticky bit `1777`: k6
  runs as another user and writes results there, but nobody can delete another user's files). The only
  step that needs root; the image switches back to `ltp` right after.
- No Docker CLI and no Docker socket in the image: the worker talks to the Docker API over HTTP
  (docker-java) to the socket proxy.
- Library versions with known vulnerabilities (Guava, Bouncy Castle, both pulled in by docker-java) are
  raised in the parent [`pom.xml`](../pom.xml) ([Security](security.md#vulnerability-scan)).

**Port:** `EXPOSE 8081` (actuator health only; nothing calls the worker).

## `ltp/demo-target` — Demo Target

**Purpose.** The system under test for demos and the thesis experiments: a small shop API whose response
times follow a configurable log-normal model, with admin endpoints to add latency or errors while a test
runs (to show regression detection).

**Base images:** same as `ltp/control`. Adds `curl` (4.5 MB) for the admin calls by hand
(`docker compose exec demo-target curl …`); the health check itself uses `wget`.

**Optimizations:** same as `ltp/control`; it does not use `common/`, so only its own module is copied.

**Port:** `EXPOSE 8090`, reached only by k6 containers on the `ltp-k6` network; not published on the host.

## `ltp/web` — Web UI and reverse proxy

**Purpose.** The only public entry point. Caddy serves the React single-page app, forwards `/api`,
Swagger UI and health to the Control Service (without buffering, so SSE events arrive at once), hides the
worker protocol (`/internal/**` → 404), compresses responses, writes a JSON access log and terminates TLS.
With a real domain in `LTP_DOMAIN` it gets a Let's Encrypt certificate automatically; for `localhost` it
uses its own local CA.

**Stage 1 — build:** `node:24.22.3-alpine`. Node 24 LTS, same version as the CI; Alpine is enough to run
`npm ci` and Vite, and keeps the build stage small.

**Stage 2 — runtime:** `caddy:2.11.9-alpine`. Why:

- One static binary that is both a web server and a reverse proxy, with automatic HTTPS. Nginx would need
  a separate certificate tool (certbot) and more configuration.
- Alpine is the smallest official Caddy variant (92 MB with Caddy itself).
- Configuration is one short [`Caddyfile`](../deploy/Caddyfile), baked into the image.

**Optimizations:**

- Multi-stage: Node, `node_modules` (hundreds of MB) and the TypeScript sources stay in stage 1; only
  the built `dist/` (2 MB) is copied.
- `package.json` and `package-lock.json` before the sources: `npm ci` is reused until a dependency
  changes. The npm cache is a BuildKit cache mount, never a layer.
- `apk upgrade --no-cache` applies Alpine security fixes without keeping a package index.

**Runs as** the user `caddy` (uid 101), who owns `/data` and `/config`. No root is needed for ports 80
and 443: Docker sets `net.ipv4.ip_unprivileged_port_start=0` inside containers.
**Ports:** `EXPOSE 80 443 443/udp` (HTTP, HTTPS, HTTP/3).

## Third-party images (used as published)

| Image | Used for | Why this image |
|---|---|---|
| `postgres:18.7-alpine` | The database | Official image; same version as the integration tests (Testcontainers); Alpine variant is the smaller one. Runs PostgreSQL as the `postgres` user (the entrypoint starts as root only to fix data directory permissions, then switches). Reads its password from a Docker secret (`POSTGRES_PASSWORD_FILE`). |
| `tecnativa/docker-socket-proxy:v0.5.0` | Filtered Docker API for the workers | HAProxy in front of the Docker socket that allows only the API paths we switch on. The usual way to give a container Docker access without the full socket. |
| `grafana/k6:2.4.0` | Load generator, one container per run segment | The official k6 image, pinned (risk R8: k6 output formats change between versions). Started by the worker, not by Compose. Version set in the parent `pom.xml` (`k6.image`). |
| `curlimages/curl:8.23.0` | Smoke test in the test environment only | Official curl image, 20 MB; runs [`deploy/smoke/smoke.sh`](../deploy/smoke/smoke.sh). |

## Layer caching strategy

The order of instructions in every Dockerfile follows how often things change:

| Order | Content | Changes when | Cached how |
|---|---|---|---|
| 1 | Base image (`ltp/java-base`, Caddy) | We raise its pinned tag or revision | Docker layer cache; one copy shared by the three Java images |
| 2 | `pom.xml` files / `package*.json` | A dependency is added or upgraded | Layer cache |
| 3 | Dependency download | Same as 2 | BuildKit cache mount (`/root/.m2`, `/root/.npm`): survives even when layer 2 changes, so only new artifacts are downloaded |
| 4 | Sources | Every code change | — |
| 5 | Compile, package, split jar | Every code change | — |
| 6 | Runtime layers: libraries → loader → snapshots → our code | Only the layers whose files changed | Identical layers keep their digest, so they are reused locally and not pushed or pulled again |

Results (measured, [Metrics](metrics.md#build-time)):

- Nothing changed: every layer is reused; the build only checks the cache.
- A code change rebuilds steps 4–6 of one image; Maven downloads nothing; the new image differs from the
  previous one only in its last layer (about 1 MB).
- In CD, Buildx stores the cache per image in GitHub Actions (`cache-from/cache-to: type=gha`).

## `.dockerignore`

The build context of every image is the repository root, because the Maven reactor needs the parent
`pom.xml` and `common/`. [`.dockerignore`](../.dockerignore) keeps out:

- secrets: `deploy/.env`, `deploy/secrets/` and any other `.env` file (only `.env.example` may pass);
- build output and dependencies, which are rebuilt inside the image: `target/`, `node_modules/`,
  `web/dist/`, test reports;
- `.git/`, `.github/`, IDE files, logs;
- folders no image uses: `docs/`, `database/`, `experiments/`, `containerization/`, Markdown files.

The Dockerfiles never use `COPY . .`; they copy named paths only, so even a file missing from
`.dockerignore` cannot end up in an image by accident.

## Building

[`deploy/images.sh`](../deploy/images.sh) is the build pipeline for a developer machine or a server
(Linux, macOS, Git Bash on Windows):

```sh
sh deploy/images.sh build             # java-base, then every service image; prints the time of each
sh deploy/images.sh build --no-cache  # the same without the layer cache
sh deploy/images.sh list              # LTP images with tag, size, age
sh deploy/images.sh prune 3           # delete old versions, keep the 3 newest of each image
sh deploy/images.sh scan              # Trivy scan (HIGH, CRITICAL) of every LTP image
LTP_VERSION=1.2.0 sh deploy/images.sh build   # a versioned build
```

`prune` only touches images with the label `org.opencontainers.image.source` of this repository, never
other images on the machine, and keeps any version a container still uses. In CD the same clean-up runs
on the server after each deploy ([`pipeline.yml`](../.github/workflows/pipeline.yml), job `deploy-production`).

Plain Compose builds the same images: `docker compose -f deploy/docker-compose.yml --profile demo build`.

## Decision history

- Until 2026-12-04 the three Java images shared one root `Dockerfile` with a `MODULE` build argument
  ([ADR-0002](../docs/decisions/0002-one-dockerfile-for-java-modules.md)). It was split into one Dockerfile
  per service so that each image declares its own port and keeps settings only one service needs (the
  worker's `/k6-io`) out of the others.
- The same day, what the three had in common moved into the custom base `ltp/java-base`, and the runtime
  moved from Ubuntu (`jre-noble`) to Alpine (`jre-alpine-3.24`).
