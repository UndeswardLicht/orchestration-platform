# Container security

## Users

| Container | Runs as | Notes |
|---|---|---|
| control, worker, demo-target | `ltp` (uid 10001), `USER` in the base image `ltp/java-base` | No home directory, no login shell; the application files belong to root and are read-only for `ltp` |
| caddy | `caddy` (uid 101), `USER` in the Dockerfile | Owns only `/data` and `/config`. Binds 80/443 without root (Docker allows ports below 1024 inside containers) |
| postgres | `postgres` | The official entrypoint starts as root only to set data directory permissions, then switches user (`gosu`) |
| socket-proxy | root | Needs read access to the host's Docker socket, which belongs to root. Reachable only from the worker over an internal network; allows only the API calls the worker needs |
| k6 | uid 12345, the image's own non-root user | Plus read-only root file system, all capabilities dropped, `no-new-privileges`; `K6_AUTO_EXTENSION_RESOLUTION=false`, so k6 never downloads and runs another k6 binary for a script that imports an extension (DEF-12) |

No container uses `--privileged`, `network_mode: host`, extra capabilities or the PID/IPC namespace of
the host.

## Secrets

- **No secret is in a Dockerfile, an image, the Compose file or Git.** Passwords and tokens exist only in
  `deploy/.env`, which is listed in `.gitignore` and in `.dockerignore` (so it cannot reach a build
  context or an image layer either).
- **No default passwords.** `.env.example` holds placeholders (`change-me…`), and nothing in the
  repository falls back to a value when a secret is missing: the init script, the Control Service and
  the workers stop with a message instead. A forgotten secret cannot leave a host running with a known
  password.
- **Docker secrets, not environment variables.** Passwords and tokens reach containers as files in
  `/run/secrets` (Compose `secrets:`), so they are not in any container's environment: `docker inspect`,
  `docker compose config` of a running container and `/proc/<pid>/environ` do not show them, and a child
  process does not inherit them. Checked on the running stack: the Control Service's environment contains
  no password or token; `/run/secrets` holds exactly its four secrets.
- **Each container gets only the secrets it needs.** The Control Service gets the passwords of `ltp_app`
  and `ltp_migrator`, never the PostgreSQL superuser's; Caddy and the socket proxy get none; a worker
  gets only the registration token.

  | Secret | postgres | control | worker | demo-target |
  |---|---|---|---|---|
  | PostgreSQL superuser password | ✓ | | | |
  | `ltp_migrator` / `ltp_app` passwords | ✓ | ✓ | | |
  | `ltp_readonly` password | ✓ | | | |
  | Worker registration token | | ✓ | ✓ | |
  | First admin's password | | ✓ | | |
  | Demo Target admin token | | | | ✓ |
- **Where the values live.** Locally in `deploy/.env` (Compose turns them into secrets). On a server in
  files in `deploy/secrets/`, a folder only the deploy user can open; the files themselves are read-only for
  everyone, so the containers' own users can read their mounted copy (`docker-compose.prod.yml`,
  [`deploy/secrets/README.md`](../deploy/secrets/README.md)). Both are ignored by Git and by Docker builds.
- **Passwords at rest:** PostgreSQL stores role passwords as SCRAM-SHA-256 verifiers; user passwords are
  stored as bcrypt hashes by the application.
- CD reads registry and SSH credentials from GitHub secrets; the server keeps its own `deploy/.env`.

## Network isolation

Only Caddy publishes ports. The database and the Docker API proxy are on `internal` networks without a
route outside the host, and each network joins only the containers that must talk to each other
([Architecture](architecture.md#containers-and-networks)). The worker protocol `/internal/**` is
answered with 404 by Caddy, so it is reachable only on the `workers` network. The one exception, for the hours of the KPI-3
experiment, is the [experiment override](environments.md#experiment-separate-machines): it publishes the Control Service
on the machine's private address, behind the network's firewall, and every `/internal/**` call still needs a token.

## Image versions

Every image is pinned to an exact version: base images in the Dockerfiles
(`eclipse-temurin:25.0.5.1_2-jre-alpine-3.24` in `ltp/java-base`, `caddy:2.11.9-alpine`, `maven:3.9.16-…`, `node:24.22.3-alpine`)
and third-party images in Compose (`postgres:18.7-alpine`, `docker-socket-proxy:v0.5.0`, `k6:2.4.0`).
The custom base `ltp/java-base` has its own version tag (`25.0.5-1`: JRE version and
our revision). Our images are tagged `dev` locally and `sha-<commit>` / `v1.2.3` by CD; no image is tagged or run as
`latest`. Images are published only to the project's own GitHub Container Registry namespace.

## Vulnerability scan

Scanned with Trivy 0.76.2 on 2026-12-04 (vulnerability database of that day), all severities, OS
packages and Java/Go libraries:

```sh
sh deploy/images.sh scan          # HIGH and CRITICAL in all our images; all severities of one image:
docker run --rm -v /var/run/docker.sock:/var/run/docker.sock -v ltp-trivy-cache:/root/.cache/ \
  aquasec/trivy:0.76.2 image --scanners vuln ltp/control:dev
```

### Our images

"Before" = the first containerized version (shared Dockerfile, Ubuntu JRE, no updates in the image).
"After" = the current Alpine-based images.

| Image | Before (critical / high / medium) | After (critical / high / medium) | What was done |
|---|---|---|---|
| `ltp/java-base` | — | **0 / 0 / 0** | Alpine 3.24 JRE base with `apk upgrade` at build time |
| `ltp/control` | 0 / 0 / 50 | **0 / 0 / 0** | Runtime moved from Ubuntu to `ltp/java-base` (Alpine) |
| `ltp/worker` | **2** / 3 / 52 | **0 / 0 / 0** | Bouncy Castle 1.82 → 1.87 and Guava 33.4.8 → 33.8.0 (both pulled in by docker-java) pinned in the parent `pom.xml`; runtime on `ltp/java-base` |
| `ltp/demo-target` | 0 / 0 / 50 | **0 / 0 / 0** | Runtime on `ltp/java-base` |
| `ltp/web` | 0 / 9 / 18 | **0 / 2 / 7** | `apk upgrade` (OpenSSL, BusyBox and others) |

Trivy finds no known vulnerability of any severity in the Java images, neither in the Alpine packages
nor in the Java libraries. The MEDIUM findings of the Ubuntu-based versions were in Ubuntu packages with
no fixed version published; moving to Alpine removed those packages.

**Update, 24 December 2026.** The pipeline's scan of the jars found CVE-2026-118028 (critical) in Tomcat 11.0.27, which
Spring Boot 4.2.0 brings into all three services: `RewriteValve` rules marked `[F]`, `[G]` or `[R]` do not stop
processing. LTP configures no `RewriteValve`. Fixed by Spring Boot 4.2.1, which brings Tomcat 11.0.30; no version of
our own is pinned.

Two HIGH findings remain in `ltp/web`, both inside the Caddy binary itself:

| Finding | Library | Status |
|---|---|---|
| CVE-2026-78661 | `golang.org/x/net` 0.60.0 (fixed in 0.62.0) | Needs a Caddy release built with the fix; 2.11.9 is the newest one. Bump the base image when it appears |
| CVE-2026-116587 | `github.com/go-jose/go-jose/v3` 3.0.5 | No fixed version published |

### Third-party images (used unchanged)

| Image | Critical / high | Where | Mitigation |
|---|---|---|---|
| `postgres:18.7-alpine` | 1 / 39 | 14 high in Alpine packages (libxml2, OpenSSL, BusyBox); 1 critical and 25 high in `gosu`, built with an old Go runtime | Newest build of the newest 18.x release (checked 2026-12-04). `gosu` only switches user at start-up and handles no input. PostgreSQL is reachable only by the Control Service, on an internal network with no route outside |
| `tecnativa/docker-socket-proxy:v0.5.0` | 0 / 16 | Alpine packages (OpenSSL, PCRE2, musl, zlib) | Newest release. Reachable only by the worker, on an internal network |
| `grafana/k6:2.4.0` | 0 / 10 | Alpine packages | Newest release; pinned on purpose (risk R8). Runs with no capabilities, read-only file system, and only for the length of a test |

When these images publish rebuilt versions, raise the pinned tags and scan again. Wrapping them in our
own Dockerfiles only to run `apk upgrade` would give us images to maintain without fixing the
findings in `gosu` and Caddy, which are in the binaries.
