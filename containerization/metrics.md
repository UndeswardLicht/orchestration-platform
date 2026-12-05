# Metrics

All numbers measured on 2026-12-04 on the development machine: Windows 11, Docker Desktop (Engine 29.9,
BuildKit 0.34), WSL 2 VM with 12 CPUs and 15.5 GB RAM, linux/amd64 images. Sizes as `docker image ls`
reports them. How to repeat each measurement is at the end.

## Summary

| Metric | Result |
|---|---|
| Build, cold (nothing cached, base images downloaded) | **4 min 15 s** for all five images |
| Build, nothing changed | **33 s** for all five (4–8 s each: Compose/BuildKit start-up and cache check) |
| Build after a code change in one service | **24 s**; 1 of 11 image layers changes (1.1 MB) |
| Image sizes, before → after | Control Service **1.08 GB → 455 MB**; Web **817 MB → 107 MB** |
| Cold start of the whole stack (7 containers healthy) | **45 s** |
| Graceful stop of the whole stack | **3 s** |
| Memory at runtime, all containers | **≈ 1.0 GB idle, ≈ 1.2 GB** at 400 requests/s |

## Build time

Measured with [`deploy/images.sh build`](../deploy/images.sh), which builds the images one after the
other and prints the time of each.

| Image | Cold | Nothing changed | Code change in this image |
|---|---|---|---|
| `ltp/java-base` | 26 s | 4 s | — |
| `ltp/control` | 95 s | 7 s | 24 s |
| `ltp/worker` | 48 s | 8 s | — |
| `ltp/demo-target` | 35 s | 8 s | — |
| `ltp/web` | 50 s | 5 s | — |
| **Total** | **255 s** | **33 s** | |

- **Cold** = a brand-new BuildKit builder (`docker buildx create --driver docker-container`): no layer
  cache, no Maven or npm download cache, every base image pulled from Docker Hub. This is what a new
  machine or a clean CI runner sees. The Control Service is the slowest because its Maven build downloads
  most dependencies first; the worker and Demo Target reuse them.
- **Nothing changed** = the default builder, run a second time. Every layer comes from the cache; the
  time is Compose starting BuildKit and checking the build context.
- **Code change** = one line added to a Java file of the Control Service, then only that image rebuilt.
  Maven downloads nothing (BuildKit cache mount), compiles and packages; the image differs from the
  previous one in **1 of 11 layers** (the `application` layer, 1.13 MB). The libraries layer (66.5 MB)
  keeps its digest, so a push or pull after a code change moves about 1 MB.

For comparison, the naive single-stage Dockerfile below takes 70 s for the Control Service alone, and
every code change repeats all of it (its first step copies the whole repository).

## Image sizes before and after optimization

Four versions of the images, each built from the repository on the same day:

| Image | 0. Naive (one stage) | 1. Shared Dockerfile, Ubuntu JRE (until 4 Dec) | 2. One Dockerfile per service, Ubuntu JRE + updates | 3. Custom Alpine base `ltp/java-base` (now) |
|---|---|---|---|---|
| `ltp/control` | **1.08 GB** | 574 MB | 592 MB | **455 MB** |
| `ltp/worker` | — | 538 MB | 554 MB | **417 MB** |
| `ltp/demo-target` | — | 500 MB | 517 MB | **387 MB** |
| `ltp/web` | **817 MB** | 94 MB | 107 MB | **107 MB** |
| Three Java images on disk (shared base counted once) | — | ≈ 700 MB | ≈ 760 MB | **≈ 600 MB** |

What each step changed:

| Step | Change | Effect |
|---|---|---|
| 0 → 1 | Multi-stage build: Maven, JDK, sources and `~/.m2` stay in the build stage; runtime is a JRE | Control Service −50 % (1.08 GB → 574 MB). Web: Node, `node_modules` and sources replaced by Caddy + 2 MB of static files, −88 % (817 → 94 MB) |
| 1 → 2 | Security updates in the image (`apt-get upgrade`, `apk upgrade`); layered jar | +13–18 MB per image, on purpose: 2 CRITICAL and 3 HIGH vulnerabilities fewer, and a code change now replaces 1 MB instead of a 70 MB jar layer |
| 2 → 3 | Runtime from Ubuntu to Alpine, in a custom base image; BusyBox `wget` instead of `curl` | −130 to −140 MB per Java image (−23 %); no known vulnerability left in the Java images ([Security](security.md#vulnerability-scan)) |

The naive baselines (kept outside the repository, for this comparison only):

```dockerfile
# Control Service, naive: one stage, whole repository copied, JDK + Maven + ~/.m2 in the image, runs as root
FROM maven:3.9.16-eclipse-temurin-25-noble
WORKDIR /src
COPY . .
RUN mvn -B -q -pl control-service -am package -DskipTests
CMD ["java", "-jar", "control-service/target/control-service.jar"]

# Web, naive: one stage, Node + node_modules + sources, Vite preview server, runs as root
FROM node:24.22.3-alpine
WORKDIR /web
COPY web/ ./
RUN npm ci && npm run build
CMD ["npx", "vite", "preview", "--host", "0.0.0.0"]
```

## Cold start

`docker compose … up -d --wait` with all images present and an empty database (PostgreSQL creates its
data directory, the init script creates the roles, Flyway applies all migrations), test environment
(`docker-compose.test.yml`), demo profile:

| Step | Time after `up` |
|---|---|
| postgres, socket-proxy healthy | ≈ 5 s |
| control healthy (JVM start, migrations, readiness) | ≈ 35 s |
| workers, demo-target healthy | ≈ 40 s |
| caddy healthy → **whole stack ready** | **45 s** |

With the earlier Ubuntu images the same start took 39 s; the difference is within the run-to-run spread
on a laptop (JVM start-up dominates, not image size). Without images on the machine, add the cold build
(4 min 15 s) or the download. NFR-09 asks for at most 15 minutes from nothing to a running stack.

**Graceful stop:** `docker compose stop` of the whole stack takes **3 s**. Java services exit with code
143 (stopped by SIGTERM, shutdown hooks ran), the others with 0; no container had to be killed.

## Resource usage at runtime

`docker stats`, demo profile with 2 workers. Idle = after start-up, no test running. Load = peak over a
60-second test at a constant 400 requests/s against the Demo Target, split over the two workers
(36 samples). The test environment keeps the database in memory, so PostgreSQL's memory includes its data
files.

| Container | Limit | Idle RAM | Idle CPU | Peak RAM, load | Peak CPU, load (100 % = 1 CPU) |
|---|---|---|---|---|---|
| postgres | 1 CPU / 512 MB | 126 MB | 1 % | 145 MB | 9 % |
| control | 2 CPU / 1 GB | 315 MB | 5 % | 331 MB | 30 % |
| caddy | 1 CPU / 256 MB | 16 MB | 0 % | 15 MB | 3 % |
| socket-proxy | 0.5 CPU / 64 MB | 26 MB | 0 % | 26 MB | 5 % |
| worker (each of 2) | 1 CPU / 512 MB | 174 MB | 1 % | 187 MB | 21 % |
| demo-target | — / 1 GB | 177 MB | 0 % | 196 MB | 62 % |
| k6 (each of 2, created by the workers) | 1 CPU / 512 MB | — | — | 21 MB | 45 % |
| **Total** | | **≈ 1.0 GB** | | **≈ 1.2 GB** | **≈ 2 CPUs** |

Every container stays far below its memory limit; the limits leave room for longer tests and more data.
CPU peaks vary between runs on a laptop (an earlier run of the same test showed the Control Service at
72 % and the Demo Target at 148 %); memory is stable within ±10 %.

## How to repeat

```sh
# Build times and sizes
sh deploy/images.sh build              # warm (run twice to see "nothing changed")
docker buildx create --name cold --driver docker-container
BUILDX_BUILDER=cold LTP_VERSION=cold sh deploy/images.sh build   # cold; then: docker buildx rm cold
sh deploy/images.sh list

# Cold start, smoke test, stop
F="-f deploy/docker-compose.yml -f deploy/docker-compose.test.yml --profile demo"
time docker compose $F up -d --wait
docker compose $F run --rm smoke
time docker compose $F stop
docker stats --no-stream              # resource usage
docker compose $F down -v
```
