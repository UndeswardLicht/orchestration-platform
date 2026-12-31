# Real-time analytics

LTP shows a running load test as it happens (US-09). Every second of the test, the workers' k6 samples
are merged into one cluster second, so p95 and p99 come from merged t-digests, never from averaged
percentiles. The server pushes that second to every open run page and to the live overview with no reload,
no button and no polling. When the connection is lost, the page says so and does not pass old values off
as current.

| | |
|---|---|
| Real event | A closed **cluster second** of a running test (requests, failures, VUs, p50/p95/p99 of all workers), plus run and worker status changes |
| Source | Workers send k6 measurements once a second (`POST /internal/v1/segments/{id}/metrics`) |
| Trigger | The commit of a worker batch: the second is merged at once and announced with PostgreSQL `NOTIFY` |
| Delivery | Server-Sent Events (`text/event-stream`) through Caddy, read by the browser's `EventSource` |
| Real-time means | The value is on screen **≤ 2 s (p95)** after the first worker reported that second (NFR-01) |
| Measured | p95 **1.16 s** on the public host over the internet, **0.97 s** on one laptop; each a 10-minute run on 4 workers, watched by 20 browser streams ([Measurements](#measurements)) |
| Try it | [Try it yourself](#try-it-yourself): a run in the QA environment, watched in the browser |
| Code | Backend module [`dev.ltp.control.live`](../control-service/src/main/java/dev/ltp/control/live); web [`src/live`](../web/src/live), [`src/runs/live.ts`](../web/src/runs/live.ts), [`LiveOverviewPage`](../web/src/pages/LiveOverviewPage.tsx) |

## Event path

```mermaid
flowchart LR
    subgraph W["Worker (×N)"]
        k6["k6<br/>JSON samples"] --> agg["SecondAggregator<br/>closes a second 0.5 s<br/>after its end"]
        agg --> rep["MetricsReporter<br/>batch every 1 s"]
    end
    subgraph C["Control Service"]
        ing["MetricsService<br/>INSERT metric_points<br/>(received_at)"]
        ia["IngestAggregation<br/>after commit"]
        tick["ClusterAggregator<br/>every 250 ms<br/>(safety net)"]
        cs["ClusterService<br/>closing rule, t-digest merge<br/>UPSERT run_metrics"]
        bus["LiveBus<br/>pg_notify('ltp_live', …)"]
        ent["LiveEntityListener<br/>run / segment / worker<br/>changes after commit"]
        lis["LiveListener<br/>LISTEN ltp_live"]
        proc["LiveProcessor<br/>reads the second,<br/>10 s window, overview"]
        hub["LiveHub<br/>subscribers, masking,<br/>per-client queue"]
    end
    db[("PostgreSQL")]
    caddy["Caddy<br/>flush_interval -1"]
    ui["Browser<br/>EventSource →<br/>React Query cache"]

    rep -- "HTTPS JSON" --> ing --> ia --> cs
    tick --> cs
    cs --> db
    cs --> bus
    ent --> bus
    bus -- NOTIFY --> db
    db -- notification --> lis --> proc
    proc -- "reads" --> db
    proc --> hub -- "SSE" --> caddy --> ui
```

1. **Source.** k6 writes every request as a JSON line. The worker tails the file, closes each whole second
   0.5 s after it ends (`LTP_METRICS_GRACE`) and sends the closed seconds about once per second: a t-digest,
   the request and failure counts, and the VUs.
2. **Ingestion.** `MetricsService` stores the batch in `metric_points` and stamps `received_at`. After the
   commit, `IngestAggregation` merges the run's seconds at once on a virtual thread, so nothing waits for a
   timer. `ClusterAggregator` also runs every 250 ms as a safety net (missed events, the 5 s deadline).
3. **Processing.** `ClusterService` writes a cluster second when **every segment has reported it**, or
   **1 s after the first report** of it, or **5 s after the second's end** at the latest. Then the
   digests are merged and the result is stored in `run_metrics`. A transaction-scoped advisory lock per run
   stops two instances, or ingest and timer, from merging the same run at once. A later report that
   changes a stored second rewrites it and is announced as `second-updated`.
4. **Signal.** In the same transaction, `LiveBus` sends `pg_notify('ltp_live', 'second:481:1764496815')`.
   PostgreSQL delivers it only after the commit, so a listener never sees a second that is not stored.
   Changes to runs, segments and worker status are announced the same way after their commit
   (Hibernate post-commit listeners).
5. **Delivery.** `LiveListener` holds one connection with `LISTEN ltp_live`. `LiveProcessor` reads the
   second once, together with each segment's share and the run's last 10 s (merged digests), whatever the
   number of viewers. It updates the in-memory overview and hands the event to `LiveHub`. Each subscriber
   has its own queue and virtual thread, so a slow browser never holds up the others.
6. **UI.** `useEventStream` opens `EventSource` with the session cookie. `status` and `summary` replace
   the run in the React Query cache, and `second` and `second-updated` go into its seconds. The tiles,
   charts, per-second table and segment list therefore update in place.

## What counts as real-time

A value is **real-time** when it is on screen **at most 2 s (p95) after the first worker reported that
second** (NFR-01: `receivedAt − workerReportedAt`). The live view also refreshes at least every 2 s while
a run is going (US-09).

Why 2 s:
- **The data has a one-second grain.** k6 measures per request, but percentiles are only meaningful per
  second over all workers. A faster cycle would show seconds that some workers have not reported yet, and
  their p95 would be wrong.
- **People act on it.** The operator watches for a rising p95 or error rate, then cancels the test or
  keeps it running. Two seconds is well within reaction time for that, and it is 5 times under the
  criterion's 10 s bound.
- **Waiting for the slowest worker.** The closing rule waits up to 1 s for the other workers after the
  first report. Without that wait, a second would be pushed with part of the cluster missing and then
  corrected, so the 1 s is spent on correctness.

What is **not** included in the 2 s: the 0.5 s grace on the worker and up to 1 s until its next batch.
Both happen before the server has any data. Counted from the end of a second, a value appears in about
1.5–3 s.

| Event | Typical delay | Why |
|---|---|---|
| `second` (live tiles, charts) | p50 0.70 s, p95 0.97 s after the first report (10-min run) | waits for all workers, at most 1 s |
| `status` (QUEUED → RUNNING → …) | right after the commit (not measured separately) | sent after commit by the entity listener, no waiting rule |
| `overview` | at most every 0.5 s while anything changes | coalesced, so many runs cost one push |
| Lost-connection notice | at once (browser `error`) | no timer involved |

## Formats

**Worker → Control Service** (`POST /internal/v1/segments/{segmentId}/metrics`, worker token, internal network only):

```json
{"attempt": 1, "seconds": [
  {"epochSecond": 1796032807, "digest": "AAAAAkAp…", "reqs": 412, "failed": 0, "vus": 100}]}
```

**PostgreSQL notification** on channel `ltp_live`. It carries ids only, never metric values or personal
data, and stays far below the 8 000-byte payload limit:

| Payload | Meaning |
|---|---|
| `second:{runId}:{epochSecond}` | a cluster second was written for the first time |
| `second-updated:{runId}:{epochSecond}` | a stored second was merged again after a late report |
| `run:{runId}` | the run or one of its segments changed |
| `summary:{runId}` | the final summary was stored |
| `workers` | a worker changed status (ONLINE, BUSY, LOST, OFFLINE) |

**Server → browser** (SSE, `retry: 2000`, a `:ping` comment every 15 s):

| Stream | Event | `id` | Data |
|---|---|---|---|
| `GET /api/v1/runs/{id}/stream` | `status` | – | the run as `GET /api/v1/runs/{id}` answers; on connect, and again at most every 5 s while seconds arrive |
| | `second` | epoch second | `LiveSecond`: the cluster second, each segment's share, `workerReportedAt`, `closedAt`, `emittedAt`, `last10s` |
| | `second-updated` | – | `LiveSecond` of a second written again |
| | `summary` | – | the run with its final summary; the stream ends |
| `GET /api/v1/live/overview/stream` | `overview` | – | `LiveOverview`: workers by status, active runs, last 10 s and 60 s, events/s, 60 s history |

Example `second` event:

```text
id: 1764496815
event: second
data: {"metrics": {"second": "2026-11-30T10:00:15Z", "workers": 4, "requests": 401, "failed": 1, "vus": 400,
       "p50": 38.0, "p95": 76.9, "p99": 290.4, "mean": 46.8},
       "segments": [{"index": 0, "requests": 101, "failed": 0}, …],
       "workerReportedAt": "2026-11-30T10:00:16.310Z", "closedAt": "2026-11-30T10:00:16.912Z",
       "emittedAt": "2026-11-30T10:00:16.925Z",
       "last10s": {"seconds": 10, "requests": 3990, "failed": 7, "rps": 399.0, "errorRate": 0.0018, "p95": 77.2}}
```

**Current state** (REST, the same values the streams push): `GET /api/v1/runs/{id}` (run, segments,
summary so far), `GET /api/v1/runs/{id}/metrics` (all cluster seconds) and `GET /api/v1/live/overview`.
A page reads these once, then the stream keeps them current. Every endpoint is documented with examples
in OpenAPI (`/swagger-ui`, tag **Live**).

## Layers

| Layer | Backend (`dev.ltp.control.live` unless noted) | Responsibility |
|---|---|---|
| Ingestion | `metrics.MetricsService`, `metrics.IngestAggregation`, `metrics.ClusterService`, `LiveBus`, `LiveEntityListener` | store the reports, merge closed seconds, announce changes after commit |
| Transport (in the database) | PostgreSQL `LISTEN/NOTIFY`, `LiveListener` | carry signals to every Control instance; reconnect and resync |
| Processing | `LiveProcessor`, `LiveQueries`, `LiveOverview`, `LiveSignal` | read each change once, build the 10 s window and the overview, drop duplicate signals |
| Delivery | `LiveHub`, `Subscriber`, `LiveEvent`, `LiveController` | streams, per-role masking, per-client queues, pings, limits, the current-state endpoint |
| Presentation (web) | `useEventStream`, `useRunLive`, `useLiveOverview`, `LiveStatus`, `LiveNow`, `LiveOverviewPage` | open, reconnect, merge into the cache, show freshness and loss |

The live module depends on the run, metrics and worker modules only through their services and the
database. Nothing outside it depends on the module except the two calls that send a signal.

## Technology choice

- **SSE, not WebSocket.** The data flows one way, from server to browser. SSE is plain HTTP, so it
  passes Caddy and the session cookie and CSRF rules unchanged. The browser reconnects by itself and
  resumes with `Last-Event-ID`. A WebSocket would need its own authentication handshake and
  reconnection code, for no gain.
- **PostgreSQL `LISTEN/NOTIFY`, not Kafka, Redis or in-process events.** The stack is one VM with
  PostgreSQL already in it, and every value is stored there before it is shown (the database is the
  source of truth). `NOTIFY` adds no service. It is transactional: a signal is delivered only if the data
  committed. It also reaches every Control instance, which in-process Spring events would not. Its limits
  are acceptable here: signals are small, and lost signals during a reconnect are covered by the resync
  and by `Last-Event-ID` replay from the database. Past a few thousand signals per second, Redis pub/sub
  or Kafka would be the next step. Only `LiveBus` and `LiveListener` would change.
- **Merge on ingest plus a 250 ms timer, not a 1 s cron.** Merging after each batch commit makes the
  delay depend on the workers, not on a schedule. The timer only covers the 1 s and 5 s deadlines and
  anything missed.
- **t-digest windows.** The 10 s and 60 s p95 values come from merging the stored per-second digests.
  Averaging percentiles would be wrong (the project's first rule).

## Windowed aggregates

- **Per run, last 10 s** (`last10s` in every `second` event): requests, failures, requests/s, error rate,
  and p95 from the 10 merged digests. These fill the run page's "Now" tiles.
- **Whole platform, last 10 s and 60 s** (`LiveOverview`): the same values over all running tests, plus a
  60-point history for the two charts on `/live`. The overview keeps 120 s of seconds in memory, and the
  p95 of a window is merged once per new second and then cached.
- **Throughput of the analytics itself:** `eventsPerSecond`, the signals processed per second over the
  last 10 s, shown on `/live`.

## Scaling

- **One read per change, any number of viewers.** A second is read from the database once and then
  written to every subscriber. Viewers cost memory and a socket each, but no queries.
- **Per-client isolation.** Every subscriber has a 1 024-event queue and its own virtual thread. A
  client that falls that far behind is disconnected and reconnects with `Last-Event-ID`, so it cannot
  slow down the rest. There are at most 1 000 streams per instance; above that the answer is
  `503 Service Unavailable`, and the page falls back to reading.
- **Several Control instances.** Each instance listens to the same channel and serves its own
  subscribers. The advisory lock lets only one of them merge a given run at a time.
- **Proxy.** Caddy serves HTTP/2, so a browser's streams share one connection; the measured run had 20 in
  one tab. `flush_interval -1` passes each event on at once. Caddy compresses the stream with zstd but
  flushes every event: the hop from server to browser measured p50 11 ms, p95 38 ms.
- **Coalescing.** The overview is pushed at most every 0.5 s, and repeated `status` events at most every
  5 s per run, so a busy cluster does not flood the browsers.

## Fault tolerance

| Failure | What happens |
|---|---|
| Browser loses the connection | `EventSource` reconnects after 2 s and sends `Last-Event-ID`; the server replays the missed seconds from the database. The page shows **"Live data is unavailable – reconnecting…"** meanwhile |
| Server refuses the stream (401, 404, 503) or is down | The page shows the same notice, reads the REST endpoint every 2 s (runs) or 5 s (overview), and reopens the stream after 2, 4, 8, then every 15 s |
| The `LISTEN` connection breaks | `LiveListener` reconnects with backoff (1 s doubling to 10 s), then **resyncs**: active runs, recent seconds and worker counts are read again |
| A worker reports late | The second is merged again and pushed as `second-updated`; the page replaces it |
| A worker batch arrives twice | The first copy of each second is kept; the merge is idempotent (`UPSERT`) |
| Ingest-triggered merge is missed | The 250 ms timer writes the second; it is closed at the latest 5 s after its end |
| Idle proxies close quiet connections | A `:ping` comment every 15 s; streams end after 30 min and the browser reopens them |
| Control Service stops | Every stream is completed; the browsers reconnect to the next instance |

## Security and masking

- **Same sign-in as the rest of the API.** The session cookie authenticates `EventSource`; every stream
  requires sign-in (covered by `AllEndpointsRequireSignInTests`). There is no CORS and no token in the
  URL. An unknown run answers 404.
- **Masking by role.** A **VIEWER** sees logins as `d***`, and target URLs without user info, query or
  fragment. This applies to the stream events and to the REST endpoints they mirror (`GET /runs`,
  `GET /runs/{id}`). The overview shows only the target's origin to every role. Developers and admins
  see full values, because they launch the tests.
- **Narrow channel.** `NOTIFY` payloads carry ids only. Metric values and logins never leave the
  database except through the authenticated, masked API. `/internal/*` (worker reports) is not routed
  by Caddy.

## Try it yourself

The QA environment ([testing/README.md](../testing/README.md#environment)) builds the stack from this
checkout with 4 workers and the demo target, as its own Compose project (`ltp-qa`), so other stacks are
not touched. Run the commands from the repository root, in Git Bash on Windows.

**Your own stack instead.** Start it with
`docker compose -f deploy/docker-compose.yml --profile demo up -d --build`. Open https://localhost and sign
in with `LTP_ADMIN_PASSWORD` from `deploy/.env`. It starts 2 workers, unless `LTP_WORKER_REPLICAS` says
otherwise, so start the run in step 3 on 2 workers. In the commands below, replace `sh testing/qa-env.sh compose` with
`docker compose -f deploy/docker-compose.yml --profile demo`, and leave out steps 8 and 9 (they belong to
the QA environment).

**The Demo Target must be a verified target** (US-21): runs against any other host are refused. The QA
environment verifies it when it starts (`sh testing/qa-env.sh verify` does it again). On your own stack,
do it once as `admin`: on **Targets**, add the host `demo-target`, copy the token from its card, publish it
on the Demo Target, and press **Verify now**; the card turns VERIFIED.

```sh
docker compose -f deploy/docker-compose.yml --profile demo exec demo-target sh -c 'wget -qO- --post-data= --header "X-Admin-Token: $(cat /run/secrets/DEMO_ADMIN_TOKEN)" "http://127.0.0.1:8090/admin/verification-tokens?token=<token>"'
```

**1. Start and sign in.**

```sh
sh testing/qa-env.sh up         # first build takes a few minutes
sh testing/qa-env.sh password   # the admin password
```

Open https://localhost:18543, accept the self-signed certificate, and sign in as `admin`.

**2. Open the live overview.** Click **Live** in the menu. It shows a green **LIVE** badge, Workers 4 and
Active runs 0. Keep this tab open.

**3. Start a run.** Under **Scenarios**, create a scenario with this script:

```js
import http from 'k6/http';
export default function () { http.get(__ENV.BASE_URL + '/'); }
```

Start it with target `http://demo-target:8090`, 4 workers, 40 VUs and a duration of 5 minutes.

**4. Watch it update without reloading.**
- **Run page:** the status goes from QUEUED to RUNNING. The **Now** tiles (Requests/s, p95, Error rate,
  VUs) change every second, with "sent 0.x s after the first worker reported it" under them, and the
  charts grow second by second.
- **Live overview tab:** the run appears with a link, and the tiles and both charts fill up.
- **Raw events:** in DevTools → Network, filter on `stream`, open the request and its **EventStream**
  tab. `second` arrives about once a second, `status` every 5 s, and `overview` about every 0.5 s.

**5. Make the target slower and watch p95 rise.** The admin token is read inside the container and is
never printed:

```sh
sh testing/qa-env.sh compose exec demo-target sh -c 'wget -qO- --post-data= --header "X-Admin-Token: $(cat /run/secrets/DEMO_ADMIN_TOKEN)" "http://127.0.0.1:8090/admin/latency?factor=5"'
```

The p95 tile and chart go up within a couple of seconds. To undo it, run the same command with
`/admin/reset` in place of `/admin/latency?factor=5`.

**6. Lose the connection.**
- **In the browser:** set DevTools → Network throttling to **Offline**. The orange **"Live data is
  unavailable"** alert appears. Set it back to **No throttling**: the LIVE badge returns, and the missed
  seconds are replayed, so the chart has no gap.
- **On the server:** stop the Control Service briefly and start it again. Keep the pause under about 10 s,
  or the workers may be marked LOST when it comes back.

  ```sh
  sh testing/qa-env.sh compose stop control
  sh testing/qa-env.sh compose start control
  ```

**7. Check masking for viewers.** As admin, run this in the browser console. It creates a viewer and
prints `201`:

```js
await fetch('/api/v1/users', { method: 'POST', headers: { 'Content-Type': 'application/json',
  'X-XSRF-TOKEN': decodeURIComponent(document.cookie.match(/XSRF-TOKEN=([^;]+)/)[1]) },
  body: JSON.stringify({ login: 'vera', email: 'vera@example.org', password: 'a-long-initial-password', role: 'VIEWER' }) }).then(r => r.status)
```

Sign in as `vera` in a private window. The run page and the overview show the starter as `a***`
instead of `admin`.

**8. Measure instead of watching** (a 1-minute run, 20 streams; see [Measurements](#measurements)):

```sh
cd web && node ../analytics/measure-latency.mjs 20 60
```

**9. Tear it down.** This removes only the `ltp-qa` stack and its data:

```sh
sh testing/qa-env.sh down
```

## Measurements

[`measure-latency.mjs`](measure-latency.mjs) starts a run on 4 workers in the QA environment
([testing/README.md](../testing/README.md#environment)). It watches the run in Chromium through Caddy,
with 20 `EventSource` streams plus the overview stream, and records `receivedAt` for every event. The
samples are in [`results/`](results).

```sh
sh testing/qa-env.sh up
cd web && node ../analytics/measure-latency.mjs 20 600   # clients, run seconds
```

On the public host the same script needs its address and the admin password; type the password, never put it into a command. The host
must have 4 workers ([how to add them for the measurement](../deploy/server/README.md#operating-it)):

```sh
export LTP_URL=https://<host>; read -rsp 'Admin password: ' LTP_ADMIN_PASSWORD; export LTP_ADMIN_PASSWORD
cd web && node ../analytics/measure-latency.mjs 20 600; unset LTP_ADMIN_PASSWORD
```

The server and the browser then have different clocks. The script compares them every 30 s and corrects the delays; the largest possible error
(`clock.errorMs`) is added before the result is judged. Since 31 Dec 2026 the load is a constant 200 requests/s (before: 20 VUs without a
pause), so that the load itself does not fill the VM, and NFR-01 counts as met only if the run completed and at least 99 % of the seconds arrived.

### On the public host (31 Dec 2026)

One run of 10 minutes on the Google Cloud VM (`e2-standard-4`, 4 workers for the measurement), watched over the internet from a laptop.
File: [`latency-2026-12-31T14-56-49-046Z.json`](results/latency-2026-12-31T14-56-49-046Z.json).

| | p50 | p95 | max |
|---|---|---|---|
| **Worker → browser** (NFR-01: p95 ≤ 2 s) | 807 ms | **1 156 ms** | 1 753 ms |
| Server (first report → `emittedAt`) | 641 ms | 988 ms | 1 076 ms |
| Transport (`emittedAt` → browser) | 122 ms | 358 ms | 728 ms |

**NFR-01 is met**, also with the largest clock error added (1 156 + 37 = 1 193 ms). 12 060 samples: each of the 20 streams got all 603 seconds, none
connected again, and no single value was above 2 s.

- **The clocks were 0.4 s apart.** 20 comparisons gave 400–408 ms, so the correction is stable. Without it the delays would have looked 0.4 s longer.
- **The internet adds about 0.1 s** (0.36 s at p95) to the closing rule, which is still most of the delay.
- **Late reports are rare:** 8 of 603 seconds were sent again as `second-updated`. 10 seconds were first pushed with fewer than 4 workers: 5 at the start and
  end, 5 during the run.
- **Limits:** one run, one viewer location, and workers on the same VM as the platform. 20 streams are not hundreds of viewers.

### On one laptop (6 Dec 2026)

Results (2026-12-06, QA environment on one Docker Desktop host, 4 workers, 20 VUs, demo target):

| | 10-min run (NFR-01 check) | 60 s smoke run |
|---|---|---|
| Samples (`second` events × clients) | 12 080 | 1 280 |
| **Worker → browser** p50 / p95 / max | 696 / **972** / 1 223 ms | 433 / 1 110 / 1 276 ms |
| Server (first report → `emittedAt`) p50 / p95 / max | 682 / 947 / 1 204 ms | 420 / 1 038 / 1 233 ms |
| Transport (`emittedAt` → browser) p50 / p95 / max | 11 / 38 / 147 ms | 14 / 49 / 120 ms |
| Streams opened / summary received | 20 / yes | 20 / yes |
| `second-updated` per client | 4 in 604 seconds | 0 |
| Seconds pushed with fewer than 4 workers | 9 (start and end of the run) | 6 |
| Overview pushes, gap p50 / p95 / max | 836, 585 / 1 013 / 1 090 ms | 94, 598 / 1 015 / 1 542 ms |
| Stream headers | `text/event-stream`, `zstd`, `no-cache` | same |
| **NFR-01 (p95 ≤ 2 s)** | **met** | met |

How to read it:
- **Almost all of the delay is the closing rule.** The server waits until every worker has reported a
  second, which takes up to 1 s after the first report. The hop through Caddy to the browser adds about
  10 ms, so compression does not buffer the stream.
- **The median depends on how the workers' batches line up.** Each worker sends once a second on its own
  clock, so a second waits for the last of the 4 to report. In the long run that typically took about
  0.7 s (p50), and in the short run 0.4 s. The 1 s deadline caps the wait either way: the maximum was
  1.23 s, and p95 stayed under 1.1 s in both runs.
- **Late reports are rare.** 4 of 604 seconds were written again after a late report and pushed as
  `second-updated`. Seconds with fewer than 4 workers occur only while k6 starts and stops on the
  workers.
- **Limits of the check.** One host, so the browser and the containers share a clock. 20 streams in
  one browser is not a fan-out load test of hundreds of viewers.

## Tests

| What | Where |
|---|---|
| Closing rule: written once every worker reported, 1 s after the first report, 5 s after the end | `run/ClusterApiTests` |
| Stream: status, replay after `Last-Event-ID`, a malformed id, summary ends the stream, 404, masking, overview for every role | `run/LiveStreamApiTests` |
| A pushed second reaches a subscriber within 2 s; the summary ends the stream | `run/LivePushTests` |
| Signal encoding, overview windows, subscriber queue and overflow, masking rules | `live/LiveSignalTest`, `live/LiveOverviewTest`, `live/SubscriberTest`, `run/RunMaskingTest` |
| Stream hook: connecting, live, reconnecting, unavailable with backoff, close | `web/src/live/useEventStream.test.ts` |
| Run page: tiles from pushed seconds with no re-read, `second-updated`, `status`, `summary`, the unavailable notice and its fallback | `web/src/pages/RunPage.live.test.tsx` |
| Overview page: values, pushes without re-reading, the notice, an idle platform | `web/src/pages/LiveOverviewPage.test.tsx` |
| End to end at 360/768/1280 px: overview, a run's "Now" tiles, losing and regaining the stream, a refused stream; no overflow, WCAG 2 AA (axe) | `web/e2e/live.spec.ts`, `web/e2e/responsive.spec.ts` |

## Criteria

| Criterion | Where it is met |
|---|---|
| A real event type in near real time | Cluster seconds of a running test, run and worker status ([Event path](#event-path)) |
| Event path from source to UI documented | [Event path](#event-path), [Formats](#formats) |
| What counts as real-time, target delay and its reasoning | [What counts as real-time](#what-counts-as-real-time): ≤ 2 s p95 |
| Event source and transfer format | [Formats](#formats) |
| Backend receives in real time (SSE) | `LiveController`, `LiveHub` |
| Processing as events arrive | `IngestAggregation` (after commit), `LiveListener` → `LiveProcessor` |
| Endpoint for the current state | `GET /api/v1/live/overview`, `GET /api/v1/runs/{id}`, `GET /api/v1/runs/{id}/metrics` |
| Logic in its own module | `dev.ltp.control.live` ([Layers](#layers)) |
| UI updates without reload | Run page and `/live`, through `EventSource` and the query cache |
| "Data unavailable" message when the connection is lost | `LiveStatus`: an alert that says so and what the page does meanwhile |
| Not manual, button, reload or polling only | Pushed by the server; reading happens only as a fallback while the stream is down |
| Not cron only | Merge on each worker batch's commit; the timer is a safety net |
| Not plain SQL without a stream or subscription | `LISTEN/NOTIFY` subscription |
| No static or simulated data | Real k6 measurements from the workers (the e2e tests fake the server, not the product) |
| Delay over 10 s justified | Not needed: the measured p95 is under 2 s |
| Layered architecture (maximum) | [Layers](#layers) |
| Technology justification (maximum) | [Technology choice](#technology-choice) |
| Scaling (maximum) | [Scaling](#scaling) |
| Security and masking (maximum) | [Security and masking](#security-and-masking) |
| Windowed aggregates (maximum) | [Windowed aggregates](#windowed-aggregates) |
| Fault tolerance (maximum) | [Fault tolerance](#fault-tolerance) |
| Low latency for many clients (maximum) | Partly: one read per change and per-client queues; measured with 20 streams, not under heavy fan-out load |
