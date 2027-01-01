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
| Problem type URIs | — | `type` names the kind of problem instead of `about:blank` |

Not planned: an `Idempotency-Key` on `POST /api/v1/runs` (left out of US-15, Sprint 4 decision D-4; see
[conventions](guides/conventions.md#retries-and-idempotency)).

## [1.16.0] – 2027-01-01

### Changed

- **A run whose results did not all arrive is `FAILED`**, and its verdict and gate are `ERROR` (DEF-17). Before, such a run
  was `COMPLETED` and could get `PASS` from a part of its seconds. Workers now keep trying for two minutes, so a restart of
  the Control Service at the end of a run loses nothing. `run.failureReason` says how many seconds are missing.
- **After its own start the Control Service waits 13 s** before it marks a silent worker `LOST` (DEF-17). Before, a restart could
  take busy workers for lost.
- **`last10s` of a run's live stream is shorter in the run's first seconds**: `seconds` says how long it is, and `rps` is divided by
  it (HE-19). Before, the sum was always divided by 10, so a run seemed to speed up slowly. The windows of the live overview are unchanged.

No field, path or status code changed.

## [1.15.0] – 2026-12-26

### Changed

- **A silent worker is `LOST` after 13 s** without a heartbeat instead of 15 s (NFR-04). With the check every second, a worker
  that dies is `LOST` within 15 s of its death; before, it could take 16 s. Its segment is reissued 2 s sooner as well. No
  field, path or status code changed.

## [1.14.0] – 2026-12-26

### Changed

- **Deleting a target cancels the runs that load it** (DEF-14): `DELETE /api/v1/targets/{id}` moves every `QUEUED` and
  `RUNNING` run against the host to `CANCELLING`, whoever started it; k6 stops within about 10 s. Before, those runs went
  on to their end. `run.cancelledBy` is then who deleted the target. Ended runs keep their results, and who may delete a
  target is unchanged.

### Added

- `cancelledWithTarget` in the run's details (`GET /api/v1/runs/{id}` and the live events that carry a run): true if the
  run was cancelled this way, so that nobody looks for a person who pressed *Cancel*.

## [1.13.0] – 2026-12-26

### Added

- **What k6 reported** (T-15): `k6Errors` in the run's details (`GET /api/v1/runs/{id}`, the answers of cancel and the live
  events that carry a run) holds the errors that k6 logged, with the script line: up to 10 different messages, 4000
  characters. A FAILED run has them besides its `failureReason`. A COMPLETED run has them when its script threw errors,
  because k6 then ends normally. It is null when k6 logged none, and never holds what a script printed itself. For a VIEWER
  every URL in it is cut to its host.

### Changed

- **Messages in plain words** (T-15). The texts are for people and not a contract; fields, status codes and shapes are
  unchanged. `errors[].message` says `is required`, `must not be empty`, `must have at most 100 characters`, `must be at
  least 1`, always in English. An id that is no number, a body that cannot be read and a missing query parameter are named
  without class or Java type names.
- `failureReason` says in words why a worker could not load the script or start k6 and whether starting the run again can
  help. The k6 exit codes 100 and 101 (setup and teardown timeouts) are explained too.

## [1.12.0] – 2026-12-25

### Added

- **p95 trend** (US-20): `GET /api/v1/scenarios/{id}/trend?last=N` returns the p95 of the scenario's last runs, of every
  version, oldest first (`last` 1 to 100, default 20), and its active `baseline`, also when that run is older than the
  points. Every ended run that measured response times is a point; `partial` marks one that did not complete.
  `differsIn` names what was set up differently (`LOAD`, `DURATION`, `WORKERS`, `TARGET`) from the run `referenceRunId`:
  the baseline's, or without a baseline the newest point's. New models `Trend`, `TrendPoint`, `TrendBaseline`.
- It answers 400 for `last` out of range and 404 for an unknown scenario. The answer holds no logins and no target URLs, so
  it is the same for every role.

## [1.11.0] – 2026-12-24

### Added

- **Compare two runs** (US-19): `GET /api/v1/runs/compare?a=&b=` measures run `b` against run `a`. For p95, p99,
  error rate, requests per second and average it gives both values, the difference (`diff`), the difference in percent
  (`diffPct`, null when `a` is 0) and `change`: `WORSE` or `BETTER` from 5 % on (error rate: from 0.1 percentage
  points on), else `SAME`; `UNKNOWN` when a run measured no value. `warnings` names what makes the runs hard to
  compare: another script version, load, duration, number of workers, target, warm-up or limits, a run that did not
  complete, many failed requests. `p95PerSecond` has the p95 of both runs by elapsed second. New models
  `RunComparison`, `ComparedRun`, `MetricDifference`, `ComparisonWarning`, `ComparedSecond`.
- It answers 400 for the same run twice and for runs of two scenarios, 404 for an unknown run, 409 for a run that has
  not ended or has no results. Every role may read it; a VIEWER gets logins and target URLs masked.

## [1.10.0] – 2026-12-24

### Added

- **Run history with filters** (US-18): `GET /api/v1/runs` takes `scenarioId` (the runs of one scenario, of all its
  versions), `verdict`, `from` (included) and `to` (not included), next to `status`. All are optional and combine; the
  order (newest first) and the paging are as before, so 1.9.0 clients keep working. An unknown scenario has an
  empty page, not a 404.

### Changed

- A query parameter of the wrong type (`verdict=BROKEN`, `from=yesterday`, `page=two`) answers `Validation failed`
  with `errors[]` naming the parameter and the values it takes, as other wrong parameters do. It was a 400 before
  too, with `Failed to convert …` in `detail`. Path ids keep that answer.

## [1.9.0] – 2026-12-13

### Added

- **Confirmation before FAIL** (US-14): a rule's `confirmRuns` (1–5, `Rule`, `RuleRequest`) says on how many
  runs in a row it must be broken before a run FAILs. Until then a run that breaks it gets `WARN`: the verdict
  is `FAIL` if a rule failed, else `WARN` if one warned, else `PASS`. Only runs compared with the same baseline
  under the same rule (metric, direction, tolerance type and tolerance) count; runs that were not compared
  (`ERROR`, `NO_BASELINE`) are skipped; a new baseline or a change of what the rule checks starts the count
  again, a change of only `confirmRuns` does not. `confirmRuns` left out: 1 for a new rule, unchanged for a
  changed one, so 1.8.0 clients keep working.
- Every rule result (`RuleResult` of a run's verdict, `GateViolatedRule` of the gate) has `confirmRuns`, as the
  rule was then, and `inARow`, on how many runs in a row it was broken (0 when kept). A `WARN` gate's `reason`
  starts with "Not confirmed yet" and gives each count, e.g. "(1 of 2 runs in a row)".
- Examples: a `WARN` run, a `WARN` gate and a `FAIL` gate after 2 runs in a row; a rule with `confirmRuns`; the
  `400` for `confirmRuns` outside 1–5.

### Changed

- `scripts/ltp-gate.sh` shows the runs in a row of each broken rule (log and step summary table).

## [1.8.0] – 2026-12-12

### Added

- **Quality gate for pipelines** (US-16): `GET /api/v1/runs/{id}/gate` answers `200` for every run that
  exists with `gate` (`PENDING` while the run goes and until its verdict is stored, then `PASS`, `WARN`,
  `FAIL`, `NO_BASELINE` or `ERROR`, which never changes), a `reason` in plain words, the number of rules
  checked, only the `violatedRules` (baseline, actual, limit, `diffPct`) and `runUrl`, the run's page on
  the address that was called. A run that ended before automatic verdicts gets `ERROR`. Every role may
  read, with a session or an API token. New tag *Quality gate*, models `RunGate` and `GateViolatedRule`.
- `scripts/ltp-gate.sh`: starts a run with an API token, waits for the gate and turns it into the exit
  code (`PASS` 0, `WARN` 0 with a warning, `FAIL`/`ERROR`/timeout 1, `NO_BASELINE` by `--on-no-baseline`).
  The tutorial ends with the gate call.

## [1.7.0] – 2026-12-12

### Changed

- **Runs started from a pipeline** (US-15): a run started with an API token is now stored with
  `source: API` (run, run list, live stream, the `run.started` audit entry); before, every run said `UI`.
  Runs started with a token before this version keep `UI`. A run started in the web app is still `UI`.

### Added

- `POST /api/v1/runs`: the `202` answer documents its `Location` header, and the operation describes the
  call from a pipeline (only `Authorization: Bearer ltp_…`, no CSRF header). The tutorial and the example
  scripts show the run's `source`.

## [1.6.0] – 2026-12-11

### Added

- **Automatic verdict** (US-13): every run that ends gets a verdict, computed once about a second after its
  summary is stored and never changed. `RunSummary.verdict` (run list, run, live stream) is `PENDING` while the
  run goes and until the verdict is stored, then `PASS` (every threshold rule kept), `FAIL` (a rule broken),
  `NO_BASELINE` (the scenario has no baseline) or `ERROR` (the run did not COMPLETE, or measured nothing to
  compare). `WARN` is listed for US-14 and not produced yet. `null` for runs that ended before this version.
- `RunDetails.verdict` (`GET /api/v1/runs/{id}` and the stream's `status`/`summary` events): the verdict with the
  reason it was not compared, the baseline it was compared with, the time of the last worker report and of the
  verdict (KPI-4), and one result per rule: the rule as it was then, baseline value, actual value, limit, difference
  (absolute and in percent) and `PASS`/`FAIL`. Every role sees the same verdict (no logins in it).
- The run stream's final `summary` event now waits for the verdict as well, so an open run page gets it live.
- Named examples of `GET /api/v1/runs/{id}` for every verdict; new schemas `RunVerdict` and `RuleResult`.

## [1.5.0] – 2026-12-11

### Added

- **Threshold rules** (US-12): `/api/v1/scenarios/{id}/rules` lists, adds (`201` + `Location`), gets, changes
  (`PUT`) and deletes (`204`) a scenario's rules, e.g. `p95 <= baseline + 10 %`. A rule is a `metric` (`P95`,
  `P99`, `AVG`, `ERROR_RATE`, `RPS`), an `operator` (`LTE`: at most baseline + tolerance; `GTE`: at least
  baseline − tolerance) and a `tolerance` that is a `PERCENT` of the baseline or `ABSOLUTE` in the metric's unit
  (ms, requests per second, percentage points). Every role reads (logins masked for VIEWER); DEVELOPER and
  ADMIN change them, also with an API token. Audited as `rule.created`, `rule.updated`, `rule.deleted`.
- Refusals: `400` naming every wrong field (unknown enum, tolerance below 0 or above 1000 % / 100 points /
  1 000 000, the error rate with a percentage); `409` for a second rule of the same metric and direction, and
  for deleting the last rule of a scenario that has a baseline.
- Setting the first baseline of a scenario that has no rules (`POST /api/v1/runs/{id}/baseline`) now also adds
  two default rules: `p95 <= baseline + 10 %` and `error rate <= baseline + 1 pp`.
- New schemas `Rule` and `RuleRequest`.

## [1.4.0] – 2026-12-11

### Added

- **Baselines** (US-11): `POST /api/v1/runs/{id}/baseline` makes a COMPLETED run with complete results the
  baseline of its scenario (DEVELOPER or ADMIN, also with an API token). A scenario has at most one active
  baseline; setting another run replaces it, and the replaced one stays in the history,
  `GET /api/v1/scenarios/{id}/baselines` (every role; logins masked for VIEWER). Setting the current
  baseline again changes nothing. A run that is not COMPLETED, or whose results are missing or partial,
  answers 409. The baseline belongs to the scenario, so runs of every version are compared with it.
- New schema `Baseline`: the run, its scenario version, who set it and when, when it was replaced, and the
  run's p95, p99, requests per second and error rate.
- `RunSummary.baseline` (required, boolean): the run is its scenario's active baseline. Shown in the run
  list and on every run.
- `RunDetails.baseline` (nullable `Baseline`): the scenario's active baseline, which the run is compared
  with. It also arrives with the `status` events of `GET /api/v1/runs/{id}/stream`; the streams of the
  scenario's running runs get it as soon as a new baseline is set.

## [1.3.0] – 2026-12-10

### Added

- **API tokens for scripts and CI** (US-24): `GET /api/v1/tokens`, `POST /api/v1/tokens` and
  `DELETE /api/v1/tokens/{id}` list, create and revoke your own tokens (DEVELOPER or ADMIN, signed in with
  the password). A token is `ltp_` + 43 letters and digits, shown once in the answer to `POST`; the server
  keeps only its hash and prefix. Lifetime `DAYS_30`, `DAYS_90` (default), `DAYS_365` or `NEVER`.
- **`Authorization: Bearer ltp_...`** on every `/api/v1` operation as an alternative to the session
  cookie: no cookie and no CSRF header. A token acts as its owner with **DEVELOPER rights at most** (users,
  run limits, the audit log and token management answer 403). A revoked, expired or unknown token answers
  401 with the reason. The document has the new security scheme `apiToken`; operations a token may not
  call declare the session only.
- Audit: `token.created`, `token.revoked`; actions done with a token are entries of actor kind `TOKEN`
  (the owner's login, and the token's prefix as `token` in the details).

### Changed

- When an administrator changes a user's role to VIEWER, all of that user's tokens are revoked.
- `GET /api/v1/auth/me` with a token answers the token's rights as `role` (DEVELOPER).
- Guides, the tutorial and both example scripts use an API token instead of a password and a cookie
  ([authentication](guides/authentication.md#api-tokens)).

## [1.2.0] – 2026-12-10

### Security

- **Scenario authors are masked for viewers** (T-18): `createdBy` of a scenario and of its versions is now
  `d***` for a VIEWER in `GET /api/v1/scenarios`, `GET /api/v1/scenarios/{id}`,
  `GET /api/v1/scenarios/{id}/versions` and `GET /api/v1/scenarios/{id}/versions/{version}`, as the
  [authentication guide](guides/authentication.md#what-a-viewer-does-not-see) already said for every login.
  DEVELOPERs and ADMINs still see the full login. The fields and their types are unchanged; the four
  operations have a `viewer` example next to the `developer` one.

## [1.1.0] – 2026-12-09

### Added

- **Egress control** (T-06), worker protocol only: the ASSIGN command names the run's verified host
  (`allowedHost`). A worker whose k6 sends a request to any other host stops k6 and says so in its end
  report (`foreignHost` on `POST /internal/v1/segments/{segmentId}/finish`). The run then fails with a
  `failureReason` that names both hosts, and the audit log records `egress.violation`. No change for
  `/api/v1` clients except that new failure reason ([errors](guides/errors.md#why-a-run-failed)).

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
