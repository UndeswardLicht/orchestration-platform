# Defects

Defects found while testing. Each defect is also a GitHub issue with the label `defect` and a
severity label (`severity:high`, `severity:medium`, `severity:low`). The issue text is in
[Issue drafts](#issue-drafts) below.

**Severity** means how much harm the defect does:
- *Critical*: data loss or a security hole.
- *High*: a main function fails.
- *Medium*: a function works wrongly and there is a workaround.
- *Low*: wording, layout or test tooling.

**Priority** means how soon we fix it (P1 = in this sprint, before the next cycle).

**Life cycle:** Open → Fixed (code changed, with a test) → Retested (in the next cycle, the
failing case passes) → Closed. If the retest fails, the defect goes back to Open (DEF-01 did, once).

| ID | Title | Severity | Priority | Found by | Found in | Status | Retest | Issue |
|---|---|---|---|---|---|---|---|---|
| [DEF-01](#def-01) | A run sometimes fails with "Cannot start k6: NoHttpResponseException" | High | P1 | TC-17, TC-21 (state transition) | cycle 1 | **Closed** | cycle 2: PASS | _#_ |
| [DEF-02](#def-02) | Duration 0 is silently changed to 1 s and the run starts | Medium | P2 | TC-17 (BVA) | cycle 1 | **Closed** | cycle 2: PASS | _#_ |
| [DEF-03](#def-03) | Fewer VUs than workers: the preview says "0–1 VUs" instead of warning | Low | P3 | TC-14 (BVA) | cycle 1 | **Closed** | cycle 2: PASS | _#_ |
| [DEF-04](#def-04) | "Must not be null." under *Scenario* after a broken link | Low | P3 | TC-21 (first try), exploratory ES-01 | cycle 1 | **Closed** | cycle 2: PASS | _#_ |
| [DEF-05](#def-05) | "1 VUs" in the split preview | Low | P4 | TC-20 | cycle 1 | **Closed** | cycle 2: PASS | _#_ |
| [DEF-06](#def-06) | Smoke test always prints "2 workers" | Low | P4 | Code review of test tooling | cycle 1 | **Closed** | cycle 2: PASS | _#_ |
| [DEF-07](#def-07) | A script can send load to any host; only *Target URL* is checked | High | P2 | Exploratory ES-01 (P3) | cycle 1 | **Closed** (US-21 + T-06) | cycle 3 (TC-32, ES-02 repeated): PASS | _#_ |
| [DEF-08](#def-08) | A run in which every request failed looks like a good run | Medium | P2 | Exploratory ES-01 (P3) | cycle 1 | **Closed** | cycle 2: PASS | _#_ |
| [DEF-09](#def-09) | A start refused for an unusable target URL is not in the audit log | Medium | P2 | KPI-6 experiment (EP) | cycle 2 | **Closed** | cycle 2 (KPI-6 repeated): PASS | _#_ |
| [DEF-10](#def-10) | A status or version badge is cut ("CANCE…") when a long cell squeezes its column | Low | P3 | TC-23 (evidence compared with cycle 1) | cycle 2 | **Closed** | cycle 2 (TC-23 repeated): PASS | _#_ |
| [DEF-11](#def-11) | A viewer sees the login of every scenario's and version's author | Medium | P1 | API documentation review (known gaps) | after cycle 2 | **Closed** (T-18) | cycle 3 (TC-03, Postman folder 8): PASS | _#_ |
| [DEF-12](#def-12) | A script importing a `k6/x/…` extension makes k6 download and try to run a custom k6 binary | Medium | P1 | Exploratory ES-02 (E10) | after cycle 2 | **Closed** | cycle 3 (ES-02 probe E10): PASS | _#_ |
| [DEF-13](#def-13) | A gRPC `connect` without a call reaches any host and is not detected | Medium | P3 | Exploratory ES-02 (E11) | after cycle 2 | **Open**, risk accepted (26 Dec 2026) | — | _#_ |
| [DEF-14](#def-14) | Deleting a verified target does not stop the runs that load it | Low | P3 | Exploratory ES-02 (V3) | after cycle 2 | **Closed** | cycle 3 (ES-02 probe V3, TC-48): PASS | _#_ |
| [DEF-15](#def-15) | The warm-up shading hides chart lines in the dark theme | Low | P3 | TC-43 (dark theme) | cycle 3 | **Closed** | cycle 3: PASS | _#_ |
| [DEF-16](#def-16) | Signing out while a page is open logs two errors with a stack trace | Low | P3 | Log review after TC-06 | cycle 3 | **Closed** | cycle 3: PASS | _#_ |
| [DEF-17](#def-17) | The last seconds of a run are lost without a message when the Control Service is away at its end | Medium | P1 | Exploratory ES-03 (R3, R10) | cycle 3 | **Closed** | cycle 3 (R3, R10, R11): PASS | _#_ |
| [DEF-18](#def-18) | The run page throws away its results when one read fails | Low | P3 | Exploratory ES-03 (R1) | cycle 3 | **Closed** | cycle 3 (R1): PASS | _#_ |

Write the issue number in the *Issue* column once the issue exists. Retest results: [cycle 2](cycle-2.md), [cycle 3](cycle-3.md), and in each defect below.
DEF-09 and DEF-10 were found in cycle 2, fixed in it and retested on the rebuilt service.

---

## DEF-01
**A run sometimes fails with "Cannot start k6: NoHttpResponseException"** · High · P1

- **Environment:** QA stack (cycle 1, commit `4996212`), 4 workers, Docker Engine 29.9.3.
- **Found by:** TC-17 step 2 (run #7) and the first try of TC-21 (run #10). Exploratory session ES-01
  then hit it 3 more times (runs #19, #21, #23). In all, **5 of 24 runs (21 %)** on this build failed this
  way, on 2 different workers, each time after the worker had been idle.
- **Steps:**
  1. Leave a worker idle for more than 10 s after its last Docker call.
  2. Start a run that uses this worker.
- **Expected:** the run turns RUNNING.
- **Actual:** the run is FAILED at once with this reason:
  `Worker '4cddda36941e' could not run segment 1 of 2: Cannot start k6: org.apache.hc.core5.http.NoHttpResponseException: socket-proxy:2375 failed to respond`
- **Root cause:** the worker talks to Docker through the socket proxy (HAProxy). HAProxy closes idle
  keep-alive connections after 10 s (`timeout http-keep-alive 10s`). docker-java keeps the closed
  connection in its pool and does not check it before reuse (`validateAfterInactivity` is fixed at −1 s
  in docker-java 3.7.1). So the next call gets no answer. The HTTP client retries only GET, and only once,
  but the pool can hold several dead connections.
- **First fix (failed its retest):** `K6ContainerRunner` sent *create*, *start* and *stop* once more when
  the cause was `NoHttpResponseException`. The first KPI runs on that build (2026-12-05) showed it was
  not enough: **4 of 9 runs** still failed, some in the image check *before* create (a GET that the HTTP
  client had already retried once on a second dead connection), one with "Broken pipe" instead of
  `NoHttpResponseException`. The defect went back to **Open**.
- **Fix:** the retry moved from the runner into the transport. `StaleConnectionRetryingHttpClient` wraps
  docker-java's HTTP client, so it covers *every* Docker call (image check, create, start, stop, the
  orphan sweeper). It sends a request up to 4 times when the connection was closed before an answer
  (`NoHttpResponseException`, "Broken pipe", "Connection reset"). The body is read into memory first,
  so every attempt sends the same bytes. Timeouts and HTTP errors are not retried. If a request reached
  Docker after all, the runner already handles the answer of a second call: a "name in use" conflict on
  create (it takes the existing container) and "not modified" on start and stop.
  Unit tests: `StaleConnectionRetryingHttpClientTest` (6 cases: same body again, several dead connections,
  gives up after 4, no retry on a timeout, no retry for attach, cause detection).
- **Retest:** cycle 2, TC-15/17/21/22 and all KPI runs (25 + 45 + checks): no run may fail for this reason.
- **Evidence:** runs #7, #10, #19, #21, #23 in the cycle-1 stack. The reason is shown on the run page
  ([P8-failed-run.png](../exploratory/evidence/session-01/P8-failed-run.png)) and in `GET /api/v1/runs/7`.
  The failed retest of the first fix: [def-01-first-fix-retest.log](cycle-2/def-01-first-fix-retest.log).

## DEF-02
**Duration 0 is silently changed to 1 s and the run starts** · Medium · P2

- **Found by:** TC-17 step 2, boundary value analysis. The valid range is 1–1 800 s. 0 is the invalid
  value just below it.
- **Steps:** *Start a run*, enter duration `0`, press *Start run*.
- **Expected:** refused with a message at the field (at least 1 s). Nothing starts.
- **Actual:** the field changes 0 to 1 when it loses focus (Mantine NumberInput `min` clamps), and a
  1-second run starts (run #7). The user is not told that the value was changed.
- **Fix:** the number fields no longer clamp (`clampBehavior="none"`). A 0 stays visible and *Start run*
  shows "At least 1 second." The API refused 0 already (Postman folder 6), so only the form changed.
  Test: `LaunchRunPage.test.tsx` "DEF-02 …".
- **Evidence:** [TC-17-0.png](../manual/evidence/cycle-1/TC-17-0.png).

## DEF-03
**Fewer VUs than workers: the preview says "0–1 VUs" instead of warning** · Low · P3

- **Found by:** TC-14 step 1, BVA on "VUs = workers − 1".
- **Steps:** *Start a run*, VUs `3`, workers `4`. Look at the line under the fields.
- **Expected:** a warning as soon as the values are entered: every worker needs at least one VU.
- **Actual:** the preview says "Each worker runs 0–1 VUs" and gives no warning. The start is still safe:
  pressing *Start run* shows "At least 4, one per worker." and the API refuses it as well (checked
  again on 2026-12-05). So this is a misleading preview, not a wrong run.
- **Fix:** while VUs (or prepared VUs) < workers, the preview line says "Every worker needs at least one
  VU: use at least 4 VUs, or fewer workers." instead of a split. Test: `LaunchRunPage.test.tsx` "DEF-03 …".
- **Evidence:** [TC-14-3-vus.png](../manual/evidence/cycle-1/TC-14-3-vus.png).

## DEF-04
**"Must not be null." under *Scenario* after a broken link** · Low · P3

- **Found by:** the first try of TC-21. The tooling opened the launch page with a wrong `?scenario=`
  value. Then error guessing to find the rule.
- **Steps:** open `/runs/new?scenario=abc`, press *Start run*.
- **Expected:** "Choose a scenario." (the message shown when no scenario is chosen).
- **Actual:** "Must not be null." The form takes `abc` as a chosen scenario and sends `scenarioId: null`.
  The API's Bean Validation text is then shown as is. (With `?scenario=99999` the page shows
  "No scenario with id 99999", which is fine.)
- **Fix:** the form takes the `scenario` parameter only if it is a whole number; anything else counts
  as "no scenario chosen". Test: `LaunchRunPage.test.tsx` "DEF-04 …".
- **Evidence:** [DEF-04-must-not-be-null.png](../manual/evidence/cycle-1/DEF-04-must-not-be-null.png).

## DEF-05
**"1 VUs" in the split preview** · Low · P4

- **Found by:** TC-20, the preview with 4 workers and 4 VUs: "Each worker runs 1 VUs for 10 s."
- **Expected:** "1 VU".
- **Fix:** one helper (`vusPerWorker`) writes "1 VU" / "2 VUs" for the launch preview and the run page
  ("1 (1 VU each)"). Test: `LaunchRunPage.test.tsx` "DEF-05 …".

## DEF-06
**Smoke test always prints "2 workers"** · Low · P4 (test tooling)

- **Found by:** reading `deploy/smoke/smoke.sh` while preparing the QA environment with 4 workers.
- **Actual:** the heading "== Load test (10 s, 2 workers, Demo Target)" is a fixed text. The run itself uses
  `SMOKE_WORKERS` workers (4 in the QA stack), so the log said 2 while 4 worked.
- **Fix:** the heading prints `$EXPECTED_WORKERS`.

## DEF-07
**A script can send load to any host; only *Target URL* is checked** · High · P2 · Deferred

- **Found by:** exploratory session ES-01, probe P3.
- **Steps:** create a scenario whose script calls `https://host.docker.internal:18543/actuator/health`
  instead of `__ENV.BASE_URL`. Start it with the allowed target `http://demo-target:8090`.
- **Expected (NFR-06):** no load reaches a host that is not allowed.
- **Actual:** the run is accepted and COMPLETED. k6 sent 745 requests to the other host. They failed only
  because that port listens on 127.0.0.1. The k6 network is not `internal`, so a script can reach any host.
- **Why deferred:** the requirements already name this gap (project overview §10.2) and leave the design to
  Sprint 3, with target verification (US-21). The options are an egress proxy with an allow-list, or
  checking the hosts in k6's output and aborting the run. Until then only signed-in developers can start
  runs, every start is audited, and the rate and duration limits apply. The risk is accepted in
  [strategy.md §5](../strategy.md#5-risk-analysis-and-priorities) (R4).
- **Evidence:** [P3-other-host.png](../exploratory/evidence/session-01/P3-other-host.png), run #18, its k6
  output (`sh testing/qa-env.sh raw DIR`, file `run-18-*.json.gz`: 745 requests with status 0).
- **Fix (Sprint 3):** US-21 lets runs load only verified hosts; T-06 makes the worker read the `url` of every
  request k6 reports and stop k6 at the first host other than the run's verified one. The run fails with a
  reason naming both hosts, and the audit log records `egress.violation`. Tests: `RunEgressApiTests`,
  `SegmentExecutorTest`, `MetricsReporterTest`, `K6JsonTailerTest`, `EgressCheckTest`. Pre-check on a
  throwaway stack (9 Dec, 2 workers, a second web server as the other host): the run was FAILED 0.84 s
  after its first request to the other host, which received 20 requests in 0.5 s; the same script without
  that call COMPLETED. Retest: TC-32 and ES-02 in cycle 3.
- **Retest, ES-02 part (10 Dec, QA stack):** 10 of 10 probes that send HTTP or WebSocket requests to another
  host were stopped (`http.get`, `http.batch`, `http.asyncRequest`, `setup()`, `teardown()`, WebSocket,
  user-info tricks, script options that try to drop or overwrite the `url` tag, 500 iterations/s, a metrics
  flood): median 0.73 s from the first foreign request to FAILED, at most 1.24 s, 1 to 194 requests reached
  the other host ([session-02.md](../exploratory/session-02.md)). The session found DEF-12 to DEF-14. TC-32
  was run in cycle 3.
- **Retest, cycle 3 (31 Dec): PASS.** TC-32: the run was FAILED 0.4 s after its start, the reason names both hosts, no k6
  container was left, and the audit log has `egress.violation`. The ES-02 probes repeated
  ([probes.json](cycle-3/es-02/probes.json)): again 10 of 10 stopped, median 1.0 s, at most 2.8 s, 1 to 123 requests reached
  the other host.
- **Residual risk (accepted, T-06 decision "URL only"):** detection, not prevention: about a second of
  requests reaches the other host before k6 stops. A request `name` tag that is not the real URL, or the
  `hosts` option, hides where a request went (both confirmed by ES-02); a gRPC connect without a call is
  not seen either ([DEF-13](#def-13)). An egress proxy on an internal k6 network would close all three; it
  is future work.

## DEF-08
**A run in which every request failed looks like a good run** · Medium · P2

- **Found by:** exploratory session ES-01, the page of run #18 (probe P3).
- **Steps:** start a run whose requests all fail (for example a target that does not answer). Open the run page.
- **Expected:** at a glance it is clear that the run did not measure the system: the requests failed.
- **Actual:** a green COMPLETED badge and p95 / p99 / median of **0 ms**. Only the "Error rate 100 %"
  tile tells the truth. k6 counts failed connections with a duration of 0, so the percentiles look excellent.
- **Fix:** when 10 % or more of the counted requests failed, the run page shows a warning above the
  numbers. It says how many requests failed and that the response times include the failed requests.
  Test (`RunPage.test.tsx`, BVA on the 10 % threshold): 0 %, 9.9 %, 10 % and 100 %.
- **Evidence:** [P3-other-host.png](../exploratory/evidence/session-01/P3-other-host.png).

## DEF-09
**A start refused for an unusable target URL is not in the audit log** · Medium · P2

- **Found by:** experiment KPI-6 in cycle 2 (equivalence classes of target URLs). The script compares the
  refused starts with the `run.refused` entries of the audit log: 23 starts were refused, 19 were audited.
- **Steps:** start a run with the target `http://demo-target@evil.test`, `http://evil.test#@demo-target`,
  `ftp://demo-target` or `demo-target:8090`. Open the audit log, action *Run refused*.
- **Expected (US-22 notes, NFR-06):** "Every rejection goes to the audit log". These four URLs are typical
  attempts to get round the host check, so the operator must see them.
- **Actual:** 400 with the right message, but no audit entry. Refusals for a host that is not allowed and for
  the limits were audited.
- **Root cause:** `RunService.start` audits in its host and limit checks, but the URL is parsed before them
  (`TargetUrl.parse`), and a parse error went straight to the client.
- **Fix:** a URL that cannot be used is audited as `run.refused` with reason `invalid_target`, the URL (at most
  200 characters) and the error, then refused as before. Test: `RunApiTests`
  "aTargetUrlThatCannotBeUsedIsRefusedAndWrittenToTheAuditLog" (the 4 URLs above).
- **Retest:** KPI-6 repeated on the rebuilt Control Service: 23 refused, 23 audited. PASS.
- **Evidence:** [kpi6-before-def-09-fix.csv](cycle-2/kpi6-before-def-09-fix.csv) and the script's output "22 of 45
  accepted; 19 refusals in the audit log"; after the fix [kpi6-allow-list.csv](cycle-2/kpi6-allow-list.csv), "42 refusals"
  (19 earlier + 23 new).

## DEF-10
**A status or version badge is cut ("CANCE…") when a long cell squeezes its column** · Low · P3

- **Found by:** TC-23 in cycle 2. The run list filtered by CANCELLED showed "CANCE…" in every row; in cycle 1
  the same page showed "CANCELLED". The difference: the KPI-6 runs of cycle 2 have long target URLs
  (`…/products?page=9`), which take the width of the table.
- **Steps:** have a run with a long target URL; open *Runs* at 1 280 px.
- **Expected:** the status is readable in full in every row.
- **Actual:** "CANCE…" ([DEF-10-cut-status.png](cycle-2/DEF-10-cut-status.png)). A new e2e check (below) found the
  same in three more places: the version badge "v3" in the scenario list at 360 px (7 of 18 px shown), "LOST" on
  the workers page at 360 and 768 px, and "FINISHED" in the segment table at 1 280 px.
- **Root cause:** a Mantine badge hides what does not fit (`overflow: hidden`, ellipsis), so a table may shrink it
  below the width of its text.
- **Fix:** one rule in the theme (`web/src/theme.ts`): a badge is never narrower than its text; the other cells
  wrap instead. Test: the e2e test "shows the text of every badge" (every page × 3 widths) now also fails if any
  badge label is cut. It failed 4 times before the fix and passes after it.
- **Retest:** TC-23 repeated on the rebuilt UI: "CANCELLED" in full
  ([TC-23-cancelled.png](../manual/evidence/cycle-2/TC-23-cancelled.png)). PASS.
- **Why the automation missed it:** the e2e check looked at the badge colours only, not at their width. A
  layout problem that depends on the data is found by looking at real pages with real data; the check now
  covers it.

## DEF-11
**A viewer sees the login of every scenario's and version's author** · Medium · P1

- **Found by:** the API documentation review (8 Dec), while listing what the API does not do yet
  (`api-docs/guides/documentation-strategy.md#known-gaps`).
- **Steps:** sign in as a VIEWER; `GET /api/v1/scenarios`, `GET /api/v1/scenarios/{id}` and
  `GET /api/v1/scenarios/{id}/versions`; or open *Scenarios* in the web app.
- **Expected:** logins are masked for viewers (`d***`), as on runs, the live view and targets.
- **Actual:** `createdBy` is the full login, e.g. `dana`.
- **Why it matters:** logins are personal data; the rule is that viewers see them masked everywhere.
- **Fix (Sprint 3, T-18):** `ScenarioMasking` masks `createdBy` with the shared login rule (`LoginMasking`)
  in the scenario list, a scenario (its author and its newest version's author), the version list and one
  version. Tests: `ScenarioMaskingApiTests` (all four endpoints as viewer, developer and admin),
  `ScenarioMaskingTest`; Postman folder 8 has a masking check per endpoint. The API-docs known gap is closed
  (API 1.2.0).
- **Retest, cycle 3 (31 Dec): PASS.** TC-03: every login a viewer sees is `q***`, on the scenario, the runs and a run; Postman folder 8 passes.

---

## DEF-12
**A script importing a `k6/x/…` extension makes k6 download and try to run a custom k6 binary** · Medium · P1

- **Found by:** exploratory session ES-02, probe E10 ([session-02.md](../exploratory/session-02.md)).
- **Steps:** create a scenario with `import redis from 'k6/x/redis';` and start it against the Demo Target.
- **Expected:** k6 refuses the unknown module without any network call; the platform runs only the pinned
  k6 image.
- **Actual:** the run fails with "exit code 107: the script threw an error". k6 2.4.0 has *automatic
  extension resolution* on by default: it asked Grafana's build service for a k6 binary with the Redis
  extension and got a download address on S3. It failed only because the k6 container's root file system is
  read-only (`mkdir /home/k6/.cache: read-only file system`). Evidence:
  [E10-extension-resolution.txt](../exploratory/evidence/session-02/E10-extension-resolution.txt).
- **Why it matters:** k6 itself reaches the internet from the k6 network, outside egress control (T-06).
  If the container's file system were ever writable, k6 would run a binary that nobody reviewed, and its
  modules (Redis, TCP, …) open connections that write no `url`, so egress control could not see them.
- **Fix:** the worker sets `K6_AUTO_EXTENSION_RESOLUTION=false` in every k6 container, over anything in the
  assignment (`K6ContainerRunner.FIXED_ENV`). k6 now makes no network call and stops with "unknown modules
  [\"k6/x/redis\"]". Tests: `K6CommandTest` (the environment, also when the assignment tries to set it),
  `K6ContainerRunnerTest` (every container has it; a real k6 2.4.0 container with a `k6/x/redis` import
  stops with "unknown modules" and its log has no trace of extension resolution; the same test fails with
  the old behaviour). Retest: probe E10 of ES-02 in cycle 3.

---

## DEF-13
**A gRPC `connect` without a call reaches any host and is not detected** · Medium · P3

- **Found by:** exploratory session ES-02, probe E11.
- **Steps:** a script that calls the target and, from its 4th iteration on,
  `client.connect('foreign:80', { plaintext: true })` with `k6/net/grpc`, without invoking any method.
- **Expected:** the run is stopped like for any request to another host.
- **Actual:** the run COMPLETED; 32 connections (each an HTTP/2 handshake) reached the other host in 15 s with
  2 VUs. A connect writes no `grpc_req_duration` point, so the worker's URL check never sees it.
- **Why it matters:** a third way round the URL-only check, next to the accepted `name` tag and `hosts`
  gaps (T-06.3). It sends connections, not requests, so it does less harm than those two.
- **Possible fix:** none at the URL level. Closed by checking the IP addresses k6 connects to or by an egress
  proxy on an internal k6 network, both future work of T-06.
- **Risk decision (26 Dec 2026): accepted, stays open.**
  - *Why not now:* the proxy is a new container in every deployment and changes how k6 reaches each target, so it
    would need the performance experiments again. That is out of proportion to a gap that opens connections only.
  - *What limits it:* only a signed-in DEVELOPER or ADMIN can write such a script; versions are immutable and name
    their author; every start is in the audit log; duration, CPU and memory of k6 are limited, and an admin or
    developer can cancel the run. The rate limit does not count connections.
  - *When to decide again:* before people who do not trust each other share an installation, or when the egress proxy
    is built.

---

## DEF-14
**Deleting a verified target does not stop the runs that load it** · Low · P3

- **Found by:** exploratory session ES-02, probe V3.
- **Steps:** start a 20 s run against the Demo Target; after 6 s, delete the Demo Target as admin.
- **Expected:** the load stops, because the host is no longer a verified target (or the delete is refused
  while a run loads the host).
- **Actual:** the delete succeeds (204), the run goes on to COMPLETED; only new runs are refused.
- **Why it matters:** the owner of a host who deletes the target, for example during an incident, likely
  expects the load to stop. A run lasts at most 30 min (US-22), so the harm is bounded.
- **Fix (Sprint 5):** deleting a target cancels its QUEUED and RUNNING runs in the same transaction, whoever started
  them, so the workers stop k6 within about 10 s as after *Cancel run*. A run that is being started at that moment is
  saved first and then cancelled too. The run page says that the target was deleted and by whom
  (`cancelledWithTarget`), the audit entry `run.cancelled` has `"reason": "target_deleted"` and the target, and the
  confirmation on *Targets* names the runs before the delete. Tests: `TargetDeletionApiTests` (running and queued
  runs, other runs untouched, a refused delete cancels nothing, viewer), `TargetDeletionConcurrencyTests` (the race);
  both fail with the old behaviour. Web: `TargetsPage.test.tsx`, `RunPage.test.tsx`, `targets.spec.ts`.
- **Retest, cycle 3 (31 Dec): PASS.** TC-48: the run was CANCELLED 2.4 s after the delete and its page says why; probe V3: CANCELLED.

---

## DEF-15
**The warm-up shading hides chart lines in the dark theme** · Low · P3

- **Found by:** TC-43, screenshot in the dark theme ([shot](../manual/evidence/cycle-3/TC-43-warn-dark.png)).
- **Steps:** set the system to the dark theme; open a run longer than its warm-up; look at *Second by second*.
- **Expected:** a light tint behind the lines, as in the light theme.
- **Actual:** the first 10 s and the seconds after the planned end are a bright grey block. Lines, grid and the label
  "Baseline p95 …" are hard to see on it.
- **Cause:** the shading has a fixed light colour (`--mantine-color-gray-3`, `web/src/runs/PerSecond.tsx`). The automated
  contrast check covers text, not chart areas.
- **Why it matters:** cosmetic; the results above the chart and the table of every second are not affected.
- **Fix (Sprint 7):** the shading has its own colour per theme (`--ltp-chart-shading` in `web/src/theme.ts`). No automated test: the
  contrast check does not cover chart areas; the retest looks at the screen.
- **Retest, cycle 3 (1 Jan): PASS.** Dark theme: the shading is a dark grey just lighter than the page, every line is visible
  ([shot](cycle-3/fixes/run-dark.png)).

---

## DEF-16
**Signing out while a page is open logs two errors with a stack trace** · Low · P3

- **Found by:** reading the Control Service's log after cycle 3: two ERROR lines at the time of TC-06.
- **Steps:** sign in, open any page, *Sign out*; read the log of the Control Service. Repeated 25 times: 34 ERROR lines.
- **Expected:** no error: signing out is normal use.
- **Actual:** `AuthorizationDeniedException: Access Denied` twice, "the response is already committed". The user sees nothing;
  the sign-out itself works.
- **Cause:** every page keeps a live stream open. Signing out ends it, and the server's last internal step for the stream
  (an asynchronous dispatch) is checked again, now without a user (`SecurityConfig` has no rule for this kind of dispatch).
- **Why it matters:** false alarms hide real errors in the log.
- **Fix (Sprint 7):** `SecurityConfig` lets the asynchronous dispatch of a request that was already checked pass. The request itself is
  still checked, so nothing is open that was closed before. Test: `LiveStreamApiTests.aStreamThatEndsAfterTheSignOutIsNotRefused`, fails
  without the fix.
- **Retest, cycle 3 (1 Jan): PASS.** 25 sign-outs with the live overview open: no ERROR line (before: 34).

---

## DEF-17
**The last seconds of a run are lost without a message when the Control Service is away at its end** · Medium · P1

- **Found by:** exploratory session ES-03, probes R3 and R10 ([session-03.md](../exploratory/session-03.md)).
- **Steps:** start a 20 s run on 2 workers for a scenario with a baseline; 4 s before its end run
  `docker restart ltp-qa-control-1`.
- **Expected:** the workers deliver the last seconds when the service is back; or the run says that seconds are missing, and gets
  no PASS or FAIL from the rest.
- **Actual:** 3 of 3 ordinary restarts (away 14 to 15 s): the run is COMPLETED with the verdict PASS, but its results cover 4 to 5 s
  instead of 9. Only the workers' logs say "6 second(s) of metrics could not be delivered and are lost". With an outage of 35 s
  the results covered 2 s, still PASS, and the page said that both workers "were lost", although both had run to the end
  ([shot](../exploratory/evidence/session-03/R3-run-page.png)).
- **Cause:** while k6 runs, a worker keeps up to 10 min of seconds and sends them later. After k6 has ended it tries for only 7 s
  (`MetricsReporter.FLUSH_RETRIES`) and then drops them; the end of the segment is reported for 15 s
  (`SegmentExecutor.FINISH_RETRIES`). Neither the summary nor the verdict checks how many seconds are there.
- **Why it matters:** a quality gate can pass, or fail, on a part of the data, and nobody notices. It needs an outage at the very
  end of a run; runs that go on after the restart lose nothing (ES-03, R1, R2, R8, R9).
- **Severity:** Medium, like DEF-08 (a bad run that looks good). Workaround: start the run again after a restart.
- **Fix (Sprint 7):** four changes.
  1. Workers keep trying for 2 minutes instead of 7 s and 15 s, for the last seconds and for the report of the end (`Patience`).
  2. If seconds are still missing, the run is FAILED, its verdict and gate are ERROR, and the reason says how many seconds did not arrive.
  3. After its own start the Control Service waits 13 s before it marks a silent worker LOST (observation O-3 of ES-03).
  4. An idle worker that still owns a segment of a run past its planned end fails the run; before, the run was COMPLETED.

  Tests: `PatienceTest`, `MetricsReporterTest`, `SegmentExecutorTest`, `HeartbeatMonitorTest`, `RunReassignApiTests`.
- **Retest, cycle 3 (1 Jan): PASS.** R10, three restarts 4 s before the end, away 18 to 111 s (the browser suite ran on the same machine, so two
  were slow): COMPLETED, no second lost. R3, away 107 s: the same. In every segment the platform has exactly as many requests as k6's own output
  ([requests.csv](cycle-3/fixes/es-03/requests.csv)). R11, away for 259 s, more than the workers wait: **FAILED**, verdict and gate ERROR
  ([shot](cycle-3/fixes/es-03/R11-run-page.png)).

---

## DEF-18
**The run page throws away its results when one read fails** · Low · P3

- **Found by:** exploratory session ES-03, probe R1.
- **Steps:** open the page of a running run; restart the Control Service.
- **Expected:** the page keeps the last values with the warning "Live data is unavailable", as the live overview does.
- **Actual:** after about 3 s everything is replaced with "Could not load the run (HTTP 502)."
  ([shot](../exploratory/evidence/session-03/R1-run-page-while-down.png)).
- **Cause:** `RunPage.tsx` shows the error whenever the latest read failed, also when it still has the data of the read before.
- **Why it matters:** the user loses sight of a run that goes on. Nothing is lost on the server.
- **Fix (Sprint 7):** the page shows the error only when it has no data yet; otherwise the values stay and the warning says that they may be
  old. Test: `RunPage.live.test.tsx`.
- **Retest, cycle 3 (1 Jan): PASS.** R1, away 107 s: the page kept its values under "Live data is unavailable"
  ([shot](cycle-3/fixes/es-03/R1-run-page-while-down.png)).

---

## Issue drafts

Copy each block into a new issue at https://github.com/UndeswardLicht/orchestration-platform/issues/new.
Add the labels `defect` and the severity label. Then write the issue number in the table above.

<details><summary>DEF-01 · labels: defect, severity:high</summary>

```
Title: DEF-01 A run sometimes fails with "Cannot start k6: NoHttpResponseException"

Found in test cycle 1 (testing/execution/cycle-1.md), TC-17 and TC-21: 2 of 13 runs.

Steps
1. Leave a worker idle for more than 10 s.
2. Start a run that uses this worker.

Expected: the run becomes RUNNING.
Actual: FAILED — "Cannot start k6: org.apache.hc.core5.http.NoHttpResponseException: socket-proxy:2375 failed to respond".

Cause: HAProxy in the socket proxy closes idle keep-alive connections after 10 s. docker-java reuses the
closed pooled connection without checking it; the HTTP client retries only GET and only once, and the
pool can hold several dead connections.
Fix: StaleConnectionRetryingHttpClient wraps the Docker HTTP client and sends a request up to 4 times
when the connection was closed before an answer (StaleConnectionRetryingHttpClientTest).
A first fix (one retry of create/start/stop in K6ContainerRunner) failed its retest: 4 of 9 KPI runs.
Details: testing/execution/defects.md#def-01
```
</details>

<details><summary>DEF-02 · labels: defect, severity:medium</summary>

```
Title: DEF-02 Duration 0 is silently changed to 1 s and the run starts

Found in test cycle 1, TC-17 (boundary value analysis, 0 is just below the valid range 1–1800 s).
Steps: Start a run, duration 0, Start run.
Expected: refused with a message at the field.
Actual: the field changes 0 to 1 when it loses focus, and a 1-second run starts.
Details: testing/execution/defects.md#def-02
```
</details>

<details><summary>DEF-03 · labels: defect, severity:low</summary>

```
Title: DEF-03 Fewer VUs than workers: the preview says "0–1 VUs" instead of warning

Found in test cycle 1, TC-14 (boundary value analysis, VUs = workers − 1).
Steps: Start a run, 3 VUs, 4 workers; read the preview line.
Expected: a warning that every worker needs at least one VU.
Actual: "Each worker runs 0–1 VUs". (Start run is refused correctly with "At least 4, one per worker.")
Details: testing/execution/defects.md#def-03
```
</details>

<details><summary>DEF-04 · labels: defect, severity:low</summary>

```
Title: DEF-04 "Must not be null." under Scenario after a broken link

Found in test cycle 1 (TC-21, first try).
Steps: open /runs/new?scenario=abc, Start run.
Expected: "Choose a scenario."
Actual: "Must not be null." (the API's validation text).
Details: testing/execution/defects.md#def-04
```
</details>

<details><summary>DEF-05 · labels: defect, severity:low</summary>

```
Title: DEF-05 "1 VUs" in the split preview

Found in test cycle 1, TC-20. With 4 VUs on 4 workers the preview says "Each worker runs 1 VUs".
Expected: "1 VU".
```
</details>

<details><summary>DEF-07 · labels: defect, severity:high, security</summary>

```
Title: DEF-07 A script can send load to any host; only Target URL is checked

Found in exploratory session ES-01 (testing/exploratory/session-01.md, probe P3).
Steps: a scenario whose script calls https://host.docker.internal:18543/... instead of __ENV.BASE_URL;
start it with the allowed target http://demo-target:8090.
Expected (NFR-06): no load reaches a host that is not allowed.
Actual: the run is accepted; k6 sent 745 requests to the other host. The k6 network is not internal.
Deferred to Sprint 3 with US-21 (project overview §10.2: egress proxy or host check of k6 output).
Details: testing/execution/defects.md#def-07
```
</details>

<details><summary>DEF-08 · labels: defect, severity:medium</summary>

```
Title: DEF-08 A run in which every request failed looks like a good run

Found in exploratory session ES-01. A run whose requests all failed shows a green COMPLETED badge and
p95 0 ms; only the error-rate tile shows 100 %.
Expected: a clear warning that the requests failed and that the response times include them.
Details: testing/execution/defects.md#def-08
```
</details>

<details><summary>DEF-09 · labels: defect, severity:medium</summary>

```
Title: DEF-09 A start refused for an unusable target URL is not in the audit log

Found in test cycle 2 by experiment KPI-6: 23 starts refused, only 19 audited.
Steps: start a run with target http://demo-target@evil.test (or http://evil.test#@demo-target,
ftp://demo-target, demo-target:8090); open the audit log, action "Run refused".
Expected: every rejection is audited (US-22, NFR-06).
Actual: 400 with the right message, but no audit entry.
Fix: RunService audits a target URL that cannot be parsed as run.refused (reason invalid_target).
Details: testing/execution/defects.md#def-09
```
</details>

<details><summary>DEF-10 · labels: defect, severity:low</summary>

```
Title: DEF-10 A status or version badge is cut ("CANCE...") when a long cell squeezes its column

Found in test cycle 2, TC-23: the run list shows "CANCE..." when rows have long target URLs.
Also "v3" (scenario list, 360 px), "LOST" (workers, 360/768 px), "FINISHED" (segments, 1280 px).
Expected: the badge text is readable in full.
Fix: badges are never narrower than their text (theme); e2e "shows the text of every badge" checks it.
Details: testing/execution/defects.md#def-10
```
</details>

<details><summary>DEF-06 · labels: defect, severity:low</summary>

```
Title: DEF-06 Smoke test always prints "2 workers"

deploy/smoke/smoke.sh prints the fixed heading "Load test (10 s, 2 workers …)" although the run uses
SMOKE_WORKERS workers (4 in the QA stack).
```
</details>

<details><summary>DEF-11 · labels: defect, severity:medium</summary>

```
Title: DEF-11 A viewer sees the login of every scenario's and version's author

GET /api/v1/scenarios, /scenarios/{id} and /scenarios/{id}/versions return createdBy in full
(e.g. "dana") to a VIEWER. Runs, live view and targets mask logins for viewers ("d***").
Expected: createdBy masked for VIEWER everywhere.
Details: testing/execution/defects.md#def-11
```
</details>

<details><summary>DEF-12 · labels: defect, severity:medium</summary>

```
Title: DEF-12 A script importing a k6/x extension makes k6 download and try to run a custom k6 binary

k6 2.4.0 resolves extension modules automatically: with import redis from 'k6/x/redis', k6 asks
Grafana's build service for a custom binary and downloads it. Only the read-only root file system
of the k6 container stops it from running it.
Expected: no network call; k6 refuses the unknown module.
Fix: K6_AUTO_EXTENSION_RESOLUTION=false in every k6 container.
Details: testing/execution/defects.md#def-12
```
</details>

<details><summary>DEF-13 · labels: defect, severity:medium</summary>

```
Title: DEF-13 A gRPC connect without a call reaches any host and is not detected

client.connect('foreign:80') from k6/net/grpc, without a call, writes no request metric. The run
COMPLETED; 32 connections reached the other host in 15 s with 2 VUs.
Expected: the run is stopped like for any request to another host.
Details: testing/execution/defects.md#def-13
```
</details>

<details><summary>DEF-14 · labels: defect, severity:low</summary>

```
Title: DEF-14 Deleting a verified target does not stop the runs that load it

Delete the target while a run loads it: 204, and the run goes on to COMPLETED.
Expected: the load stops (or the delete is refused while a run loads the host).
Details: testing/execution/defects.md#def-14
```
</details>

<details><summary>DEF-15 · labels: defect, severity:low</summary>

```
Title: DEF-15 The warm-up shading hides chart lines in the dark theme

In the dark theme the warm-up part of the run charts is a bright grey block; lines and labels on it are hard to see.
Expected: a light tint, as in the light theme.
Details: testing/execution/defects.md#def-15
```
</details>

<details><summary>DEF-16 · labels: defect, severity:low</summary>

```
Title: DEF-16 Signing out while a page is open logs two errors with a stack trace

Sign in, open any page, sign out: the Control Service logs AuthorizationDeniedException twice. The user sees nothing.
Expected: no error in the log.
Details: testing/execution/defects.md#def-16
```
</details>

<details><summary>DEF-17 · labels: defect, severity:medium</summary>

```
Title: DEF-17 The last seconds of a run are lost without a message when the Control Service is away at its end

Restart the Control Service 4 s before the end of a run: 3 of 3 runs lost 5 to 7 s per worker, and still got the verdict PASS.
Expected: the workers deliver the seconds later, or the run says that seconds are missing and gets no PASS or FAIL.
Details: testing/execution/defects.md#def-17
```
</details>

<details><summary>DEF-18 · labels: defect, severity:low</summary>

```
Title: DEF-18 The run page throws away its results when one read fails

Restart the Control Service while the page of a running run is open: the page shows only "Could not load the run (HTTP 502)."
Expected: the last values stay, with a warning, as on the live overview.
Details: testing/execution/defects.md#def-18
```
</details>
