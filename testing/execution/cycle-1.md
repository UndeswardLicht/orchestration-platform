# Test cycle 1 — execution report

| | |
|---|---|
| **Date** | 2026-12-05, 16:04–16:38 (local time; UTC+1) |
| **Build** | commit `4996212` (main), images `ltp/*:qa` built from it by `sh testing/qa-env.sh up` |
| **Environment** | QA stack `ltp-qa` on Docker Engine 29.9.3 (Windows 11, WSL 2): Control Service, 4 workers (1 CPU, 512 MB for k6 each), PostgreSQL 18.7, Caddy (HTTPS on `localhost:18543`), Demo Target, socket proxy v0.5.0. k6 `grafana/k6:2.4.0` |
| **Clients** | Chromium 159 driven by Playwright 1.65.1 (manual cases); Newman 6.2.3 (API); Node 24.11 |
| **Executed by** | Claude (AI assistant), with the Playwright helper [capture.mjs](../manual/capture.mjs). Verdicts are Claude's, made from the recorded observations and screenshots. The project author spot-checks the evidence. |
| **Entry criteria** | met: the build passed the pipeline (unit, integration, e2e, image scans); the smoke cases TC-01/07/12/15 passed ([strategy.md §6](../strategy.md#6-entry-and-exit-criteria)) |

## Summary

| Measure | Value |
|---|---|
| Manual cases executed | 28 of 28 (100 %) |
| Passed / failed (final) | 26 / 2 |
| Passed at the first attempt | 25 of 28 (89 %) |
| P1 cases passed | 12 of 14 |
| API tests (Newman) | 83 requests, 239 assertions, 0 failed, 39.7 s ([report](cycle-1/newman-cli.txt), [JUnit](cycle-1/newman-junit.xml)) |
| Defects found | 5 by the cases and a review of the test tooling: 1 High, 1 Medium, 3 Low. 3 more on the same build by exploratory session [ES-01](../exploratory/session-01.md): 1 High, 1 Medium, 1 Low (DEF-04, first seen when the helper opened a broken link in TC-21) ([defects.md](defects.md)) |
| Runs started in the cycle | 13: 5 COMPLETED, 6 CANCELLED (on purpose), 2 FAILED (DEF-01) |
| Time | 34 min in all; 5 min 14 s of it the helper driving the browser |

**Exit criteria not met** ([strategy.md §6](../strategy.md#6-entry-and-exit-criteria)): a High defect is open (DEF-01),
and 2 P1 cases fail. Hence cycle 2 after the fixes ([cycle-2.md](cycle-2.md)).

## Results per case

*First attempt* is the verdict before any retry; *Final* is the verdict at the end of the cycle.
Screenshots are in [manual/evidence/cycle-1/](../manual/evidence/cycle-1/); everything the helper
read from the pages is in [observations.json](../manual/evidence/cycle-1/observations.json). The same table as
data: [cycle-1-results.csv](cycle-1-results.csv).

| Case | Priority | First attempt | Final | Defect | What was observed |
|---|---|---|---|---|---|
| TC-01 | P1 | PASS | PASS | | scenario list, menu with Audit log ([shot](../manual/evidence/cycle-1/TC-01-signed-in.png)) |
| TC-02 | P1 | PASS | PASS | | "Invalid login or password" for both; `/runs` → sign-in |
| TC-03 | P1 | PASS | PASS | | no buttons that change data; launch page: "Your role (VIEWER) can view runs but not start them." |
| TC-04 | P2 | PASS | PASS | | limits as text, "Only an administrator can change the limits.", no Audit menu |
| TC-05 | P2 | PASS | PASS | | `/runs/1` → sign-in → `/runs/1` |
| TC-06 | P2 | PASS | PASS | | after Back no data, only a blank page or sign-in |
| TC-07 | P1 | PASS | PASS | | list shows the new scenario V1; script unchanged |
| TC-08 | P2 | PASS | PASS | | "Enter a name."; "A scenario named 'MANUAL TC-07 …' already exists" |
| TC-09 | P1 | PASS | PASS | | "Save as version 2"; version 1 shows the original script, read-only |
| TC-10 | P3 | PASS | PASS | | *Save* disabled without changes |
| TC-11 | P3 | PASS | PASS | | dialog "Discard your changes?" |
| TC-12 | P1 | PASS | PASS | | "4 ONLINE — 4 CPUs free for runs", heartbeats "just now" |
| TC-13 | P2 | PASS | PASS | | OFFLINE 0.1 s after `docker stop` (it deregisters on SIGTERM), ONLINE 16 s after the start, same entry |
| TC-14 | P1 | **FAIL** | **FAIL** | [DEF-03](defects.md#def-03) | 3 VUs on 4 workers: preview "0–1 VUs", no warning before *Start run* |
| TC-15 | P1 | PASS | PASS | | QUEUED 0.7 s → RUNNING 4.9 s → COMPLETED 36.9 s, without a reload |
| TC-16 | P1 | PASS | PASS | | p50 16.5 ≤ p95 28.6 ≤ p99 282 ms, 0 % errors, 4 segments FINISHED exit 0. See note 1 |
| TC-17 | P1 | **FAIL** | **FAIL** | [DEF-02](defects.md#def-02), [DEF-01](defects.md#def-01) | 1 801 refused, 1 800 accepted; **0 became 1 s and started run #7**, which then FAILED (DEF-01) |
| TC-18 | P1 | PASS | PASS | | 2 000 and 1 001 refused, "the limit is 1 000 requests/s per run"; 1 000 started run #13 |
| TC-19 | P1 | PASS | PASS | | example.com, ftp://, no scheme refused with their own message; `DEMO-TARGET` accepted |
| TC-20 | P2 | PASS | PASS | [DEF-05](defects.md#def-05) | "5 workers were requested, but only 4 are free …"; the preview for 4 says "1 VUs" |
| TC-21 | P1 | **FAIL** | PASS | [DEF-01](defects.md#def-01) | first try: run #10 FAILED at the start (DEF-01). Retry: run #12 CANCELLED 4.0 s after the click, "Cancelled by qa-dev-…", workers ONLINE |
| TC-22 | P1 | PASS | PASS | | worker killed: LOST after 13.9 s, segment attempt 2 on another worker after 15.0 s, run COMPLETED, marked reassigned |
| TC-23 | P3 | PASS | PASS | | COMPLETED 5, CANCELLED 4, all 11 — the runs started until then |
| TC-24 | P2 | PASS | PASS | | limit 500 saved; 600 refused naming 500; run 1 still shows its limit 1 000; 1 000 restored |
| TC-25 | P3 | PASS | PASS | | 0 and 100 001 → "A whole number from 1 to 100 000."; 9 s refused; 1 and 100 000 saved |
| TC-26 | P3 | PASS | PASS | | 8 "Run refused" entries with reason, limit and requested value; limit changes with old and new value |
| TC-27 | P3 | PASS | PASS | | 360 px: burger menu, no horizontal overflow on the launch and run pages |
| TC-28 | P4 | PASS | PASS | | "Page not found" with a way back; "Run not found" |

**Notes**
1. *TC-16, test case corrected.* The case expected "the sum of the workers' requests equals the total". The
   workers sent 1 192 requests; the summary counts 697. That is right: the summary leaves out the warm-up
   (first 10 s) and the seconds after the planned duration, and the page says so. The expected result
   contradicted US-10, so the test case was corrected ([test-cases.md](../manual/test-cases.md#tc-16)), not the product.
2. *TC-18 and TC-24 repeated.* The helper stopped in the middle of the first TC-24 try (a selector error)
   and left the limit at 500 requests/s. TC-14, TC-18 and TC-24 had run against that limit. The limit was
   reset to 1 000, the helper fixed, and TC-18 and TC-24 repeated (16:37). TC-14 does not depend on the
   limit; its failure stands.
3. *Tooling attempts.* Before this run the helper was made to work in three short tries (wrong selectors).
   Those tries left scenarios named `MANUAL TC-07 …` in the database; they do not change any verdict.

## Retest plan
DEF-01 to DEF-06 and DEF-08 are fixed in the code, each with a test. DEF-07 is deferred with a reason ([defects.md](defects.md)). Cycle 2 builds new images
and runs: every manual case again (full regression, not only the failed ones, because DEF-01 touches every
run), the Newman collection, and the KPI experiments, whose 30+ runs also check DEF-01.
