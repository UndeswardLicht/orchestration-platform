# Tutorial: run your first load test through the API

You will do what a CI job or a script does with LTP: use an API token, store a k6 script as a scenario, make sure
the system under test is a verified target, start a distributed run, follow it live and read its
results, then ask for its quality gate as a CI pipeline does. Each step shows the call, its answer and what can
go wrong.

**Before you start:** a running stack and an account with the **DEVELOPER** or **ADMIN** role
([Getting started](getting-started.md)). The examples use the QA stack (`https://localhost:18543`, 4
workers; the admin password is `sh testing/qa-env.sh password`); for the local stack use
`https://localhost`.

**The short way:** the whole tutorial is one script, in two flavours. Both need an API token
([Step 1](#step-1-get-an-api-token)) in `LTP_TOKEN`:

```sh
read -rs LTP_TOKEN && export LTP_TOKEN   # paste the token
LTP_URL=https://localhost:18543 LTP_INSECURE=1 sh api-docs/examples/first-load-test.sh
```

```powershell
$env:LTP_TOKEN = Read-Host 'API token' -MaskInput
./api-docs/examples/first-load-test.ps1 -Url https://localhost:18543 -SkipCertificateCheck
```

The [Postman collection](../../testing/api/ltp.postman_collection.json) covers every operation,
the error cases included.

## Step 1. Get an API token

A pipeline does not sign in with a password: it sends an [API token](authentication.md#api-tokens). Sign
in to the web app (`https://localhost:18543`), open **API tokens**, choose **Create token**, name it
`tutorial`, keep 90 days, and copy the token: it is shown only once. (Without the web app:
[Getting started, step 3](getting-started.md#3-get-an-api-token).)

```sh
BASE=https://localhost:18543
read -rs LTP_TOKEN   # paste the token; it stays out of the shell history
api() { curl -sk -H "Authorization: Bearer $LTP_TOKEN" -H "Content-Type: application/json" "$@"; }

api "$BASE/api/v1/auth/me"
```

```json
{"id": 1, "login": "admin", "role": "DEVELOPER"}
```

With a token the role is the token's rights: DEVELOPER at most, whatever your own role. That is all a
pipeline needs; users, limits and the audit log stay out of its reach.

| Answer | Meaning | What to do |
|---|---|---|
| 401 `Not an LTP API token…` | The value is not a whole `ltp_…` token | Copy it again; it is 47 characters long |
| 401 `This API token was revoked…` / `…has expired…` | Revoked, expired, or your role became VIEWER | Create a new token |
| 401 `Unknown API token.` | No such token | Check which stack you call; tokens belong to one stack |

No cookie jar and no CSRF header: `api` sends the token with every call, changes included. The rest of the
tutorial uses `api`.

## Step 2. Store the script as a scenario

A **scenario** is a named k6 script. Its versions never change: saving a new script makes version 2,
and every run records the exact version it ran.

```sh
SCRIPT=$(cat <<'K6'
import http from 'k6/http';
import { check } from 'k6';

export default function () {
  const res = http.get(`${__ENV.BASE_URL}/products`);
  check(res, { 'status is 200': (r) => r.status === 200 });
}
K6
)
api -d "$(jq -n --arg s "$SCRIPT" '{name: "Products API", description: "GET /products", script: $s}')" \
    "$BASE/api/v1/scenarios"
```

```json
{"id": 12, "name": "Products API", "description": "GET /products", "latestVersion": 1,
 "createdBy": "admin", "createdAt": "2026-12-08T19:30:00Z", "updatedAt": "2026-12-08T19:30:00Z"}
```

The script reads the system under test from `__ENV.BASE_URL`: the run passes its `targetUrl` there, so
one scenario can load any verified target.

The API stores the script as it is; it does not check its syntax. A script that does not compile fails
the run on the workers (Step 7 shows how a failed run reads), so try a new script with a short run first.

| Answer | Meaning | What to do |
|---|---|---|
| 400 with `errors` | A field is empty or too long (`errors[0].field` names it) | Fix the named field |
| 409 | A scenario with this name exists (names are unique ignoring case) | Pick another name, or save a new version: `POST /api/v1/scenarios/12/versions` |

## Step 3. Make sure the target is verified

LTP loads only hosts whose owner proved control of them (no load tests against other people's
servers). The QA stack has verified its Demo Target already:

```sh
api "$BASE/api/v1/targets" | jq '.[] | {host, status}'
# {"host": "demo-target", "status": "VERIFIED"}
```

For a host of your own, add it, publish the token, and ask for the check:

```sh
api -d '{"host": "api.example.com"}' "$BASE/api/v1/targets"
# 201 {"id": 7, "host": "api.example.com", "status": "PENDING", "proof": {"token": "Hk3n…",
#      "filePath": "/.well-known/ltp-verification/Hk3n…", "dnsName": "_ltp-challenge.api.example.com",
#      "dnsValue": "ltp-verify=Hk3n…"}, ...}

# Publish the token: serve it at filePath (HTTPS 443 or HTTP 80), or create the DNS TXT record, then:
api -X POST "$BASE/api/v1/targets/7/verify"
# 200 {"status": "VERIFIED", "verifiedBy": "HTTP", ...}   or   {"status": "FAILED", "lastError": "HTTPS: …; HTTP: status 404; DNS: …"}
```

A verified target stays verified. `lastError` says what each check saw; fix it and call `verify`
again. On the local stack, `deploy/smoke/verify-demo-target.sh` does these steps for the Demo Target.

## Step 4. Check for free workers

Each run needs as many free (`ONLINE`) workers as it asks for:

```sh
api "$BASE/api/v1/workers" | jq '[.[] | select(.status == "ONLINE")] | length'
# 4
```

## Step 5. Start the run

Two workers share 40 requests/s for 30 s; each worker runs half of the k6 execution:

```sh
api -d '{"scenarioId": 12, "targetUrl": "http://demo-target:8090", "workers": 2, "durationSec": 30,
         "profile": {"type": "constant-arrival-rate", "rate": 40, "preAllocatedVus": 10, "maxVus": 20}}' \
    -D - "$BASE/api/v1/runs"
```

```http
HTTP/1.1 202 Accepted
Content-Type: application/json
Location: /api/v1/runs/481
X-Correlation-Id: c55f6a4b-a956-45e1-b173-6c6bc74876d6

{"runId": 481, "status": "QUEUED"}
```

`Location` is relative to the server. `202 Accepted`: the run is queued, not finished. The workers pick it up with their next heartbeat (every
2 s); it is `RUNNING` once all of them have started k6. The run remembers that a token started it:
`.run.source` is `API` (the web app shows "(API token)" next to your login), and the audit log names the
token by its prefix.

| Answer | Meaning | What to do |
|---|---|---|
| 400, `errors[0].field` = `targetUrl` | The host is not a verified target | Step 3 |
| 400 with `limit` | Longer or faster than an administrator allows, for example `{"name": "max_duration_sec", "value": 1800, "requested": 3600}` | Ask less, or ask an admin (`GET /api/v1/settings/limits` shows the limits) |
| 404 | No such scenario or version | Check `scenarioId` |
| 409 | Fewer free workers than `workers` | Wait for a run to end, or ask for fewer workers |

Repeating the call starts **another** run: `POST /api/v1/runs` is not idempotent and has no
`Idempotency-Key` ([Conventions](conventions.md#retries-and-idempotency)). After a network error, look at
`GET /api/v1/runs?status=QUEUED` before you retry.

## Step 6. Follow it

**Polling** is simplest:

```sh
while :; do
  s=$(api "$BASE/api/v1/runs/481" | jq -r .run.status); echo "$s"
  case $s in COMPLETED|FAILED|CANCELLED) break;; esac; sleep 5
done
# QUEUED  RUNNING  RUNNING ... COMPLETED
```

**Live**, as the web app does: a server-sent event stream with one event per second of the whole
cluster (`-N` turns curl's buffering off):

```sh
curl -skN -H "Authorization: Bearer $LTP_TOKEN" "$BASE/api/v1/runs/481/stream"
```

```text
event: status
data: {"run": {"id": 481, "status": "RUNNING", ...}, "segments": [...], "summary": null}

id: 1765222215
event: second
data: {"metrics": {"second": "2026-12-08T19:30:15Z", "workers": 2, "requests": 40, "failed": 0, "p95": 76.9, ...}, ...}

event: summary
data: {"run": {"id": 481, "status": "COMPLETED", ...}, "summary": {"p95": 77.4, ...}}
```

The server closes the stream after `summary`. To stop a run early:
`api -X POST "$BASE/api/v1/runs/481/cancel"` (`202`, the run goes `CANCELLING`, then `CANCELLED`).

## Step 7. Read the results

```sh
api "$BASE/api/v1/runs/481" | jq '.summary | {requests, failed, rps, errorRate, p50, p95, p99}'
```

```json
{"requests": 1170, "failed": 0, "rps": 39.0, "errorRate": 0.0, "p50": 38.2, "p95": 77.4, "p99": 301.9}
```

The summary leaves out the warm-up (`warmupSec`, first seconds after every worker started). Its
percentiles come from the merged t-digests of all workers, never from averaged percentiles. Every
single second: `GET /api/v1/runs/481/metrics` (array of [ClusterSecond](../reference/data-models.md#clustersecond)).

A `FAILED` run has `run.failureReason`, for example
`k6 on worker 'worker-2' (segment 2 of 2) ended with exit code 107: the script threw an error`.

**Keep it as the baseline.** If the results are what you expect, make the run the scenario's baseline: later
runs of the scenario are compared with it.

```sh
api -X POST "$BASE/api/v1/runs/481/baseline" | jq '{runId, scenarioVersion, p95, active}'
```

```json
{"runId": 481, "scenarioVersion": 1, "p95": 77.4, "active": true}
```

Only a `COMPLETED` run with complete results qualifies (`409` otherwise). A later baseline replaces this one,
which stays in `GET /api/v1/scenarios/{id}/baselines`; every run then shows it as `baseline`.

**Check its rules.** The first baseline gave the scenario two default threshold rules, which later runs must
keep. Change them or add your own, for example a throughput rule:

```sh
api "$BASE/api/v1/scenarios/12/rules" | jq -r '.[].condition'
api -X POST "$BASE/api/v1/scenarios/12/rules" \
  -d '{"metric": "RPS", "operator": "GTE", "toleranceType": "PERCENT", "tolerance": 5}' | jq -r .condition
```

```text
p95 <= baseline + 10 %
error rate <= baseline + 1 pp
rps >= baseline - 5 %
```

A rule fails the first run that breaks it. Shared machines are noisy: with `"confirmRuns": 2` a rule fails a
run only when 2 runs in a row broke it, and the first broken run gets `WARN` (US-14). Runs that could not be
compared are skipped; a new baseline or a change of what the rule checks starts the count again:

```sh
api -X PUT "$BASE/api/v1/scenarios/12/rules/31" \
  -d '{"metric": "P95", "operator": "LTE", "toleranceType": "PERCENT", "tolerance": 10, "confirmRuns": 2}' | jq .confirmRuns
```

## Step 8. Gate the next run

This is what a pipeline does on every build (US-16): start the same load again and ask for the run's
**quality gate** until it is no longer `PENDING`. The gate is the run's verdict against the baseline, with
only the rules it broke:

```sh
api "$BASE/api/v1/runs/482/gate" | jq '{gate, reason, violatedRules, runUrl}'
```

```json
{"gate": "PASS", "reason": "All 2 rules kept", "violatedRules": [], "runUrl": "https://localhost:18543/runs/482"}
```

A slower build answers `FAIL`, for example `"1 of 2 rules broken: p95 <= baseline + 10 %"` with the rule's
`baseline`, `actual`, `limit` and `diffPct`. Under a rule with `confirmRuns` 2 the first slower build answers
`WARN`, `"Not confirmed yet: 1 of 2 rules broken: p95 <= baseline + 10 % (1 of 2 runs in a row)"`, and only the
second one in a row `FAIL`. The answer is `200` for every run that exists: `PENDING` while
it goes, then one of `PASS`, `WARN`, `FAIL`, `NO_BASELINE`, `ERROR`, which never changes
([reference](../reference/quality-gate.md)).

**In CI** one command does Step 5 to here and sets the exit code (`PASS` 0, `WARN` 0 with a warning, `FAIL`
and `ERROR` 1, `NO_BASELINE` as you choose):

```sh
LTP_URL=https://localhost:18543 LTP_INSECURE=1 sh scripts/ltp-gate.sh \
  --scenario 12 --target http://demo-target:8090 --rate 20 --duration 30
```

[`.github/workflows/perf-gate-example.yml`](../../.github/workflows/perf-gate-example.yml) is a GitHub
Actions job around it; our own pipeline runs it on every push to `main`.

## Step 9. Revoke the token

A real pipeline keeps its token. For the tutorial, revoke it on the **API tokens** page (**Revoke**). The
next call with it answers `401 This API token was revoked.`:

```sh
api "$BASE/api/v1/auth/me"   # 401
unset LTP_TOKEN
```

## What next

- Every operation and field: [API reference](../reference/README.md)
- API tokens, sessions, CSRF, roles and masking: [Authentication](authentication.md)
- What an error tells you and how to recover: [Errors](errors.md)
