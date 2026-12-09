# Changelog

Every released version of the LTP API, newest first. The format follows
[Keep a Changelog 1.1](https://keepachangelog.com/en/1.1.0/); versions follow
[semantic versioning](https://semver.org/) as described in [versioning](guides/versioning.md). The
version is `info.version` of [`reference/openapi.yaml`](reference/openapi.yaml); the path carries its
major version (`/api/v1`). Story ids (US-xx) name the requirement a change implements.

## [Unreleased]

Nothing yet.

## Planned

Not built yet. Each item is a minor version (additions only) unless it says otherwise.

| Item | Story | API change |
|---|---|---|
| API tokens | US-24 | `POST/GET/DELETE /api/v1/tokens`; `Authorization: Bearer <token>` on `/api/v1` as an alternative to the session (no CSRF needed with a token) |
| Start a run from CI | US-15 | `POST /api/v1/runs` with a token; `source: CI` and the CI job's metadata on the run |
| Baselines | US-11 | `POST /api/v1/runs/{id}/baseline`; `baseline` flag on runs |
| Threshold rules | US-12 | `/api/v1/scenarios/{id}/rules`: limits relative to the baseline (p95 + 10 %, error rate) |
| Verdicts and the quality gate | US-13, US-16 | `verdict` (`PASS`, `FAIL`, `INCONCLUSIVE`) on runs; `GET /api/v1/runs/{id}/verdict` for pipelines |
| Run history filters | US-18 | More filters on `GET /api/v1/runs`: scenario, target, time, who started it |
| Compare two runs | US-19 | `GET /api/v1/runs/compare?a=&b=` |
| `Idempotency-Key` on `POST /api/v1/runs` | — | A repeated call with the same key returns the first run instead of starting another |
| Problem type URIs | — | `type` names the kind of problem instead of `about:blank` |

## [1.0.0] – 2026-12-08

The first documented version: everything the web app uses.

### Added

- **Authentication** (US-23): session sign-in and sign-out with CSRF protection, `GET /api/v1/auth/me`;
  roles VIEWER, DEVELOPER, ADMIN; sessions end when a user's role changes.
- **Users** (US-23): list, create, change role (admins).
- **Scenarios** (US-01, US-02): k6 scripts with immutable versions; saving refuses a stale
  `basedOnVersion` (409).
- **Targets** (US-21): add a host, prove ownership with an HTTPS/HTTP file or a DNS TXT record, verify,
  delete. Runs may load only verified targets.
- **Runs** (US-03, US-04, US-05, US-07, US-08, US-22): start a distributed run on N workers with a k6
  executor profile, cancel it, list runs (paged, filter by status), read a run with its segments, attempts
  and summary, read its per-second cluster metrics. A lost worker's segment is reassigned.
- **Correct percentiles** (US-10): run summaries and every cluster second come from merged t-digests.
- **Live** (US-09): server-sent event stream of a run (resumable with `Last-Event-ID`) and of the platform
  overview; a snapshot of the overview without a stream.
- **Workers** (US-06): list the load generators and their status.
- **Settings** (US-22): run limits (maximum duration and rate) and k6 container resources.
- **Audit log**: who started, refused, cancelled, changed or failed to sign in, with filters and paging
  (admins).
- **Worker protocol** `/internal/v1` (internal): register, heartbeat with commands, script, metrics, finish,
  deregister.
- **Errors**: RFC 9457 problem details on every error, with `type`, `instance`, `correlationId`, field
  `errors` and run `limit`; `X-Correlation-Id` on every answer.
- **VIEWER masking**: logins and target URL secrets hidden from viewers in runs, targets and live data.
- **Documentation** (US-17): OpenAPI document with an example for every operation, parameter and error
  (`reference/openapi.yaml`, linted, tested against the code), Swagger UI, Markdown reference, guides and
  example clients in `api-docs/`.

### Security

- No secret defaults: the worker registration token and the first admin's password come only from the
  stack's environment.
- Failed sign-ins are audited with the client address (also behind the proxy).
