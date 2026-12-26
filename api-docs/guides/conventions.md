# API conventions

The rules every endpoint follows. They let a client handle all resources the same way.

## Paths and methods

- Base path `/api/v1` for clients and `/internal/v1` for workers. The `v1` is the major version
  ([versioning](versioning.md)).
- Resources are plural nouns in lower case, with hyphens between words: `/runs`, `/scenarios/{id}/versions`,
  `/settings/limits`. Ids are path segments: `/runs/{id}`.
- An action that is not plain create, read, update or delete is a `POST` to a sub-resource verb:
  `POST /runs/{id}/cancel`, `POST /targets/{id}/verify`.

| Method | Meaning | Success | Body of the answer |
|---|---|---|---|
| `GET` | Read; never changes anything | 200 | The resource, a list or a page |
| `POST` on a collection | Create | 201 + `Location` | The new resource |
| `POST` that starts work | Start something that goes on afterwards | 202 + `Location` | Its id and first status |
| `PUT` | Replace a whole settings resource | 200 | The new state |
| `PATCH` | Change one property (a user's role) | 200 | The new state |
| `DELETE` | Remove | 204 | none |

`Location` is a path relative to the server (`/api/v1/runs/481`).

## Names and JSON

| Item | Convention | Example |
|---|---|---|
| Fields | camelCase | `scenarioVersion`, `errorRate`, `maxDurationSec` |
| Units | In the name when not obvious | `durationSec`, `memMb`, `p95` (milliseconds, said in the field description) |
| Statuses and roles | UPPER_CASE enum values | `RUNNING`, `VERIFIED`, `DEVELOPER` |
| k6 terms | As k6 spells them | `constant-arrival-rate`, `preAllocatedVus` |
| Audit actions | `area.event` in snake case | `run.refused`, `auth.sign_in_failed` |
| operationIds | camelCase verb + noun | `listRuns`, `startRun`, `getScenarioVersion` |
| Schemas | PascalCase nouns | `RunSummary`, `ProblemDetail` |

- Bodies are JSON (`application/json`, UTF-8). Errors are `application/problem+json` ([errors](errors.md)).
  Live streams are `text/event-stream`, a script is `text/plain` on the worker protocol.
- Answers list every field of their schema; a field without a value is `null`, not left out. The
  [data models](../reference/data-models.md) mark which fields can be `null`.
- Unknown fields in a request are ignored, so an older client keeps working when fields are added.
- Numbers are JSON numbers. Ids are integers (64-bit); treat them as opaque.
- Text is trimmed where the field says so (logins, names, hosts); names are unique ignoring case.

## Dates and times

ISO-8601 in UTC with a `Z`: `2026-12-08T19:30:15Z`. Query parameters take the same form
(`from=2026-12-01T00:00:00Z`). Durations are whole seconds in fields named `…Sec`. Response times and
percentiles are milliseconds.

## Pagination

Lists that grow without bound are paged; the rest are short and come whole.

| Endpoint | Paged | `size` | Default | Order |
|---|---|---|---|---|
| `GET /api/v1/runs` | yes | 1–100 | 20 | Newest first |
| `GET /api/v1/admin/audit` | yes | 1–200 | 50 | Newest first |
| `GET /api/v1/scenarios`, `/targets`, `/workers`, `/users` | no, an array | — | — | By name or host |
| `GET /api/v1/scenarios/{id}/versions` | no, an array | — | — | Newest first |

Pages are numbered from 0 (`?page=0&size=20`). A page answers:

```json
{"items": [ ... ], "page": 0, "size": 20, "total": 57}
```

`total` counts the items on all pages: there are `ceil(total / size)` pages. A page past the end has
an empty `items`. Paging is by offset, so a run started while you page shifts the items by one; to read
a stable list, filter by time (`to=` on the audit log) or by status.

## Filtering

Filters are optional query parameters; several together must all match.

| Endpoint | Filters |
|---|---|
| `GET /api/v1/runs` | `scenarioId` (the runs of all its versions; an unknown id gives an empty page), `status` (`QUEUED`, `RUNNING`, `CANCELLING`, `COMPLETED`, `FAILED`, `CANCELLED`), `verdict` (`PENDING`, `PASS`, `WARN`, `FAIL`, `NO_BASELINE`, `ERROR`), `from` (inclusive), `to` (exclusive): when the run was requested |
| `GET /api/v1/admin/audit` | `action` (`GET /api/v1/admin/audit/actions` lists them), `actor` (login, ignoring case), `from` (inclusive), `to` (exclusive) |

A wrong value answers 400 with `errors[].field` naming the parameter.

## Live streams

`GET /api/v1/runs/{id}/stream` and `GET /api/v1/live/overview/stream` are
[server-sent events](https://html.spec.whatwg.org/multipage/server-sent-events.html): one long answer with
events in it. Browsers read them with `EventSource`; curl with `-N`.

| Rule | Value |
|---|---|
| First message | `retry: 2000`: reconnect after 2 s |
| Keep-alive | A comment line `:ping` every 15 s; ignore it |
| Lifetime | The server closes a stream after 30 min; the client reconnects |
| Resume | Run stream: events `second` have `id` = the epoch second. Reconnecting with `Last-Event-ID` replays only later seconds (`EventSource` does this by itself) |
| End | The run stream ends after the `summary` event; the overview stream does not end |
| Limit | 1000 open streams per Control Service; the next one gets 503 |
| Same data without a stream | `GET /api/v1/runs/{id}`, `GET /api/v1/runs/{id}/metrics`, `GET /api/v1/live/overview` |

The event names and their data: [Live](../reference/live.md). The OpenAPI document can describe only the
data of one event ([gaps](documentation-strategy.md#known-gaps)).

## Correlation IDs

Every answer has an `X-Correlation-Id` header; error bodies repeat it as `correlationId`. Send your own
(1–64 characters of `A–Z a–z 0–9 . _ -`) and the server uses it, otherwise it makes a UUID. Every log line
the request causes, on the Control Service and on the workers, carries it
([backend/logging.md](../../backend/logging.md)).

## Retries and idempotency

| Call | Idempotent | Safe to repeat after a network error |
|---|---|---|
| `GET` | yes | yes |
| `PUT /api/v1/settings/limits` | yes: the same body gives the same state | yes |
| `PATCH /api/v1/users/{id}` | yes | yes |
| `DELETE /api/v1/targets/{id}` | yes in effect: the second call answers 404. Its active runs are cancelled once | yes; treat 404 as done |
| `POST /api/v1/targets/{id}/verify`, `POST /api/v1/runs/{id}/cancel` | yes in effect: a verified target stays verified, an ended run answers 409 | yes |
| `POST /api/v1/scenarios`, `POST /api/v1/targets`, `POST /api/v1/users` | no, but a repeat answers 409 (the name exists) | yes; on 409 read the existing one |
| `POST /api/v1/scenarios/{id}/versions` | no, but a repeat answers 409 (`basedOnVersion` is old) | yes; on 409 check the latest version |
| `POST /api/v1/runs` | **no**: each call starts a new run | **no**: first look at `GET /api/v1/runs?status=QUEUED` (and `RUNNING`) for your run |

The API has no `Idempotency-Key` header, and none is planned: a start is a deliberate, audited action, and
a pipeline step that retries can find its run in the list first (decision of Sprint 4).

## Concurrent changes

Scenario versions never change once saved. To save a new version you send the version you started from
in `basedOnVersion`; if someone saved a newer one meanwhile, the save is refused:

```http
POST /api/v1/scenarios/12/versions
{"script": "...", "basedOnVersion": 1}

409 {"detail": "Your changes are based on version 1, but version 2 is the latest. Load it and apply your changes again.", ...}
```

Load the latest version (`GET /api/v1/scenarios/12`), apply your change to it, and save with
`basedOnVersion: 2`. No change is lost silently. Other resources have no versions: the last write wins
(only admins write settings and users).

## Limits

| Limit | Value | When exceeded |
|---|---|---|
| Requests per client | None: the API does not throttle clients | — |
| Run duration and rate | Set by an admin: `GET /api/v1/settings/limits` (`maxDurationSec`, `maxRps`) | 400 with `limit` |
| `durationSec` of a run | 1 s to 86 400 s, and the admin limit | 400 with `errors` |
| Free workers | As many as are `ONLINE` | 409 |
| Script size | 1 MB | 400 |
| Page size | 100 (runs), 200 (audit) | 400 |
| Live streams | 1000 per Control Service | 503 |
| Session | 8 h without a request | 401 |

The API sends no rate-limit headers; there is nothing to throttle yet ([gaps](documentation-strategy.md#known-gaps)).

## Cross-origin calls

The API and the web app share one origin behind Caddy. The API sends no CORS headers, so a browser page
of another origin cannot call it; scripts and CI jobs are not affected. The session cookie is
`SameSite=Lax` and changes need the CSRF header ([authentication](authentication.md#csrf-token)).
