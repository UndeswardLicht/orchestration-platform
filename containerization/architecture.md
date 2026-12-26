# Container architecture

## Containers and networks

Six networks, each joining only the containers that must talk to each other. Three of them are
`internal`: Docker gives them no route outside the host, so nothing on them can reach the internet or be
reached from outside.

```mermaid
flowchart LR
    user(["Browser / CI pipeline"])

    subgraph host["Docker host"]
        subgraph frontend["network: frontend"]
            caddy["<b>caddy</b><br/>ltp/web<br/>:80 :443"]
        end
        control["<b>control</b><br/>ltp/control<br/>:8080"]
        subgraph backend["network: backend (internal)"]
            postgres[("<b>postgres</b><br/>postgres:18.7-alpine<br/>:5432")]
        end
        subgraph workers["network: workers"]
            worker["<b>worker</b> × N<br/>ltp/worker<br/>:8081"]
        end
        subgraph dockerapi["network: docker-api (internal)"]
            proxy["<b>socket-proxy</b><br/>docker-socket-proxy<br/>:2375"]
        end
        subgraph k6net["network: ltp-k6"]
            k6["<b>k6</b> × N<br/>grafana/k6:2.4.0<br/>(one per run segment)"]
            demo["<b>demo-target</b><br/>ltp/demo-target<br/>:8090, :80 (verification file)"]
        end
        engine{{"Docker Engine<br/>/var/run/docker.sock"}}
    end

    user -- "HTTPS 443 (HTTP 80 → redirect)" --> caddy
    caddy -- "/api, /swagger-ui, SSE" --> control
    control -- "JDBC" --> postgres
    worker -- "register, heartbeat,<br/>metrics (HTTP)" --> control
    worker -- "Docker API subset" --> proxy
    proxy -- "read-only socket" --> engine
    engine -. "creates, starts, stops" .-> k6
    k6 -- "load (HTTP)" --> demo
    k6 -. "or any verified target" .-> ext(["External system under test"])
    control -. "ownership check: file on :443/:80<br/>(network targets, internal), or DNS TXT" .-> demo
    control -. "ownership check" .-> ext

    pgdata[("volume pgdata")] --- postgres
    caddydata[("volumes caddy-data,<br/>caddy-config")] --- caddy
    k6io[("volume ltp-k6-io")] --- worker
    k6io --- k6
```

`control` is on four networks (frontend, backend, workers, targets), so it is drawn between them.

| Network | Members | Internal | Why |
|---|---|---|---|
| `frontend` | caddy, control | no | Caddy forwards API calls to the Control Service. Needs the internet for Let's Encrypt certificates |
| `backend` | control, postgres | **yes** | Only the Control Service may reach the database. Caddy, workers and k6 cannot even resolve `postgres` |
| `workers` | control, worker | no | Workers register and report metrics. Not internal, because on a worker-only host the Control Service is on another machine (then [`docker-compose.experiment.yml`](../deploy/docker-compose.experiment.yml) publishes its port on the private address) |
| `docker-api` | worker, socket-proxy | **yes** | Only the worker reaches the filtered Docker API |
| `ltp-k6` | k6 containers, demo-target | no | Load traffic only. k6 must reach external targets too; it cannot reach the Control Service or the database |
| `targets` | control, demo-target (and the smoke test) | **yes** | Ownership check of the Demo Target (US-21): the Control Service fetches `http://demo-target/.well-known/ltp-verification/<token>` on port 80. The Demo Target still cannot open connections to the Control Service: it only answers |

Checked on the running stack (2026-12-04): `caddy` → `postgres:5432` fails (name not found), `worker` →
`postgres` blocked, `postgres` → internet blocked, `demo-target` → `control` blocked, `control` →
`postgres` works.

### Who talks to whom

| From | To | Protocol | What |
|---|---|---|---|
| Browser, CI | caddy :443 | HTTPS | UI files; `/api/**` and SSE live view forwarded to control |
| caddy | control :8080 | HTTP | Reverse proxy, without buffering (SSE). `/internal/**` (worker protocol) answers 404 from outside |
| control | postgres :5432 | JDBC | Data as `ltp_app`, migrations as `ltp_migrator` ([roles](../database/roles-and-access.md)) |
| worker | control :8080 | HTTP | `/internal/**`: registration, heartbeat every 2 s, per-second metrics |
| worker | socket-proxy :2375 | HTTP (Docker API) | Create, start, inspect, stop, remove k6 containers; pull the k6 image |
| socket-proxy | Docker Engine | Unix socket (read-only mount) | Only the allowed API paths pass |
| k6 | demo-target :8090 or external target | HTTP(S) | The load test itself |
| control | demo-target :80, or an external target :443 / :80 and DNS | HTTP(S), DNS | Ownership check (US-21): the token file at `/.well-known/ltp-verification/<token>` (no redirects, 5 s, at most 1 KB), or the TXT record `_ltp-challenge.<host>` |

## Start-up order

`depends_on` with `condition: service_healthy` makes each service wait until the one before it passes
its health check:

```mermaid
flowchart LR
    pg["postgres<br/>pg_isready"] --> ctl["control<br/>/actuator/health/readiness<br/>(Flyway migrations done)"] --> cad["caddy<br/>admin API"]
    sp["socket-proxy<br/>/_ping"] --> wk["worker × N<br/>/actuator/health"]
    dt["demo-target<br/>/actuator/health"]
```

Workers do not wait for the Control Service: on a worker-only host it is not part of the project. A
worker retries registration with back-off (1, 2, 4 … s) until the Control Service answers.

## Build and delivery pipeline

```mermaid
flowchart LR
    subgraph dev["Developer machine"]
        src["Repository<br/>(build context = root,<br/>filtered by .dockerignore)"]
        cb["deploy/images.sh build<br/>or docker compose build<br/>(java-base first)"]
    end
    subgraph ci["GitHub Actions (pipeline.yml)"]
        civ["Checks, build, tests,<br/>dependency scan"]
        cd["Package: java-base first,<br/>then 4 images (Buildx,<br/>GHA layer cache), Trivy"]
        dt["Deploy test stack on the runner<br/>pull + up --wait + smoke test"]
    end
    reg[("GHCR<br/>ghcr.io/&lt;owner&gt;/ltp/*<br/>tags sha-xxxxxxx, v1.2.3")]
    vm["Server (prepared)<br/>compose pull + up --wait,<br/>prune old LTP images"]

    src --> cb --> local["Local images<br/>ltp/*:dev"] --> prune["images.sh prune<br/>(keep newest N)"]
    src -- "push / PR" --> civ
    civ -- "push to main, tag v*" --> cd --> reg --> dt
    reg -.-> vm
```

Each service image build has the same two stages; the Java ones start their runtime stage from the
custom base `ltp/java-base` (details in [Images](images.md)):

```mermaid
flowchart LR
    subgraph s1["Stage 1: build (discarded)"]
        a["POM / package.json<br/>(rarely change)"] --> b["dependencies<br/>(BuildKit cache)"] --> c["sources<br/>(change often)"] --> d["mvn package → jar<br/>split into layers<br/>· npm run build → dist"]
    end
    subgraph s2["Stage 2: runtime (shipped)"]
        e["ltp/java-base or Caddy<br/>(JRE, security updates,<br/>non-root user)"] --> f["dependency layers"] --> g["application layer<br/>(< 2 MB)"]
    end
    d --> f
```

- CD pushes only immutable tags: `sha-<commit>` and release tags `v*`. The deploy steps run exactly the
  `sha-` tag the pipeline built; the server deploy then removes LTP images that no container uses any more
  ([`pipeline.yml`](../.github/workflows/pipeline.yml), [CI/CD](../cicd/README.md)).
- In CD the Java images get the base image as a build argument (`JAVA_BASE=ghcr.io/…/java-base:sha-…`),
  pushed one step earlier; locally Compose builds `ltp/java-base` first.
- The build cache of each image is kept in GitHub Actions (`cache-to: type=gha`), so CD rebuilds only the
  layers whose inputs changed.
