# API tests (Postman + Newman)

Functional tests of the public API of the Control Service, through Caddy, the way the web app calls it:
session cookie, CSRF token, JSON. The collection is a normal Postman collection: open it in Postman to read
or run it by hand, or run it with **Newman** (Postman's command-line runner) as the pipeline does.

| File | What it is |
|---|---|
| [ltp.postman_collection.json](ltp.postman_collection.json) | The collection: 20 folders, 298 requests, 992 assertions per run |
| [qa.postman_environment.json](qa.postman_environment.json) | Environment of the QA stack: `baseUrl`, `adminLogin`. `adminPassword` is empty on purpose |
| [package.json](package.json) | Newman 6.2.3, pinned; `npm test` runs the collection with the CLI and JUnit reporters. No JSON reporter: it would write the environment, the password included, into the report |
| `reports/` (not committed) | `newman-junit.xml` of the last run. The reports of each test cycle are copied to `testing/execution/cycle-N/` |

## Run

Against the QA stack (`sh testing/qa-env.sh up`, 4 workers, https://localhost:18543):

```sh
cd testing/api
npm ci
npm test --silent -- --env-var "adminPassword=$(sh ../qa-env.sh password)"
```

`--silent` keeps npm from echoing the command line, which holds the password. Against another stack: add `--env-var baseUrl=https://host:port`. The stack must have **4 workers** (one request
starts a run on 4) and the Demo Target must be a verified target (US-21), like on the test and QA stacks, which
verify it when they start (`deploy/smoke/verify-demo-target.sh`).
`--insecure` (in `npm test`) accepts the self-signed certificate of these stacks.

The pipeline runs the same command in job **5 · Deploy · test environment** against the stack it has just
deployed, with the admin password from that run's random `deploy/.env` (masked in the log). Reports:
artifact `report-api-tests` and "API tests · Postman/Newman" in the run summary.

## Configuration and design

- **No secrets in files.** `adminPassword` is given on the command line only. The users that the suite creates
  get a random password per run (collection pre-request script), and unique names (`suffix`), so the
  suite can run again and again on the same stack without clean-up.
- **CSRF like a browser.** The collection pre-request script sends the `XSRF-TOKEN` cookie back as the
  `X-XSRF-TOKEN` header on every change. Requests with the header `X-Test-Without-Csrf` skip this, to check that
  the server refuses them.
- **Checks on every response** (collection test script): the response time is below 2 s, and the newest CSRF
  token is kept.
- **Order and data.** The folders build on each other: folder 2 signs in, folder 4 creates the scenario that
  folders 6 and 7 start runs with (`scenarioId`), folder 3 creates the users of each role, and folder 6 adds the
  target (`targetId`) that folder 8 checks the rights on and folder 9 deletes. Waiting for a run uses
  `setNextRequest` with a try counter (`tries`), not fixed sleeps, so the suite is not timing-dependent;
  this is why Newman executes about 141 requests for 132 in the collection.
- **Design techniques** (see [test-design.md](../test-design.md)): boundary values for the password and login
  length (folder 3), max requests/s (folder 5) and the run limits (folder 6); a decision table of role × action
  for the roles (folder 8); state transitions of a run (start, cancel, finish) in folder 7; equivalence classes
  of target hosts (never added, added but not verified, sub-domain of a verified host) in folders 6 and 7.

| Folder | Requirements | What it checks |
|---|---|---|
| 1 · Security without sign-in | NFR-05, US-17 | Health check public; the OpenAPI document lists the API; anonymous API calls refused, every answer names its request in `X-Correlation-Id` (a caller's ID is kept); the worker protocol not reachable from outside; sign-in without CSRF header refused; wrong password refused |
| 2 · Admin signs in | US-23 | CSRF cookie, sign-in, current user |
| 3 · Users | US-23 | Password length 11 / 12 / 72 / 73 (BVA); login with a space and "!" refused; same login in other letter case refused |
| 4 · Scenarios and immutable versions | US-01, US-02 | Name unique ignoring case, empty name refused; script of 1 MB accepted, 1 MB + 1 byte refused (BVA); new version, same script gives no new version, a save based on an old version refused (409), version 1 unchanged |
| 5 · Run limits | US-22 | Max requests/s 0 / 1 / 100 000 / 100 001 (BVA), then restored |
| 6 · Targets | US-21 | The Demo Target is VERIFIED; adding a host (given as a URL) gives PENDING with a 43-character token, the file path and the DNS record; the same host again refused (409, names the target); user name in the host refused; a run against the added host refused (not verified yet); verify: FAILED with the reason for HTTPS, HTTP and DNS; DNS only; a sub-domain of the Demo Target is not verified |
| 7 · Runs | US-03–05, US-10, US-22 | Host not a verified target, scheme, duration 0 and limit + 1, rate limit + 1, VUs < workers, more workers than free (409); a run of 40 VUs on 4 workers: 10 VUs and an own segment each, COMPLETED, consistent cluster results, per-second metrics; cancel a 60 s run within 10 s, not marked as cancelled with its target (DEF-14); cancelling an ended run refused (409) |
| 8 · Roles | US-23, US-21, T-18 | Decision table role × action: viewer reads the scenario list, a scenario, its versions and version 1 with every author masked (`d***`) but cannot create a scenario, start or cancel a run, reads the targets without tokens and with masked creators but cannot add one; developer reads the limits but cannot change them, read the audit log, create users, or verify or delete a host the admin added |
| 9 · Audit log | NFR-06, US-21 | Refused starts and started runs (with their parameters) are in the audit log; so is the failed check of the added host, with its reason; the admin deletes the host, which is then gone (404) |
| 10 · API tokens | US-24, NFR-05 | The admin creates a token (shown once, `ltp_` + 43 characters, 90 days by default); names of 101 characters and blank names refused (BVA); with the token: signs in as the admin with DEVELOPER rights, adds a target without a CSRF header, gets 403 for users and for tokens; the list shows the prefix only; the target is audited as TOKEN with the prefix; revoke → the next call gets 401 (the acceptance criterion); revoking again changes nothing; unknown and malformed tokens get 401; `token.created` and `token.revoked` audited without the token; a viewer cannot create or list tokens |
| 11 · Baselines | US-11, US-23 | A cancelled run is refused (409, with the reason) and an unknown run is 404; the admin makes the completed run of folder 7 the scenario's baseline (the acceptance criterion: active, with its p95 and requests/s); setting it again returns the same entry; the run, the run list and the scenario's baselines show it; `baseline.set` audited once with scenario and version; a viewer gets 403 and sees who set it masked |
| 12 · Rules | US-12, US-23 | The scenario got the two default rules with its first baseline (folder 11); an unknown metric with a negative tolerance is refused naming both fields; 1000.001 % refused and 1000 % accepted (BVA); the error rate with a percentage refused; a throughput rule added (the acceptance criterion: attached to the scenario, `Location`); a second p95 ≤ rule refused (409); p95 widened, with who changed it; three rules deleted, the last one refused (409, a scenario with a baseline keeps one); the defaults restored; `rule.created` / `rule.updated` / `rule.deleted` audited, the defaults marked; a viewer gets 403 for add, change and delete and reads the rules with logins masked |
| 13 · Verdicts | US-13, KPI-4, US-23 | The run of folder 7 ended before its scenario had a baseline: NO_BASELINE with the reason, no rule results; the cancelled run of folder 7 is ERROR. A new run against the baseline (folder 11) and the default rules (folder 12) is waited for until its verdict is stored (the acceptance criterion): PASS or FAIL, compared with the baseline, each rule with baseline value, actual value, limit and status, consistent with each other and with the two summaries, within 5 s of the last worker report (KPI-4); the run list shows the verdicts; a rule widened afterwards does not change the stored verdict (computed once), then is restored; a viewer reads the same verdict with the logins masked |
| 14 · Start from CI | US-15, US-24 | The admin creates a token and signs out, so only the token is left, as in a pipeline. The token starts a run without a CSRF header (the acceptance criterion: 202, a run id, `Location` of the run); following `Location` and the run list show `source: API`, while the web app's run of folder 7 stays `UI`; the token cancels its run. Signed in again: `run.started` audited as TOKEN with `source: API` and the prefix; the token is revoked and then starts nothing (401) |
| 15 · Quality gate | US-16, RT-2 | The admin creates a token and signs out. With only the token: the gate of folder 13's run (the acceptance criterion: 200, PASS or FAIL, both rules checked, only the broken ones listed, the same as the run's stored verdict, `runUrl` on the called address through Caddy); folder 7's first run is NO_BASELINE and its cancelled run ERROR; a run started with the token is PENDING at once and ERROR once cancelled; an unknown run is 404. Signed in again, the admin revokes the token; a viewer reads the same gate, with no login in it |
| 16 · Confirmation before FAIL | US-14 | The admin widens the p95 rule so only throughput decides, and adds an RPS rule (at least baseline − 5 %) that fails on 2 runs in a row; 6 and 0 runs are refused (400 naming `confirmRuns`). Three short runs of 4 VUs miss the throughput limit: the first is WARN (1 of 2 runs in a row; gate WARN, "Not confirmed yet"), the second FAIL (2 of 2; gate FAIL); after a change of the tolerance the third is WARN again. The audit log has the change with its confirmation; the rule is deleted and p95 restored |
| 17 · Run history | US-18, RT-2 | The scenario's runs only, newest first; filtered by verdict FAIL only failed runs, within 1 s (the acceptance criterion; folder 16 made one); status and verdict combined; `from` includes the run's own time, `to` does not, and 1 ms later it does (BVA); one run per page with the full total; an unknown scenario is empty; a wrong verdict and time, `to` = `from`, sizes 0 and 101 and page −1 are 400 naming the parameter; a viewer reads the same runs with logins masked. Starts no run |
| 18 · Compare two runs | US-19, RT-2 | Folder 7's run (40 VUs on 4 workers) against folder 16's (4 VUs on 1 worker): both values, the difference and the difference in % per metric, equal to the two summaries (the acceptance criterion); the other load and workers named as warnings; the other way round the direction turns; the p95 of two like runs by elapsed second. The same run twice, a missing or wrong id, a run of another scenario (400), an unknown run (404) and a run that is still going (409) are refused with the reason. A viewer reads the same numbers with logins masked. Starts two runs only to be refused, and cancels them |
| 19 · p95 trend | US-20, RT-2 | The scenario's last runs, oldest first, each with the p95 of its own summary, and the active baseline (the acceptance criterion: at least 5 runs); cancelled runs are partial; a run with another load and number of workers than the baseline is named; with `last=1` the newest run only, the baseline stays; 0, 101 and a word are 400 naming `last` (BVA); an unknown scenario is 404, one without runs is empty; a viewer reads the same answer, with no login or URL in it. Starts no run |
| 20 · Errors in plain words | T-15, RT-2 | A script that cannot be loaded: FAILED, `k6Errors` has k6's message and the script line. A script that throws in every iteration: COMPLETED, the message once, nothing that the script printed itself; a viewer reads the same with every URL cut to its host. Missing, empty and too small fields, a body that is not JSON and an id that is no number are refused in plain words |

Deleting a target while a run loads it (DEF-14) is not in the collection: the Demo Target is the only verified host of the
test stacks, and Postman cannot publish a new token on it, so every later run would be refused. `TargetDeletionApiTests` covers
it on every push, and TC-48 by hand with real k6.

## Results

| Cycle | Requests | Assertions | Failed | Report |
|---|---|---|---|---|
| 1 | 83 | 239 | 0 | [cycle-1/newman-cli.txt](../execution/cycle-1/newman-cli.txt), [JUnit](../execution/cycle-1/newman-junit.xml) |
| 2 | see [cycle-2.md](../execution/cycle-2.md) | | | [cycle-2/](../execution/cycle-2/) |

The API refused duration 0 already in cycle 1 (folder 6), while the form changed it to 1 s (DEF-02): an
example of why the UI is tested by hand as well ([report.md](../report.md#7-comparison-of-methods)).
