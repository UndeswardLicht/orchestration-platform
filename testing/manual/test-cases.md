# Manual test cases

Each case has an ID, a priority from the risk analysis ([strategy.md §5](../strategy.md#5-risk-analysis-and-priorities)),
the suite it belongs to, the requirement it checks, the test design technique it came from
([test-design.md](../test-design.md)), preconditions, steps and the expected result. Results of every
execution are in [execution/](../execution/); screenshots in [evidence/](evidence/).

**Priority:** P1 Critical (release blocker), P2 High, P3 Medium, P4 Low.
**Suite:** *Smoke* = run first on every new build (stop if one fails); *Regression* = full cycle.

**Common preconditions (all cases):** QA environment running (`sh testing/qa-env.sh up`, 4 workers
ONLINE), browser at https://localhost:18543 (Chromium, certificate of the local CA accepted), users from
[set-up](#set-up): `admin` (ADMIN), `qa-dev` (DEVELOPER), `qa-viewer` (VIEWER). Limits at their defaults:
1 000 requests/s, 1 800 s.

## Overview

| ID | Title | Priority | Suite | Requirement | Technique |
|---|---|---|---|---|---|
| [TC-01](#tc-01) | Admin signs in | P1 | Smoke | US-23 | Use case (happy path) |
| [TC-02](#tc-02) | Wrong password is refused without saying which part was wrong | P1 | Regression | US-23, NFR-05 | Equivalence partitioning |
| [TC-03](#tc-03) | Viewer sees no actions that change data | P1 | Regression | US-23 | Decision table (role × action) |
| [TC-04](#tc-04) | Developer sees the limits read-only | P2 | Regression | US-22, US-23 | Decision table (role × action) |
| [TC-05](#tc-05) | A deep link without a session leads to sign-in and back | P2 | Regression | US-23 | Use case (alternative flow) |
| [TC-06](#tc-06) | Sign-out ends the session | P2 | Regression | US-23 | Use case |
| [TC-07](#tc-07) | Create a scenario from the sample script | P1 | Smoke | US-01 | Use case (happy path) |
| [TC-08](#tc-08) | Scenario form refuses empty and duplicate names | P2 | Regression | US-01 | Equivalence partitioning |
| [TC-09](#tc-09) | Saving a changed script creates version 2; version 1 stays | P1 | Regression | US-02 | State transition (version) |
| [TC-10](#tc-10) | Saving an unchanged script creates no version | P3 | Regression | US-02 | Equivalence partitioning |
| [TC-11](#tc-11) | Leaving the editor with unsaved changes asks first | P3 | Regression | US-02 | Use case (alternative flow) |
| [TC-12](#tc-12) | Workers page shows 4 workers ONLINE with fresh heartbeats | P1 | Smoke | US-06 | Use case |
| [TC-13](#tc-13) | A stopped worker becomes LOST, a restarted one ONLINE again | P2 | Regression | US-06, NFR-04 | State transition (worker) |
| [TC-14](#tc-14) | Launch page previews the split per worker | P1 | Regression | US-05 | Boundary value (VUs vs workers) |
| [TC-15](#tc-15) | Start a run: QUEUED → RUNNING → COMPLETED, in the run list | P1 | Smoke | US-03 | State transition (run) |
| [TC-16](#tc-16) | Run page shows cluster and per-worker results | P1 | Regression | US-10, T-05 | Use case |
| [TC-17](#tc-17) | Duration at and above the limit | P1 | Regression | US-22 | Boundary value |
| [TC-18](#tc-18) | Request rate at and above the limit names the limit | P1 | Regression | US-22, NFR-06 | Boundary value |
| [TC-19](#tc-19) | A target host that is not allowed is refused | P1 | Regression | US-03, NFR-06 | Equivalence partitioning |
| [TC-20](#tc-20) | More workers than are free is refused | P2 | Regression | US-03 | Boundary value (workers vs free) |
| [TC-21](#tc-21) | Cancel a running run: CANCELLED within 10 s | P1 | Regression | US-04 | State transition (run) |
| [TC-22](#tc-22) | A worker lost during a run: segment reassigned, run completes | P1 | Regression | US-07, NFR-04 | State transition (segment) |
| [TC-23](#tc-23) | Run list filter by status | P3 | Regression | US-03 | Equivalence partitioning |
| [TC-24](#tc-24) | Admin lowers max requests/s; a later run is checked against it | P2 | Regression | US-22 | Cause–effect |
| [TC-25](#tc-25) | Settings refuse values outside their range | P3 | Regression | US-22 | Boundary value |
| [TC-26](#tc-26) | Audit log shows started and refused runs and limit changes | P3 | Regression | NFR-06 | Use case |
| [TC-27](#tc-27) | Run page and launch page at 360 px | P3 | Regression | US-25, NFR-08 | Use case × viewport |
| [TC-28](#tc-28) | Unknown address shows the "not found" page | P4 | Regression | US-25 | Error guessing |

## Set-up

1. `sh testing/qa-env.sh up`; `sh testing/qa-env.sh password` prints the admin password.
2. As admin, create the two users through the API (there is no user page yet): `POST /api/v1/users`
   `{"login": "qa-dev", "password": "<12+ characters>", "role": "DEVELOPER"}` and the same for
   `qa-viewer` with role `VIEWER`. [capture.mjs](capture.mjs) does this with a random password.

## Cases

### TC-01
**Admin signs in** · P1 · Smoke · US-23
- **Preconditions:** signed out.
- **Steps:** 1. Open https://localhost:18543. 2. Enter login `admin` and the admin password. 3. Press *Sign in*.
- **Expected:** the scenario list opens; the header shows `admin` and the role ADMIN; the menu has Scenarios,
  Runs, Workers, Settings, Audit.

### TC-02
**Wrong password is refused** · P1 · Regression · US-23, NFR-05 · EP: valid login + invalid password; unknown login
- **Steps:** 1. Sign in as `admin` with password `wrong-password`. 2. Sign in as `nobody` with any password.
- **Expected:** both times the same message *Invalid login or password*; the page stays on sign-in; no
  session (reloading `/runs` returns to sign-in).

### TC-03
**Viewer sees no actions that change data** · P1 · Regression · US-23 · decision table rules R1–R3
- **Preconditions:** signed in as `qa-viewer`; at least one scenario and one run exist.
- **Steps:** 1. Open Scenarios. 2. Open a scenario. 3. Open Runs, then a run. 4. Open `/runs/new` directly.
- **Expected:** no *New scenario*, *Save* or *Start a run* buttons; the script is read-only; no *Cancel*
  on a running run; `/runs/new` explains that the role does not allow starting runs. (The API refuses with
  403 anyway: Postman folder 7.)

### TC-04
**Developer sees the limits read-only** · P2 · Regression · US-22, US-23
- **Preconditions:** signed in as `qa-dev`.
- **Steps:** 1. Open Settings.
- **Expected:** the limits are shown; the fields are disabled and there is no *Save*; the Audit menu entry is missing.

### TC-05
**Deep link without a session** · P2 · Regression · US-23
- **Preconditions:** signed out; a run with id 1 exists.
- **Steps:** 1. Open https://localhost:18543/runs/1. 2. Sign in as `admin`.
- **Expected:** step 1 shows the sign-in page; after step 2 the run page of run 1 opens (not the start page).

### TC-06
**Sign-out ends the session** · P2 · Regression · US-23
- **Steps:** 1. Sign in as `admin`. 2. Choose *Sign out*. 3. Press the browser's Back button.
- **Expected:** sign-in page after step 2; after step 3 no data is shown, the sign-in page appears again.

### TC-07
**Create a scenario from the sample script** · P1 · Smoke · US-01
- **Preconditions:** signed in as `qa-dev`.
- **Steps:** 1. Scenarios → *New scenario*. 2. Name `Manual TC-07 <time>`. 3. Insert the sample script. 4. *Create*.
- **Expected:** the scenario list opens with the new scenario at version 1 (US-01 AC); opening it shows the script exactly as inserted.

### TC-08
**Empty and duplicate names are refused** · P2 · Regression · US-01 · EP: blank / unique / same name in other case
- **Steps:** 1. *New scenario* with only spaces as name and a script; *Create*. 2. Name = the name of TC-07 in capitals; *Create*.
- **Expected:** 1. a message under *Name* that it is required; nothing saved. 2. a message that a scenario of
  that name exists; nothing saved.

### TC-09
**Changed script → version 2, version 1 unchanged** · P1 · Regression · US-02 · state transition v1 → v2
- **Preconditions:** the scenario of TC-07 (version 1).
- **Steps:** 1. Open it, change `/products` to `/products/1` in the script. 2. Save. 3. Pick version 1 in the version picker.
- **Expected:** after 2: version 2 is shown as latest; after 3: version 1 shows the original script, read-only.

### TC-10
**Unchanged script → no new version** · P3 · Regression · US-02
- **Steps:** 1. Open the scenario of TC-09. 2. Save without changing anything (if the button is enabled).
- **Expected:** either *Save* is disabled while nothing changed, or saving reports that nothing changed; still version 2.

### TC-11
**Unsaved changes guard** · P3 · Regression · US-02
- **Steps:** 1. Open a scenario, type in the script. 2. Click *Runs* in the menu.
- **Expected:** a dialog asks whether to leave and lose the changes; *Stay* keeps the text.

### TC-12
**Workers ONLINE with fresh heartbeats** · P1 · Smoke · US-06
- **Steps:** 1. Open Workers. 2. Wait 5 s and look again.
- **Expected:** 4 workers ONLINE, each with CPUs, memory and version `qa`; the heartbeat time is at most a few seconds old and changes.

### TC-13
**Lost and back** · P2 · Regression · US-06, NFR-04 · state transition ONLINE → LOST → ONLINE
- **Steps:** 1. `sh testing/qa-env.sh compose stop worker` is too coarse: stop one container,
  `docker stop ltp-qa-worker-4`. 2. Watch Workers for 20 s. 3. `docker start ltp-qa-worker-4`; watch 20 s.
- **Expected:** that worker is LOST (or OFFLINE, if it deregistered on SIGTERM) within 15 s; after the start it is ONLINE again under the same name (no new entry).

### TC-14
**Split preview** · P1 · Regression · US-05 · BVA: VUs = workers − 1, = workers, = 400 on 4
- **Steps:** on *Start a run*, scenario of TC-07, workers 4: 1. VUs 3. 2. VUs 4. 3. VUs 400.
- **Expected:** 1. a message that every worker needs at least one VU; start disabled or refused. 2. 1 VU per
  worker. 3. 100 VUs per worker.

### TC-15
**Start a run** · P1 · Smoke · US-03 · run states QUEUED → RUNNING → COMPLETED
- **Steps:** 1. *Start a run*: scenario of TC-07, target `http://demo-target:8090`, constant VUs 40, 30 s, 4 workers. 2. *Start*. 3. Watch the run page. 4. Open Runs.
- **Expected:** the run page opens with QUEUED, turns RUNNING within a few seconds and COMPLETED after about 30 s
  without reloading; the run is first in the run list with status COMPLETED.

### TC-16
**Results of a run** · P1 · Regression · US-10, T-05
- **Preconditions:** the run of TC-15.
- **Steps:** 1. Open its page.
- **Expected:** summary with requests, requests/s, error rate 0 %, p50 ≤ p95 ≤ p99; a per-second chart or
  table; 4 segments, each FINISHED with exit code 0 and its own requests. The workers together sent at least as
  many requests as the summary counts: the summary leaves out the warm-up and the seconds after the planned
  duration, and says so under the numbers. *(Corrected after cycle 1: the first version expected equal
  numbers, which contradicts the warm-up rule of US-10.)*

### TC-17
**Duration at and above the limit** · P1 · Regression · US-22 · BVA on 1 800 s: 1 800 / 1 801; and 0
- **Steps:** *Start a run* with 2 workers, 4 VUs: 1. duration 1801. 2. duration 0. 3. duration 1800, start, then cancel at once.
- **Expected:** 1. refused, the message names the limit of 1 800 s. 2. refused (at least 1 s). 3. accepted (then CANCELLED).

### TC-18
**Rate at and above max requests/s** · P1 · Regression · US-22, NFR-06 · BVA on 1 000: 1 000 / 1 001; 2 000 (the AC)
- **Steps:** *Start a run*, profile *constant arrival rate*, 2 workers: 1. 2 000 iterations/s. 2. 1 001. 3. 1 000, start, cancel at once.
- **Expected:** 1 and 2 refused with a message naming the limit of 1 000 requests/s; 3 accepted. Each refusal is in the audit log (TC-26).

### TC-19
**Target host not allowed** · P1 · Regression · US-03, NFR-06 · EP: allowed host / other host / other scheme / malformed
- **Steps:** target 1. `http://example.com` 2. `ftp://demo-target` 3. `demo-target:8090` (no scheme) 4. `http://DEMO-TARGET:8090`.
- **Expected:** 1–3 refused with a message under *Target URL* (1 names the host and the allowed list); 4 accepted (host names ignore case).

### TC-20
**More workers than free** · P2 · Regression · US-03 · BVA: free = 4 → request 4 / 5
- **Steps:** *Start a run* with 5 workers and 5 VUs.
- **Expected:** refused with a message giving requested (5) and free (4) workers; with 4 the preview works.

### TC-21
**Cancel** · P1 · Regression · US-04 · RUNNING → CANCELLING → CANCELLED
- **Steps:** 1. Start a 120 s run on 2 workers. 2. When RUNNING, press *Cancel run* and confirm.
- **Expected:** CANCELLING at once, CANCELLED within 10 s; the page shows who cancelled; both workers ONLINE (free) again.

### TC-22
**Worker lost during a run** · P1 · Regression · US-07, NFR-04
- **Steps:** 1. Start a 90 s run on 2 workers. 2. When RUNNING, `docker kill` the container of one of its workers (name on the run page). 3. Watch the run page.
- **Expected:** that worker becomes LOST within 15 s; its segment gets attempt 2 on a free worker within 30 s
  of the loss; the run ends COMPLETED and is marked as reassigned.

### TC-23
**Run list filter** · P3 · Regression · US-03
- **Steps:** Runs → status filter: COMPLETED, then CANCELLED, then all.
- **Expected:** only runs of that status; the counts match the runs started in this cycle.

### TC-24
**Lower max requests/s** · P2 · Regression · US-22 · cause–effect: new limit → later starts only
- **Steps:** 1. As admin set max requests/s to 500, save. 2. As `qa-dev` start a run with rate 600 on 2 workers. 3. Open run 1 (started before step 1). 4. Restore 1 000.
- **Expected:** 1 saved; 2 refused naming 500; 3 the older run still shows its limit 1 000.

### TC-25
**Settings ranges** · P3 · Regression · US-22 · BVA: 0 / 1 / 100 000 / 100 001 requests/s; 9 / 10 s duration
- **Steps:** as admin enter each value and save.
- **Expected:** 0, 100 001 and 9 s refused with a message at the field; 1 and 100 000 accepted (restore 1 000 afterwards).

### TC-26
**Audit log** · P3 · Regression · NFR-06
- **Steps:** as admin open Audit; filter by action `run.refused`, then `limits.changed`.
- **Expected:** the refusals of TC-17/18/24 with their reason and who; the limit changes of TC-24/25 with old and new value.

### TC-27
**360 px** · P3 · Regression · US-25, NFR-08
- **Steps:** narrow the window to 360 px; open the menu (burger), the launch page and the run page of TC-15.
- **Expected:** no horizontal scrolling; all fields and buttons reachable; tables shown as cards.

### TC-28
**Not found** · P4 · Regression · US-25
- **Steps:** open https://localhost:18543/does-not-exist and /runs/999999.
- **Expected:** a "not found" page with a way back, and "Run not found" for the run; no blank page or stack trace.
