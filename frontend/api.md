# API used by the web UI

The web UI uses the Control Service's REST API under `/api/v1` and two server-sent event streams. The full
reference with every field, status code and example is the OpenAPI description, served by the running
stack at `https://<host>/swagger-ui.html` (`/v3/api-docs` as JSON). This page lists what the UI calls and
how.

## Conventions

| Topic | Rule |
|---|---|
| Base URL | The page's own origin; Caddy (production) and Vite (development) forward `/api` to the Control Service |
| Format | JSON in and out; errors are `application/problem+json` (RFC 9457) |
| Authentication | Session cookie set by `POST /api/v1/auth/login`; sent with every call and every stream (`credentials: 'include'`) |
| CSRF | Every change (POST, PUT, PATCH, DELETE) sends the `XSRF-TOKEN` cookie's value as `X-XSRF-TOKEN`; the client adds it in a middleware |
| Types | `src/api/schema.d.ts`, generated from [`api-docs/reference/openapi.yaml`](../api-docs/reference/openapi.yaml) with `npm run api:gen`; the pipeline fails when it is out of date |
| Lists | `?page=0&size=20` → `{ "items": [...], "page": 0, "size": 20, "total": 57 }` |
| Tracing | Every answer carries `X-Correlation-Id`; error bodies carry the same `correlationId`, which the UI logs and shows in server-error toasts |

## Endpoints

| Method and path | Used by | Purpose |
|---|---|---|
| `GET /api/v1/auth/csrf` | `api/csrf.ts` | Get the CSRF cookie before the first change |
| `POST /api/v1/auth/login` | Login page | Sign in |
| `GET /api/v1/auth/me` | `RequireAuth`, header | Who is signed in (401: nobody) |
| `POST /api/v1/auth/logout` | Header | Sign out |
| `GET /api/v1/scenarios` | Scenarios, launch form | All scenarios with their latest version |
| `POST /api/v1/scenarios` | New scenario | Create a scenario with version 1 |
| `GET /api/v1/scenarios/{id}` | Scenario page | One scenario |
| `GET /api/v1/scenarios/{id}/versions` | Scenario page, launch form | Its versions |
| `GET /api/v1/scenarios/{id}/versions/{version}` | Scenario page | One version's script |
| `POST /api/v1/scenarios/{id}/versions` | Scenario page | Save a new version (409 if a newer one exists) |
| `GET /api/v1/runs?scenarioId=&status=&verdict=&from=&to=&page=&size=` | Runs, scenario page (run history), Targets (the tests that a delete cancels) | Runs, newest first, filtered by scenario, status, verdict and time, each with its verdict |
| `GET /api/v1/scenarios/{id}/trend?last=` | Scenario page (p95 trend) | The p95 of the last runs with verdict and what was set up differently, and the baseline |
| `GET /api/v1/runs/compare?a=&b=` | Compare runs | Both runs, each metric with the difference in % and its direction, warnings, the p95 of both per second |
| `POST /api/v1/runs` | Launch form | Start a run (202) |
| `GET /api/v1/runs/{id}` | Run page | The run, its segments, summary and verdict (with each rule's result) |
| `GET /api/v1/runs/{id}/metrics` | Run page | The run second by second |
| `POST /api/v1/runs/{id}/cancel` | Run page | Cancel a run (202) |
| `POST /api/v1/runs/{id}/baseline` | Run page | Make the run its scenario's baseline (Developer, Admin) |
| `GET /api/v1/scenarios/{id}/baselines` | Scenario page | The scenario's baseline and the ones it replaced |
| `GET /api/v1/scenarios/{id}/rules` | Scenario page | The scenario's threshold rules, oldest first |
| `POST /api/v1/scenarios/{id}/rules` | Scenario page | Add a rule (Developer, Admin; 400 names the fields, 409 a rule for this metric and direction exists) |
| `PUT /api/v1/scenarios/{id}/rules/{ruleId}` | Scenario page | Change a rule (Developer, Admin) |
| `DELETE /api/v1/scenarios/{id}/rules/{ruleId}` | Scenario page | Delete a rule (Developer, Admin; 409 for the last rule of a scenario with a baseline) |
| `GET /api/v1/runs/{id}/stream` | Run page | **SSE**: live status, seconds, summary and verdict; ends once the verdict is stored |
| `GET /api/v1/live/overview` | Live page | Active runs, worker counts, recent throughput |
| `GET /api/v1/live/overview/stream` | Live page | **SSE**: the same, pushed |
| `GET /api/v1/targets` | Targets, launch form | Targets and their verification state |
| `POST /api/v1/targets` | Targets | Add a host; the answer holds its token |
| `POST /api/v1/targets/{id}/verify` | Targets | Check the token now |
| `DELETE /api/v1/targets/{id}` | Targets | Remove a target; its active runs are cancelled |
| `GET /api/v1/workers` | Workers, launch form | Workers with status and resources |
| `GET /api/v1/settings/limits` | Settings, launch form | Run limits |
| `PUT /api/v1/settings/limits` | Settings | Change the limits (Admin) |
| `GET /api/v1/tokens` | API tokens | The user's own tokens: name, prefix, status, dates (Developer, Admin) |
| `POST /api/v1/tokens` | API tokens | Create a token; the answer holds the token once (`value`) |
| `DELETE /api/v1/tokens/{id}` | API tokens | Revoke one of the user's tokens |
| `GET /api/v1/admin/audit?action=&actor=&from=&to=&page=&size=` | Audit log | Audit entries (Admin) |
| `GET /api/v1/admin/audit/actions` | Audit log | Action names for the filter |

## Data schemas

The main types, as the UI names them (`*/api.ts`):

| Type | Fields (main ones) |
|---|---|
| `CurrentUser` | `id`, `login`, `role` (`ADMIN`, `DEVELOPER`, `VIEWER`) |
| `ScenarioSummary` / `ScenarioDetails` | `id`, `name`, `description`, latest version number, script hash and size |
| `StartRunRequest` | `scenarioId`, `scenarioVersion` (empty = latest), `targetUrl`, `profile`, `durationSec`, `workers` |
| `LoadProfile` | `{ "type": "constant-vus", "vus" }` or `{ "type": "constant-arrival-rate", "rate", "preAllocatedVus", "maxVus" }` |
| `RunSummary` | `id`, scenario name and version, `targetUrl`, `profile`, `durationSec`, `workers`, `status`, limits the run got, times |
| `RunDetails` | `run` (`RunSummary`), `segments` (each worker's share, state and metrics), `summary` (percentiles; `done` when final) |
| `ClusterSecond` | `second`, `workers`, `requests`, `failed`, `vus`, `p50`, `p95`, `p99`, `mean` (ms) |
| `TargetView` | `id`, `host`, `status`, token, DNS record and file URL to publish |
| `TokenView` / `CreatedToken` | `id`, `name`, `prefix`, `status` (`ACTIVE`, `EXPIRED`, `REVOKED`), `createdAt`, `expiresAt`, `lastUsedAt`, `revokedAt`; on creation also `value`, kept only in the page's state until "I have copied it" |
| `WorkerSummary` | `id`, `name`, `status`, `cpus`, `memMb`, `version`, `lastHeartbeatAt` |
| `Problem` | `type`, `title`, `status`, `detail`, `instance`, `errors` (`field`, `message`), `correlationId` |

## Examples

**Sign in**

```http
POST /api/v1/auth/login
X-XSRF-TOKEN: 3b5c…
Content-Type: application/json

{ "login": "admin", "password": "correct-horse-battery-staple" }
```

```http
200 OK
{ "id": 1, "login": "admin", "role": "ADMIN" }
```

**Start a run**

```http
POST /api/v1/runs
X-XSRF-TOKEN: 3b5c…
Content-Type: application/json

{
  "scenarioId": 12,
  "scenarioVersion": 3,
  "targetUrl": "http://demo-target:8090",
  "profile": { "type": "constant-vus", "vus": 200 },
  "durationSec": 120,
  "workers": 4
}
```

```http
202 Accepted
{ "runId": 481, "status": "QUEUED" }
```

**List runs**

```http
GET /api/v1/runs?status=RUNNING&page=0&size=20

200 OK
{
  "items": [
    { "id": 481, "scenarioName": "Checkout API", "scenarioVersion": 3, "targetUrl": "http://demo-target:8090",
      "profile": { "type": "constant-vus", "vus": 200 }, "durationSec": 120, "workers": 4, "status": "RUNNING" }
  ],
  "page": 0, "size": 20, "total": 1
}
```

**An error** (a field out of range)

```http
400 Bad Request
Content-Type: application/problem+json
X-Correlation-Id: 4f6c1b2e-0d1a-4c9e-9a51-2f0e3c7d8b61

{
  "type": "about:blank",
  "title": "Bad Request",
  "status": 400,
  "detail": "Validation failed",
  "instance": "/api/v1/runs",
  "correlationId": "4f6c1b2e-0d1a-4c9e-9a51-2f0e3c7d8b61",
  "errors": [{ "field": "workers", "message": "must be at least 1" }]
}
```

The forms show `errors[].message` next to the field named in `errors[].field`, as a sentence (`fieldMessage` in
`api/problem.ts`).

## Live streams (SSE)

| Stream | Events | What the UI does |
|---|---|---|
| `/api/v1/runs/{id}/stream` | `status` (the run as `RunDetails`), `second` (a new `ClusterSecond`), `second-updated` (a second with a late worker merged in), `summary` (final results) | Writes each event into the run's query cache; closes the stream after `summary` |
| `/api/v1/live/overview/stream` | `overview` (`LiveOverview`) | Replaces the overview in the cache |

The browser reconnects by itself and resumes with `Last-Event-ID`. If it gives up, `useEventStream` reopens
the stream after 2, 4, 8 and then every 15 s, and the page reads the data every 2 s until the stream is
back. A banner says when live data is unavailable.

## How errors are handled

See [error handling](architecture.md#error-handling): 401 → login page; 403, 5xx and no connection → toast;
404 → "not found" in the page; 400 and 409 → message at the form.
