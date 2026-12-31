# Resource requirements

## Minimum and recommended host

| Setup | Containers | Minimum | Recommended |
|---|---|---|---|
| Core (`up -d`) | postgres, control, caddy | 2 vCPU, 2 GB RAM | 2 vCPU, 4 GB RAM |
| Demo (`--profile demo`), 2 workers | + socket-proxy, 2 workers, demo-target, 2 k6 during a run | 4 vCPU, 4 GB RAM | 4 vCPU, 8 GB RAM |
| Worker-only host (`--profile worker`) | socket-proxy, N workers, N k6 during a run | 1 vCPU + 1 per worker; 512 MB + 1 GB per worker | same |
| Disk | Images (about 1.5 GB for all, see below) + data | 10 GB | 20 GB (build cache, logs, database growth) |

How the minimum was found: the containers' measured peak memory (below) plus headroom for the host OS,
Docker and the JVM growing towards its limit. NFR-02 asks for the Control Service to handle 8 workers on
2 vCPU, so its CPU limit is 2. The recommended values let every container reach its memory limit at the
same time (the sum of the limits: core 1.8 GB; demo with 2 workers and 2 running k6 containers 4.8 GB).

Each k6 container takes what the administrator sets per worker (default 1 CPU, 512 MB; NFR-05), so a
worker host needs one free CPU per worker that runs at the same time.

## Limits set in Compose

| Container | CPU limit | Memory limit | Heap (75 %; control 50 %) |
|---|---|---|---|
| postgres | 1 | 512 MB | — |
| control | 2 | 1 GB | 512 MB |
| caddy | 1 | 256 MB | — |
| socket-proxy | 0.5 | 64 MB | — |
| worker (each) | 1 | 512 MB | 384 MB |
| demo-target | none (see [Containers](containers.md#demo-target--system-under-test)) | 1 GB | 768 MB |
| k6 (each, set by the worker) | admin setting, default 1 | admin setting, default 512 MB, no swap | — |

## Measured usage

Measured with `docker stats` on 2026-12-04 (Windows 11, Docker Desktop with Engine 29.9, WSL 2 VM with
12 CPUs and 15.5 GB RAM), Alpine-based images, demo profile with 2 workers: first at idle after start-up,
then every 2 s during a 60 s test at a constant 400 requests/s against the Demo Target
(`GET /products`), split over the 2 workers. The stack ran with the test override
([Environments](environments.md#test)), which keeps the database in memory, so PostgreSQL's numbers
include its data files (with a volume it used 85 MB idle and 90 MB under load).

| Container | Idle RAM | Idle CPU | Peak RAM under load | Peak CPU under load (100 % = 1 CPU) |
|---|---|---|---|---|
| postgres | 126 MB | 1 % | 145 MB | 9 % |
| control | 315 MB | 5 % | 331 MB | 30 % |
| caddy | 16 MB | 0 % | 15 MB | 3 % |
| socket-proxy | 26 MB | 0 % | 26 MB | 5 % |
| worker (each of 2) | 174 MB | 1 % | 187 MB | 21 % |
| demo-target | 177 MB | 0 % | 196 MB | 62 % |
| k6 (each of 2) | — | — | 21 MB | 45 % |
| **Total** | **≈ 1.0 GB** | **< 0.1 CPU** | **≈ 1.2 GB** | **≈ 2 CPUs** |

CPU peaks vary from run to run on a laptop: an earlier run of the same test (Ubuntu-based images) showed
the Control Service at 72 % and the Demo Target at 148 % (≈ 3 CPUs in total). The minimum host above
allows for the higher figure. Memory is stable within ±10 %. The core stack alone (postgres, control,
caddy) uses about 400–450 MB at idle.

## Cold start

`docker compose … --profile demo up -d --wait` on a machine that already has the images, with an empty
database (PostgreSQL initialises its data directory and Flyway applies all migrations):

| Step | Time |
|---|---|
| All 7 containers started and **healthy** | **45 s** (39 s in an earlier run) |
| …most of it the Control Service: JVM start, Flyway migrations, readiness | about 30 s |

With no images on the machine, add the time to download or build them (cold build of all images:
4 min 15 s, [Metrics](metrics.md#build-time)). NFR-09 asks for the whole stack in at most 15 minutes.
Step-by-step times and the graceful stop are in [Metrics](metrics.md#cold-start).

## Image sizes

| Image | Size |
|---|---|
| `ltp/java-base` (shared base of the three Java images) | 327 MB |
| `ltp/control` | 455 MB |
| `ltp/worker` | 417 MB |
| `ltp/demo-target` | 387 MB |
| `ltp/web` | 107 MB |
| `postgres:18.7-alpine` | 434 MB |
| `tecnativa/docker-socket-proxy:v0.5.0` | 66 MB |
| `grafana/k6:2.4.0` | 111 MB |

The three Java images share the 327 MB `ltp/java-base` layers, so together they take about 600 MB on
disk, not 1.26 GB. The sizes before optimization are in [Metrics](metrics.md#image-sizes-before-and-after-optimization).

## How to measure again

```sh
docker compose -f deploy/docker-compose.yml --profile demo up -d --wait   # cold start: time this
docker stats --no-stream                                                  # usage per container
docker image ls 'ltp/*'                                                   # sizes
docker system df -v                                                       # disk use, shared layers
```
