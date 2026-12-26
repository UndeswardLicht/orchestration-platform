# Errors

Every error of the API has the same shape, the right HTTP status, and a message a person can act on. This
page explains the shape, lists every kind of error with what to do about it, and shows how a client
should handle them.

## The error body

[RFC 9457](https://www.rfc-editor.org/rfc/rfc9457) problem details, `Content-Type: application/problem+json`
([ProblemDetail](../reference/data-models.md#problemdetail)):

```json
{
  "type": "about:blank",
  "title": "Bad Request",
  "status": 400,
  "detail": "Validation failed",
  "instance": "/api/v1/runs",
  "correlationId": "6e0e80ac-e8b0-4ec4-a360-e9832353feb4",
  "errors": [
    {"field": "targetUrl", "message": "host 'api.example.com' is added (target 2) but not verified yet. Publish its token as a file or DNS record and verify it on the Targets page."}
  ]
}
```

| Member | Present | Use it to |
|---|---|---|
| `status` | always | Branch your code (same as the HTTP status) |
| `title` | always | Log it; it is the standard name of the status |
| `detail` | always | Show it to the user: it says what happened and usually what to do |
| `type` | always, `about:blank` | Nothing yet; the status tells the kind of problem. A future version may add problem type URIs ([versioning](versioning.md)) |
| `instance` | always | The path that was called |
| `correlationId` | always | Report problems with it: it finds every log line of the request on every service |
| `errors` | validation errors (400) | Show each `message` next to its `field`; nested fields use dots (`profile.rate`) |
| `limit` | run limits (400) | `{name, value, requested}`: which administrator limit the run went over |

The `X-Correlation-Id` response header carries the same value as `correlationId`, on successful answers
too. Send your own (1–64 characters of `A–Z a–z 0–9 . _ -`) to tie the calls of one job together in the
logs; otherwise the server makes one.

**Security.** An error never reveals internals: no stack traces, SQL, class names or server paths. A 500
says only that something went wrong; the details are in the server log under its `correlationId`. A
failed sign-in says the same whether the login or the password was wrong.

## Status codes

| Status | Category | When | Retry? |
|---|---|---|---|
| 200 OK, 201 Created, 202 Accepted, 204 No Content | Success | 201 has a `Location` header; 202 means "started, not finished" (runs, cancel) | — |
| 400 Bad Request | Client: input | A field is missing or wrong, a value is out of range, unreadable JSON, a run over a limit | No: fix the request |
| 401 Unauthorized | Client: identity | Not signed in, the session expired (8 h idle) or ended because your role changed, wrong login or password | Sign in again, then repeat |
| 403 Forbidden | Client: permission | Your role does not allow the action, you are not the owner of the target, or the CSRF token is missing | No (role, owner); for CSRF: get the token and repeat |
| 404 Not Found | Client: identity of a resource | The id does not exist (or was deleted), or the path is unknown | No |
| 409 Conflict | State | The request is valid but the current state forbids it: a name is taken, too few free workers, the run already ended, the script changed meanwhile | After the state changes (see below) |
| 500 Internal Server Error | Server: bug | Never on purpose | Once is fine; if it repeats, report the `correlationId` |
| 503 Service Unavailable | Server: capacity | Too many live streams on this instance (more than 1000) | Yes, later; meanwhile poll the non-stream endpoint |

The worker protocol (`/internal/v1`) uses the same body and codes; its 401 means "register again".

## Error catalogue

Every refusal the API gives on purpose, with its `detail` (values in angle brackets vary) and the way out.

### 400: fix the request

| Where | `detail` / `errors` | What to do |
|---|---|---|
| Any body or query parameter | `Validation failed` + `errors[]` (`is required`, `must not be empty`, `must have at most 100 characters`, `must be at least 1`, `must be between 1 and 100`, …) | Correct each named field |
| Any body | `The request body could not be read: send JSON with the fields and types that the API reference lists.` | Send valid JSON with `Content-Type: application/json`; numbers as numbers |
| Any path id | `'id' in the address must be a whole number, but is '<abc>'` | Ids are numbers |
| `POST /api/v1/runs` | `errors[].field = targetUrl`: not a verified target / not http(s) | Verify the host ([tutorial step 3](tutorial-first-load-test.md#step-3-make-sure-the-target-is-verified)) |
| `POST /api/v1/runs` | `The run is longer than the limit of <30 min> …` + `limit` | Shorten the run, or ask an admin to raise `maxDurationSec` |
| `POST /api/v1/runs` | `The run asks for <2000> requests/s, more than the limit …` + `limit` | Lower the rate or the workers, or ask an admin to raise `maxRps` |
| `GET /api/v1/runs`, `GET /api/v1/admin/audit` | `errors[].field = page / size / scenarioId / status / verdict / action / actor / from / to`; a wrong type is named in words: `must be one of PENDING, PASS, …`, `must be a time in ISO-8601 with a zone, such as 2026-12-01T00:00:00Z`, `must be a whole number` | Use a value the message names; `to` must be after `from` |
| `GET /api/v1/scenarios/{id}/trend` | `errors[].field = last`: `must be between 1 and 100` / `must be a whole number` | Ask for 1 to 100 runs |
| `GET /api/v1/runs/compare` | `errors[].field = b`: `must be another run than 'a'` / `must be a run of the same scenario as 'a': run <a> is of '<name>', run <b> of '<name>'` | Pick two runs of one scenario (`GET /api/v1/runs?scenarioId=`) |

### 401: sign in

| `detail` | Meaning |
|---|---|
| `Sign in first.` | No session cookie, or the session timed out |
| `Your access has changed. Sign in again.` | An admin changed your role: every session of yours ended at once |
| `Invalid login or password` | Wrong credentials (`POST /api/v1/auth/login`); recorded in the audit log |

### 403: you may not

| `detail` | Meaning | What to do |
|---|---|---|
| `Missing or invalid CSRF token. Send the XSRF-TOKEN cookie value in the X-XSRF-TOKEN header.` | A change without the CSRF header | `GET /api/v1/auth/csrf`, then repeat with the header ([authentication](authentication.md#csrf-token)) |
| `Your role does not allow this action.` | A VIEWER tried a change, or a non-admin an admin operation | Ask an admin for the role |
| `Only the user who added host '<host>', or an administrator, may verify it.` (or `delete it`) | Targets belong to the user who added them | Ask that user or an admin |

### 404: no such thing

`No run with id <id>`, `No scenario with id <id>`, `Scenario <id> has no version <n>`, `No target with id
<id>`. Check the id; lists (`GET /api/v1/runs`, `/scenarios`, `/targets`) show the existing ones. An unknown
path also answers 404 (`No static resource …`): check the path against the [reference](../reference/README.md).

### 409: not now

| `detail` | What to do |
|---|---|
| `A scenario named '<name>' already exists` | Choose another name, or save a new version of that scenario |
| `Host '<host>' is already added (target <id>). …` | Use the existing target |
| `<n> workers were requested, but only <m> are free …` | Wait for runs to end (`GET /api/v1/workers`), or ask for fewer workers |
| `Run <id> has already ended (<status>); only a QUEUED or RUNNING run can be cancelled.` | Nothing: the run is over |
| `Your changes are based on version <n>, but version <m> is the latest. …` | Someone saved a newer version: load it, apply your change again, save with `basedOnVersion` set to it ([conventions](conventions.md#concurrent-changes)) |
| `A user with the login '<login>' already exists` | Choose another login |
| `'<login>' is the last admin and must keep the ADMIN role` | Make another user an admin first |
| `Scenario <id> already has a rule for <metric> <op>: rule <id> (…). Change that rule instead.` | `PUT` the existing rule (one rule per metric and direction) |
| `Rule <id> (…) is the last rule of scenario <id>, which has a baseline. …` | Add another rule first, or change this one: a scenario with a baseline keeps at least one rule |
| `Run <id> is still <status>; it can be compared once it has ended.` | Compare after the run ended (`GET /api/v1/runs/{id}`) |
| `Run <id> has no results to compare: no worker reported any seconds.` | Pick another run: this one ended before it measured anything |
| `The results of run <id> are still being computed; try again in a few seconds.` | Try again: the summary is stored a moment after the run ends |

### 5xx: not your fault

| `detail` | What to do |
|---|---|
| `Something went wrong on the server. If it happens again, report the correlationId of this answer.` | Retry once; if it repeats, report the `correlationId` |
| `Too many live streams are open (at most 1000). …` | Retry the stream later; poll `GET /api/v1/runs/{id}` or `/api/v1/live/overview` meanwhile |

## Why a run failed

A run that started can still fail later. That is not an error answer: the run's `status` is `FAILED` and
`failureReason` (on `GET /api/v1/runs/{id}` and in the live stream) says why, in words for people. The
texts are not a contract; the common ones:

| `failureReason` starts with | Meaning | What to do |
|---|---|---|
| `Not every worker started k6 within 30 s` | A worker did not start its part in time | Check the named workers (`GET /api/v1/workers`) and start again |
| `k6 on worker '<w>' (segment <i> of <n>) ended with exit code <c>` | k6 itself failed, e.g. a script error | The text says what the code means; `k6Errors` has k6's message and the script line. Fix the script |
| `Worker '<w>' could not run segment …` | The worker could not load the script or start k6, with the reason: Docker or the Control Service did not answer, the k6 image is missing, … | The script is not the cause: start the run again. If it repeats, an administrator checks the worker's log |
| `Worker '<w>' was lost (no heartbeat) …` | A worker died and no free worker took its part over within 30 s | Start again when enough workers are free |
| `The run did not end within …` | A worker never reported its end | Check the named workers |
| `The script sent a request to '<host>', which is not this run's verified target host …` | Egress control (T-06): k6 called another host, so the worker stopped it and the run was aborted. A redirect to another host counts too | Call only the run's target host (use `__ENV.BASE_URL`); for a redirect, start the run against the host it redirects to, or set `redirects: 0` in the script. Every case is in the audit log as `egress.violation` |

**Cancelled without a cancel call.** Deleting a target cancels the runs that load its host. Such a run ends as `CANCELLED`
with `cancelledWithTarget: true`, and `run.cancelledBy` is who deleted the target. Starting it again is refused until the host
is added and verified again.

**What k6 reported.** `k6Errors` (same places) holds the errors that k6 logged itself: each different message once with
its script line, the last 10, for example

```
ReferenceError: settings is not defined
  at script.js:2:11(11)
```

It is null when k6 logged none. A **COMPLETED** run can have it too: when a script throws, k6 gives up only that iteration
and ends normally, so the run did not fail, but its results may cover much less than the scenario describes. What a script
prints with `console.*` is not included, and a run that was cancelled gets no lines from the workers that were stopped. A
VIEWER sees every URL cut to its host (`http://shop.example/…`).

## Handling errors in a client

```js
const res = await fetch('/api/v1/runs', { method: 'POST', headers, body, credentials: 'include' })
if (!res.ok) {
  const problem = await res.json()            // application/problem+json
  switch (res.status) {
    case 400: showFieldErrors(problem.errors ?? []); break
    case 401: redirectToSignIn(); break
    case 403: problem.detail.startsWith('Missing or invalid CSRF') ? await refreshCsrfAndRetry() : showMessage(problem.detail); break
    case 409: showMessage(problem.detail); break   // state: tell the user, do not retry blindly
    default:  showMessage(`${problem.detail} (reference ${problem.correlationId})`)
  }
}
```

The web app does exactly this in `web/src/api/` ([frontend API notes](../../frontend/api.md)).

**Rules for scripts and CI jobs**

1. Treat 4xx as final unless the table says otherwise: repeating the same request gives the same answer.
2. Repeat on 401 only after signing in again; on 403 CSRF only after `GET /api/v1/auth/csrf`.
3. Retry 409 "too few free workers" and 503 with a pause (for example 10 s, 30 s, 60 s), not in a loop.
4. Retry a 500 at most once. Before retrying a `POST /api/v1/runs`, check whether the first one created
   the run ([idempotency](conventions.md#retries-and-idempotency)).
5. Always log `correlationId`.

How the server produces these answers: [backend/error-handling.md](../../backend/error-handling.md).
