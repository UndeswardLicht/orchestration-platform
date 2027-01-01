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
1 000 requests/s, 1 800 s. The Demo Target is a verified target (`qa-env.sh up` and `verify` do that).

Texts that later stories changed were corrected before cycle 3: [what changed](#changes-before-cycle-3).

## Overview

| ID | Title | Priority | Suite | Requirement | Technique |
|---|---|---|---|---|---|
| [TC-01](#tc-01) | Admin signs in | P1 | Smoke | US-23 | Use case (happy path) |
| [TC-02](#tc-02) | Wrong password is refused without saying which part was wrong | P1 | Regression | US-23, NFR-05 | Equivalence partitioning |
| [TC-03](#tc-03) | Viewer sees no actions that change data, and no logins | P1 | Regression | US-23, T-18 | Decision table (role × action) |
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
| [TC-19](#tc-19) | A target host that is not a verified target is refused | P1 | Regression | US-03, US-21, NFR-06 | Equivalence partitioning |
| [TC-20](#tc-20) | More workers than are free is refused | P2 | Regression | US-03 | Boundary value (workers vs free) |
| [TC-21](#tc-21) | Cancel a running run: CANCELLED within 10 s | P1 | Regression | US-04 | State transition (run) |
| [TC-22](#tc-22) | A worker lost during a run: segment reassigned, run completes | P1 | Regression | US-07, NFR-04 | State transition (segment) |
| [TC-23](#tc-23) | Run list filter by status | P3 | Regression | US-03 | Equivalence partitioning |
| [TC-24](#tc-24) | Admin lowers max requests/s; a later run is checked against it | P2 | Regression | US-22 | Cause–effect |
| [TC-25](#tc-25) | Settings refuse values outside their range | P3 | Regression | US-22 | Boundary value |
| [TC-26](#tc-26) | Audit log shows started and refused runs and limit changes | P3 | Regression | NFR-06 | Use case |
| [TC-27](#tc-27) | Run page and launch page at 360 px | P3 | Regression | US-25, NFR-08 | Use case × viewport |
| [TC-28](#tc-28) | Unknown address shows the "not found" page | P4 | Regression | US-25 | Error guessing |
| [TC-29](#tc-29) | Add a host, publish its token, verify it, then run against it | P1 | Smoke | US-21 | Use case (happy path) |
| [TC-30](#tc-30) | A failed check says why; only the exact host counts | P1 | Regression | US-21, NFR-06 | Equivalence partitioning |
| [TC-31](#tc-31) | Who may add, verify, delete and see the token of a target | P2 | Regression | US-21, US-23 | Decision table (role × action) |
| [TC-32](#tc-32) | A script that calls another host is aborted | P1 | Regression | T-06, NFR-06 (DEF-07) | Equivalence partitioning (target / other host / redirect) |
| [TC-33](#tc-33) | Create an API token, call the API with it, revoke it | P1 | Smoke | US-24 | Use case (happy path) |
| [TC-34](#tc-34) | What an API token may do, and which tokens are refused | P1 | Regression | US-24, US-23, NFR-05 | Decision table (role × action) + equivalence partitioning (token kinds) |
| [TC-35](#tc-35) | Make a completed run the baseline, then replace it | P1 | Smoke | US-11 | Use case (happy path) + state transition (no baseline → active → replaced) |
| [TC-36](#tc-36) | Which runs can be the baseline, and who may set it | P1 | Regression | US-11, US-23 | Equivalence partitioning (run status × results) + decision table (role × action) |
| [TC-37](#tc-37) | Default rules with the first baseline, then add and change a rule | P1 | Smoke | US-12 | Use case (happy path) + state transition (no rules → defaults → changed) |
| [TC-38](#tc-38) | Rule limits, the last rule, and who may change rules | P1 | Regression | US-12, US-23 | Boundary value analysis (tolerance) + decision table (role × action) |
| [TC-39](#tc-39) | A run gets its verdict after it ends, and keeps it | P1 | Smoke | US-13, KPI-4 | Use case (happy path) + state transition (PENDING → PASS/FAIL, never changed) |
| [TC-40](#tc-40) | Runs that are not compared, a broken rule, and who sees the verdict | P1 | Regression | US-13, US-23, US-25 | Decision table (verdict rules V1, V2, V6) |
| [TC-41](#tc-41) | A pipeline starts and cancels a run with an API token | P1 | Smoke | US-15, US-24 | Use case (happy path) + equivalence partitioning (sign-in: token / web app / revoked token) |
| [TC-42](#tc-42) | The quality gate passes a good build and fails a 30 % slower one | P1 | Smoke | US-16, T-07, KPI-1 | Use case (A/A, then +30 % latency) + state transition (PENDING → PASS / FAIL / NO_BASELINE / ERROR) + decision table (gate → exit code) |
| [TC-43](#tc-43) | A rule that asks for 2 runs in a row warns first and fails on the second slow run | P1 | Regression | US-14 | Decision table over consecutive runs (broken, cancelled, broken; edit; broken) + BVA (confirmation 0, 1, 5, 6) |
| [TC-44](#tc-44) | Find the failed runs of a scenario in its history | P1 | Regression | US-18, US-23, US-25 | Use case (happy path) + decision table (filters) + BVA (days) |
| [TC-45](#tc-45) | Compare two runs of a scenario | P1 | Regression | US-19, US-23, US-25 | Use case (happy path) + decision table (comparable, warned about, refused) |
| [TC-46](#tc-46) | p95 trend of a scenario | P2 | Regression | US-20, US-23, US-25 | Use case (happy path) + equivalence classes (kinds of runs) |
| [TC-47](#tc-47) | Errors in plain words: failed runs, script errors, wrong input | P2 | Regression | T-15, US-23, US-25 | Error guessing + equivalence classes (load error, error in the iterations, wrong input) |
| [TC-48](#tc-48) | Delete a target while tests load it | P1 | Regression | US-21, US-04 (DEF-14) | State transition (queued, running, ended) + error guessing |

## Set-up

1. `sh testing/qa-env.sh up`; `sh testing/qa-env.sh password` prints the admin password.
2. As admin, create the two users through the API (there is no user page yet): `POST /api/v1/users`
   `{"login": "qa-dev", "password": "<12+ characters>", "role": "DEVELOPER"}` and the same for
   `qa-viewer` with role `VIEWER`. [capture.mjs](capture.mjs) does this with a random password.
3. TC-44 to TC-47 only: load the demo data into the QA database
   ([test-data.md](../../database/test-data.md#load-the-demo-data)):
   `sh testing/qa-env.sh compose exec -T postgres sh -c 'psql -q -v ON_ERROR_STOP=1 --single-transaction -U "$POSTGRES_USER" -d "$POSTGRES_DB"' < database/seed/demo-data.sql`.
   Use a stack of its own for them: some demo runs are incomplete on purpose, which KPI-5 would count.

## Cases

### TC-01
**Admin signs in** · P1 · Smoke · US-23
- **Preconditions:** signed out.
- **Steps:** 1. Open https://localhost:18543. 2. Enter login `admin` and the admin password. 3. Press *Sign in*.
- **Expected:** the scenario list opens; the header shows `admin` and the role ADMIN; the menu has Live,
  Scenarios, Runs, Targets, Workers, Settings, API tokens, Audit log.

### TC-02
**Wrong password is refused** · P1 · Regression · US-23, NFR-05 · EP: valid login + invalid password; unknown login
- **Steps:** 1. Sign in as `admin` with password `wrong-password`. 2. Sign in as `nobody` with any password.
- **Expected:** both times the same message *Invalid login or password*; the page stays on sign-in; no
  session (reloading `/runs` returns to sign-in).

### TC-03
**Viewer sees no actions that change data, and no logins** · P1 · Regression · US-23, T-18 · decision table rules R1–R3
- **Preconditions:** signed in as `qa-viewer`; at least one scenario and one run exist.
- **Steps:** 1. Open Scenarios. 2. Open a scenario. 3. Open Runs, then a run. 4. Open `/runs/new` directly.
- **Expected:** no *New scenario*, *Edit script*, *Add rule* or *Start run* buttons; the script is read-only; no
  *Cancel run* or *Set as baseline* on a run (look at a running one too); `/runs/new` explains that the role does not allow starting runs. (The API refuses with
  403 anyway: Postman folder 7.) Every login is masked (`q***`): the scenario's author in the list, the
  version's author under the script and in the version picker, and who started a run (T-18, US-09).

### TC-04
**Developer sees the limits read-only** · P2 · Regression · US-22, US-23
- **Preconditions:** signed in as `qa-dev`.
- **Steps:** 1. Open Settings.
- **Expected:** the limits are shown as text, with "Only an administrator can change the limits."; no input fields and no
  *Save limits*; the menu has no *Audit log*.

### TC-05
**Deep link without a session** · P2 · Regression · US-23
- **Preconditions:** signed out; a run with id 1 exists.
- **Steps:** 1. Open https://localhost:18543/runs/1. 2. Sign in as `admin`.
- **Expected:** step 1 shows the sign-in page; after step 2 the run page of run 1 opens (not the start page).

### TC-06
**Sign-out ends the session** · P2 · Regression · US-23
- **Steps:** 1. Sign in as `admin` and open *Runs*. 2. Choose *Sign out*. 3. Press the browser's Back button.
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
- **Expected:** a dialog asks "Discard your changes?"; *Keep editing* stays on the page with the text as typed.

### TC-12
**Workers ONLINE with fresh heartbeats** · P1 · Smoke · US-06
- **Steps:** 1. Open Workers. 2. Wait 5 s and look again.
- **Expected:** 4 workers ONLINE, each with CPUs, memory and version `qa`; the last heartbeat is "just now" or a few
  seconds ago both times (the times behind it, `GET /api/v1/workers`, moved on by about 5 s).

### TC-13
**Lost and back** · P2 · Regression · US-06, NFR-04 · state transition ONLINE → LOST → ONLINE
- **Steps:** 1. `sh testing/qa-env.sh compose stop worker` is too coarse: stop one container,
  `docker stop ltp-qa-worker-4`. 2. Watch Workers for 20 s. 3. `docker start ltp-qa-worker-4`; watch 20 s.
- **Expected:** that worker is LOST (or OFFLINE, if it deregistered on SIGTERM) within 15 s; after the start it is ONLINE again under the same name (no new entry).

### TC-14
**Split preview** · P1 · Regression · US-05 · BVA: VUs = workers − 1, = workers, = 400 on 4
- **Steps:** on *Start a run*, scenario of TC-07, workers 4: 1. VUs 3. 2. VUs 4. 3. VUs 400.
- **Expected:** 1. a message that every worker needs at least one VU; *Start run* is refused with a message under *Virtual users*. 2. 1 VU per
  worker. 3. 100 VUs per worker.

### TC-15
**Start a run** · P1 · Smoke · US-03 · run states QUEUED → RUNNING → COMPLETED
- **Steps:** 1. *Start a run*: scenario of TC-07, target `http://demo-target:8090`, constant VUs 40, 30 s, 4 workers. 2. *Start*. 3. Watch the run page. 4. Open Runs.
- **Expected:** the run page opens with QUEUED, turns RUNNING within a few seconds and COMPLETED after about 30 s
  without reloading; beside it "Verdict: Pending", then the verdict (*No baseline*: the scenario has none); the
  run is first in the run list with status COMPLETED and the same verdict.

### TC-16
**Results of a run** · P1 · Regression · US-10, T-05
- **Preconditions:** the run of TC-15.
- **Steps:** 1. Open its page.
- **Expected:** summary with requests, requests/s, error rate 0 %, median ≤ p95 ≤ p99; the charts and the
  table of every second; 4 segments, each FINISHED with exit code 0 and its own requests. The workers together sent at least as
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
- **Expected:** 1 and 2 refused with a message naming the limit of 1 000 requests/s; 3 accepted. The form refuses 1 and
  2 before it sends anything, so they leave no audit entry; the API's own refusal and its entry are checked by
  Postman (folders 7 and 9).

### TC-19
**Target host not a verified target** · P1 · Regression · US-03, US-21, NFR-06 · EP: verified host / host never added / other scheme / malformed
- **Steps:** target 1. `http://example.com` 2. `ftp://demo-target` 3. `demo-target:8090` (no scheme) 4. `http://DEMO-TARGET:8090`.
- **Expected:** for 1, below *Target URL* already before the start: "example.com is not a verified target …" with
  the link *Add it on the Targets page*; on start refused with a message that names the host and says what
  to do. 2–3 refused with a message under *Target URL*; 4 accepted (host names ignore case; the Demo Target
  is verified when the QA stack starts).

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
- **Steps:** Runs → status filter: *Completed*, then *Cancelled*, then all.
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
- **Expected:** the refused start of TC-19 (reason `host_unknown`, host `example.com`) and who tried it; the limit
  changes of TC-24/25 with old and new value. Values that the form refuses itself (TC-17, 18, 24) and a shortage of
  free workers (TC-20, no misuse) leave no entry.

### TC-27
**360 px** · P3 · Regression · US-25, NFR-08
- **Steps:** narrow the window to 360 px; open the menu (burger), the launch page and the run page of TC-15.
- **Expected:** no horizontal scrolling; all fields and buttons reachable; tables shown as cards.

### TC-28
**Not found** · P4 · Regression · US-25
- **Steps:** open https://localhost:18543/does-not-exist and /runs/999999.
- **Expected:** a "not found" page with a way back, and "Run not found" for the run; no blank page or stack trace.

### TC-29
**Verify a host, then run** · P1 · Smoke · US-21 · use case: add → publish → verify → run
- **Preconditions:** signed in as `qa-dev`. The Demo Target is re-verified with a new token: as admin,
  delete the `demo-target` card on *Targets* (only an admin may, it was added by `admin`).
- **Steps:** 1. *Start a run* with target `http://demo-target:8090`: press *Start run*. 2. Follow the link
  *Add it on the Targets page*, press *Add host*. 3. Publish the token the card shows on the Demo Target:
  `sh testing/qa-env.sh compose exec demo-target sh -c 'wget -qO- --post-data= --header "X-Admin-Token: $(cat /run/secrets/DEMO_ADMIN_TOKEN)" "http://127.0.0.1:8090/admin/verification-tokens?token=<token>"'`.
  4. *Verify now*. 5. Back to *Start a run*, same target, start; cancel it at once.
- **Expected:** 1 refused: "host 'demo-target' is not a verified target …". 2 the form has the host filled in;
  the card shows PENDING, both file addresses (HTTPS first), the token, the DNS record name and value, each with
  a copy button. 4 VERIFIED "by file", "Verified. Runs may now load demo-target." 5 accepted. Audit:
  `target.deleted`, `target.created`, `target.verified` (method HTTP), `run.refused` (host_unknown), `run.started`
  with the target id.

### TC-30
**A failed check and the exact host** · P1 · Regression · US-21, NFR-06 · EP: nothing published / wrong token / other host
- **Steps:** as `qa-dev` on *Targets*: 1. add `api.demo-target` and press *Verify now*. 2. *DNS only*.
  3. Add `qa-test.example.test`, publish **another** token on the Demo Target (step 3 of TC-29 with any 43
  characters), verify `qa-test.example.test`. 4. *Start a run* against `http://api.demo-target:8090` and
  `https://qa-test.example.test`.
- **Expected:** 1 FAILED with one reason per method, e.g. "HTTPS: host name not found; HTTP: host name not
  found; DNS: no TXT record at _ltp-challenge.api.demo-target". 2 only the DNS reason. 3 FAILED; the token of
  the Demo Target does not verify another host. 4 both refused: "… is added (target N) but not verified yet".
  The instructions stay on the card until the host is verified.

### TC-31
**Rights on targets** · P2 · Regression · US-21, US-23 · decision table: role × (read, add, verify, delete, token)
- **Steps:** with the targets of TC-29/30: 1. as `qa-viewer` open *Targets*. 2. as `admin` add
  `qa-admin.example.test`; as `qa-dev` look at its card. 3. as `admin` open a card of `qa-dev`
  and delete `api.demo-target` (confirm).
- **Expected:** 1 the list, creators masked (`q***`), no token, no form, no buttons. 2 a card added by someone
  else that is not verified yet: no token, no buttons and "Only the user who added this host, or an administrator, can verify it". 3 the admin sees
  tokens and buttons on every card; after *Delete target* the card is gone and a run against the host is
  refused again; past runs keep their results.

### TC-32
**A script that calls another host is aborted** · P1 · Regression · T-06, NFR-06 (DEF-07) · EP: only the target / another host / the target's IP
- **Steps:** as `qa-dev`: 1. create scenario `qa-egress` whose script calls `http.get(__ENV.BASE_URL + '/')`
  and, from the 3rd iteration on, also `http.get('http://example.invalid/')` (`if (__ITER >= 2)`). 2. start
  it against `http://demo-target:8090`, 2 workers, 10 VUs, 60 s. 3. start the same scenario with only the
  first call (`qa-egress` version 2). 4. as `admin` open *Audit log*.
- **Expected:** 2 the run fails within a few seconds of the first foreign call: "The script sent a request to
  'example.invalid', which is not this run's verified target host 'demo-target', so worker '…' stopped k6
  (segment … of 2) and the run was aborted. …"; both segments FAILED, no k6 container left
  (`docker ps --filter label=ltp.managed=true`). 3 the run COMPLETES. 4 an `egress.violation` entry by
  SYSTEM with the run, segment, worker, host `example.invalid` and target `demo-target`.

### TC-33
**Create an API token, call the API with it, revoke it** · P1 · Smoke · US-24
- **Preconditions:** signed in as `qa-dev`.
- **Steps:** 1. open *API tokens*; name `qa-ci`, keep *90 days*, press *Create token*. 2. press the copy button,
  then *I have copied it*. 3. in a shell: `curl -sk -H "Authorization: Bearer <token>" https://localhost:18543/api/v1/auth/me`.
  4. reload *API tokens*. 5. press *Revoke* on `qa-ci`, then *Revoke token*. 6. repeat the call of step 3.
  7. as `admin` open *Audit log*, action `token.created` and `token.revoked`.
- **Expected:** 1 a green panel shows the token once (`ltp_` + 43 characters) with "It is shown only this once".
  2 the panel is gone; the card shows only the prefix (`ltp_` + 8 characters …), ACTIVE, expires in 90 days,
  never used. 3 `200` with `qa-dev` and role DEVELOPER. 4 the card shows when it was last used. 5 the card
  shows REVOKED and no *Revoke* button. 6 `401` "This API token was revoked. Create a new one on the API tokens
  page." 7 both entries by `qa-dev` with the token's prefix and name; the token itself appears nowhere.

### TC-34
**What an API token may do, and which tokens are refused** · P1 · Regression · US-24, US-23, NFR-05 · decision table: (admin's token, developer's token) × (start a run, change limits, list users, read the audit log, manage tokens); EP: well-formed active / revoked / unknown / not a token
- **Steps:** 1. as `admin` create a token `qa-admin-ci` on *API tokens*. 2. with it: `GET /api/v1/scenarios`,
  `POST /api/v1/targets` `{"host":"qa-token.example.test"}` (no CSRF header), `PUT /api/v1/settings/limits`, `GET /api/v1/users`,
  `GET /api/v1/admin/audit`, `GET /api/v1/tokens`. 3. call `GET /api/v1/auth/me` with `Bearer ltp_` + 43 `x`,
  then with `Bearer hello`, then with the revoked token of TC-33 and a valid session cookie as well.
  4. as `qa-viewer` open `/tokens`. 5. as `admin` create a second developer `qa-demoted`; sign in
  as that user and create a token; as `admin` change the user's role to VIEWER (`PATCH /api/v1/users/{id}`), then call the
  API with the token. (Not `qa-dev`: the later cases need that role.)
- **Expected:** 2 the scenarios load, the target is added (201) and is audited as actor kind TOKEN with the
  prefix; limits, users, audit and tokens answer `403` ("API tokens have DEVELOPER rights at most …" / "API tokens
  cannot list API tokens …"). 3 `401` each: "Unknown API token.", "Not an LTP API token. …", "This API token was
  revoked. …"; the cookie does not help. 4 "No API tokens for viewers", no form; the menu has no *API tokens*.
  5 `401` revoked; the audit log has `token.revoked` by `admin` with reason "role changed to VIEWER".

### TC-35
**Make a completed run the baseline, then replace it** · P1 · Smoke · US-11
- **Preconditions:** signed in as `qa-dev`; scenario `qa-scenario` has two COMPLETED runs, A of version 1
  and B of version 2 (start them with 10 VUs, 20 s, and wait), and no baseline.
- **Steps:** 1. open run A: read the line under the status. 2. press *Set as baseline*, read the dialog, press
  *Set as baseline*. 3. open *Runs*. 4. open run B. 5. press *Set as baseline* and confirm. 6. open the scenario.
  7. while a new run C of `qa-scenario` is RUNNING, set run A as the baseline again from another browser tab,
  and watch run C's page. 8. as `admin` open *Audit log*, action `baseline.set`.
- **Expected:** 1 "The scenario has no baseline yet." 2 the dialog says "The scenario has no baseline yet."; then
  run A shows a *Baseline* badge and "This run is the scenario's baseline (set by qa-dev on …)"; the button is
  gone. 3 only run A has the *Baseline* badge. 4 "Baseline: run #A (version 1, p95 … ms)", a yellow warning that
  the baseline ran another version, and a dashed "Baseline p95" line in the response-time chart. 5 the dialog
  names run A as the baseline it replaces; then run B has the badge. 6 *Baselines* lists run B (Active) first,
  then run A (Replaced, with the time it was replaced). 7 within a few seconds, without reloading, run C's page
  names run A as the baseline and its chart gets the dashed line. 8 three entries by `qa-dev` with run,
  scenario, version and the replaced run (`previous`; null for the first).

### TC-36
**Which runs can be the baseline, and who may set it** · P1 · Regression · US-11, US-23 · EP: run COMPLETED with complete results / COMPLETED that measured nothing / FAILED / CANCELLED (partial) / RUNNING; decision table: (viewer, developer, admin, developer's API token) × (set, read)
- **Preconditions:** the runs of TC-35; a FAILED run (a script that throws outside its default
  function; inside, only the iteration ends) and a CANCELLED run of `qa-scenario`.
- **Steps:** 1. as `qa-dev` open the FAILED, the CANCELLED and the RUNNING run. 2. with a session or a token of
  `qa-dev`: `POST /api/v1/runs/{id}/baseline` for each of them. 3. repeat the call for the active baseline.
  4. as `qa-viewer` open run B and the scenario; then `POST /api/v1/runs/{B}/baseline` with the viewer's session.
  5. as `admin` set run B as the baseline from its page. 6. with a token of `qa-dev`: set run A, then read
  `GET /api/v1/scenarios/{id}/baselines`.
- **Expected:** 1 no *Set as baseline* button on any of them. 2 `409` each, naming the status ("Run … is FAILED;
  only a COMPLETED run can be the baseline.") or the partial results; the scenario's baselines are unchanged.
  3 `200` with the same entry, no new audit entry. 4 the viewer sees the baseline with "set by q***" and no
  button; the call answers `403`. 5 allowed. 6 `200`; the audit entry has actor kind TOKEN with the token's
  prefix; the list has run A active, the others replaced, newest first.

### TC-37
**Default rules with the first baseline, then add and change a rule** · P1 · Smoke · US-12
- **Preconditions:** signed in as `qa-dev`; a scenario `qa-rules` with one COMPLETED run (10 VUs, 20 s), no
  baseline and no rules.
- **Steps:** 1. open the scenario and read *Threshold rules*. 2. open the run, press *Set as baseline* and read
  the dialog; confirm. 3. open the scenario again. 4. press *Add rule*, choose *Requests per second*, read the
  direction, enter 5 and read the line under the tolerance; press *Add the rule*. 5. on the p95 rule press
  *Change*, enter 15, press *Save the rule*. 6. as `admin` open *Audit log*, actions *Rule added* and *Rule changed*.
- **Expected:** 1 "No baseline yet, so runs cannot be checked …", naming the two rules the first baseline brings;
  "No rules yet." 2 the dialog says the scenario gets p95 ≤ baseline + 10 % and error rate ≤ baseline + 1
  percentage point. 3 two rules: "p95 ≤ baseline + 10 %" and "error rate ≤ baseline + 1 pp", added by `qa-dev`.
  4 the direction switches to *at least (≥)*; "Later runs must keep: rps ≥ baseline - 5 %"; the dialog closes
  and the rule is listed. 5 "p95 ≤ baseline + 15 %", "changed by qa-dev on …". 6 three *Rule added* entries (two
  with `default: true`) and one *Rule changed* entry with `was: p95 <= baseline + 10 %`.

### TC-38
**Rule limits, the last rule, and who may change rules** · P1 · Regression · US-12, US-23 · BVA: tolerance −0.001 / 0 / 1000 / 1000.001 % and 100 / 100.001 percentage points; decision table: (viewer, developer, admin, developer's API token) × (add, change, delete, read)
- **Preconditions:** the scenario of TC-37 with its baseline and three rules.
- **Steps:** 1. as `qa-dev` add a p99 rule with tolerances −0.001, 1000.001 (*Percent*), then 1000. 2. add an
  *Error rate* rule: read the *Tolerance in* choices; enter 100.001, then 100 (a second error-rate rule at most).
  3. add a second *p95 response time* rule *at most*. 4. delete the rules one by one until one is left; read
  the last one. 5. with a token of `qa-dev`: `DELETE /api/v1/scenarios/{id}/rules/{last}`. 6. as `qa-viewer`
  open the scenario; then `POST`, `PUT` and `DELETE` on the rules with the viewer's session. 7. as `admin`
  change the last rule.
- **Expected:** 1 −0.001 and 1000.001 are refused at the field before sending ("The tolerance must be …");
  1000 is saved. 2 only *Percentage points*; 100.001 is refused, 100 is refused by the server because an error
  rate ≤ rule exists ("… already has a rule for error rate <= …"). 3 the dialog stays open with "Scenario … already
  has a rule for p95 <=: rule … Change that rule instead." 4 the last rule has *Change* but no *Delete*, and the
  section says why. 5 `409` "… is the last rule of scenario …, which has a baseline …". 6 the rules are shown
  with "Added by q***", no buttons; each call answers `403`. 7 allowed.

### TC-39
**A run gets its verdict after it ends, and keeps it** · P1 · Smoke · US-13, KPI-4
- **Preconditions:** signed in as `qa-dev`; the scenario `qa-rules` of TC-37 with its baseline and its rules
  restored to the two defaults (p95 ≤ baseline + 10 %, error rate ≤ baseline + 1 pp).
- **Steps:** 1. start a run of `qa-rules` with the baseline's load (10 VUs, 20 s) and keep its page open; read
  the header while it runs. 2. watch the page when the run ends, without reloading; note the time of the end and
  the time the verdict appears. 3. read the *Verdict* section. 4. open *Runs*. 5. change the p95 rule to 1000 %
  on the scenario, open the run again. 6. restore the rule to 10 %.
- **Expected:** 1 "Verdict: Pending" next to RUNNING; no *Verdict* section yet. 2 "Comparing the run with its
  scenario's baseline…", then within 5 s of the end the verdict PASS or FAIL in the header and the section
  (KPI-4), without a reload. 3 "Compared with the baseline, run #…", one row (cards below 992 px) per rule with
  the baseline value, the actual value, the limit, the difference and *Kept* or *Broken*; the status agrees with
  the limit; FAIL exactly when a rule is *Broken*; "Computed …, x s after the last worker report" with x ≤ 5.
  4 the same verdict in the run's *Verdict* column (*Verdict:* on the cards). 5 unchanged: the row still says
  "p95 ≤ baseline + 10 %" with the same status (computed once, D-2). 6 allowed.

### TC-40
**Runs that are not compared, a broken rule, and who sees the verdict** · P1 · Regression · US-13, US-23, US-25 · decision table rules V1, V2, V6 ([test-design.md §3.3](../test-design.md#33-the-verdict-of-a-run-us-13))
- **Preconditions:** signed in as `qa-dev`; `qa-rules` as after TC-39, with its baseline of 10 VUs (TC-42 replaces it: set
  it again if that case ran before); a new scenario `qa-verdict` without a baseline.
- **Steps:** 1. start a run of `qa-verdict` (10 VUs, 20 s) and wait for its end. 2. start a 60 s run of
  `qa-rules` and cancel it. 3. save a version of `qa-verdict` whose script throws outside its default function, start it and
  wait for FAILED.
  4. on `qa-rules` add the rule *Requests per second* at least, 0 %; start a run with 5 VUs (half the
  baseline's load) and wait for the verdict. 5. as `qa-viewer` open the run of step 4, at 360 px width too.
  6. remove the rule of step 4.
- **Expected:** 1 *No baseline*: "The scenario has no baseline yet …" and how to set one, with a link to the
  scenario's threshold rules; no rule rows. 2 *Error*: "The run was CANCELLED, so it is not compared …".
  3 *Error*: "The run FAILED …". 4 *Fail*: the rps rule *Broken* (the actual value about half the baseline's,
  below the limit), the other rules *Kept*; "1 of 3 rules was broken." 5 the same verdict and rows; at 360 px one
  card per rule, no horizontal scrolling. 6 allowed; the verdict of step 4 does not change.

### TC-41
**A pipeline starts and cancels a run with an API token** · P1 · Smoke · US-15, US-24
- **Preconditions:** signed in as `qa-dev`; a token `qa-ci` created on *API tokens* (TC-33) and kept in
  `LTP_TOKEN`; the scenario `qa-rules` (its id in `SCENARIO`); at least 2 workers ONLINE.
- **Steps:** 1. in a shell, without signing in:
  `curl -sk -D - -H "Authorization: Bearer $LTP_TOKEN" -H 'Content-Type: application/json' -d '{"scenarioId": '$SCENARIO', "targetUrl": "http://demo-target:8090", "profile": {"type": "constant-vus", "vus": 4}, "durationSec": 60, "workers": 2}' https://localhost:18543/api/v1/runs`.
  2. `curl -sk -H "Authorization: Bearer $LTP_TOKEN" https://localhost:18543<Location of step 1>`. 3. in the
  web app open the run, then *Runs*. 4. `curl -sk -X POST -H "Authorization: Bearer $LTP_TOKEN" https://localhost:18543/api/v1/runs/<id>/cancel`.
  5. start a run of `qa-rules` in the web app and open it. 6. as `admin` open *Audit log*, action `run.started`.
  7. revoke `qa-ci` and repeat step 1.
- **Expected:** 1 `202 Accepted`, `Location: /api/v1/runs/<id>`, body `{"runId": <id>, "status": "QUEUED"}`; no
  CSRF header was needed. 2 the run, `"source": "API"`, `"startedBy": "qa-dev"`. 3 *Started by* "qa-dev (API
  token) on …"; the run is in the list. 4 `202`, CANCELLING, then CANCELLED. 5 *Started by* "qa-dev (web app)
  on …". 6 the run of step 1: actor kind TOKEN with the token's prefix, source API; the run of step 5: USER,
  source UI. 7 `401` "This API token was revoked. …"; no new run in *Runs*.

### TC-42
**The quality gate passes a good build and fails a 30 % slower one** · P1 · Smoke · US-16, T-07, KPI-1
- **Preconditions:** `LTP_TOKEN` of TC-41 (a new one if it was revoked); the scenario `qa-rules` with the
  two default rules (id in `SCENARIO`) and a baseline of the same load as step 1: run step 1 once and make that run
  the baseline (a run of another load is not comparable); a new scenario `qa-gate` without a baseline (id in
  `NEW`); the Demo Target at normal speed; in a shell at the repository root:
  `export LTP_URL=https://localhost:18543 LTP_INSECURE=1 LTP_TOKEN`.
- **Steps:** 1. `sh scripts/ltp-gate.sh --scenario $SCENARIO --target http://demo-target:8090 --rate 50
  --duration 60 --workers 2; echo "exit $?"`; open the printed run URL while it runs. 2. slow the Demo Target
  down by 30 %: `sh testing/qa-env.sh compose exec demo-target sh -c 'wget -qO- --post-data= --header
  "X-Admin-Token: $(cat /run/secrets/DEMO_ADMIN_TOKEN)" "http://127.0.0.1:8090/admin/latency?factor=1.3"'`, then
  repeat step 1. 3. the same call with `/admin/reset`. 4. step 1 with `--scenario $NEW`, then again with
  `--on-no-baseline pass`. 5. step 1 with `--duration 120` and cancel the run on its page after 20 s. 6. signed in
  as `qa-viewer` in the browser, open `https://localhost:18543/api/v1/runs/<run of step 2>/gate` twice.
- **Expected:** 1 "PENDING (QUEUED)" and "PENDING (RUNNING)" lines every 5 s, then "Gate PASS: All 2 rules
  kept" and the gate JSON with `"gate": "PASS"`, `"violatedRules": []` and `runUrl`
  `https://localhost:18543/runs/<id>`; `exit 0`; the run page shows source API and the verdict PASS. 2 the
  line "broken: p95 <= baseline + 10 %: baseline …, actual …, limit … (≈ 30 %)", "error: Gate FAIL for run
  <id>: 1 of 2 rules broken: p95 <= baseline + 10 %"; `exit 1`. 3 allowed. 4 "error: Run <id> has no
  baseline …; the build fails (--on-no-baseline fail)", `exit 1`; with `pass` a warning and `exit 0`. 5
  "error: Gate ERROR for run <id>: The run was CANCELLED …", `exit 1`. 6 the same JSON as step 2 (no login in
  it); the answer does not change when asked again.

### TC-43
**A rule that asks for 2 runs in a row warns first and fails on the second slow run** · P1 · Regression · US-14
- **Preconditions:** TC-42 done: the scenario `qa-rules` with its baseline and the two default rules (id in
  `SCENARIO`), `LTP_URL`, `LTP_INSECURE` and `LTP_TOKEN` exported; signed in as `qa-dev` in the browser.
- **Steps:** 1. on the scenario page, *Change* the p95 rule: type 0, then 6 in *Confirmation (runs in a row)* and
  save each time; then 2 and save. Check the page at 360 px and in the dark theme. 2. run the gate once at normal
  speed (the slow run of TC-42 broke the same rule and would count as the first of the two); then slow the Demo Target down
  by 30 % as in TC-42 step 2. 3. run the gate as in TC-42 step 1; open the run page. 4. start a run on the run
  page and cancel it after 10 s. 5. repeat step 3. 6. change the p95 tolerance to 11 % (confirmation stays 2) and
  repeat step 3. 7. reset the Demo Target as in TC-42 step 3, set the p95 rule back to 10 % and 1.
- **Expected:** 1 0 and 6: "Confirmation must be a whole number from 1 to 5 (1 = the first broken run fails)."
  and nothing is saved; with 2 the form says "Fails on 2 runs in a row; the first gives a warning." and so does
  the list; nothing is cut off at 360 px, and both badges are readable in the dark theme. 2 "Gate PASS". 3 "Gate WARN", the
  warning "Not confirmed yet: 1 of 2 rules broken: p95 <= baseline + 10 % (1 of 2 runs in a row)", `exit 0`;
  the run page shows the verdict *Warn* and under the p95 rule "Broken on 1 of 2 runs in a row: fails if the next
  run breaks it too". 4 the cancelled run is ERROR and does not reset the count. 5 "Gate FAIL … (2 of 2 runs in a
  row)", `exit 1`; the run page shows *Fail* and "Broken on 2 of 2 runs in a row". 6 *Warn* again, 1 of 2: a
  change of what the rule checks starts the count again. 7 the audit log shows each rule change with its
  confirmation, e.g. "p95 <= baseline + 11 %, fails on 2 runs in a row".

### TC-44
**Find the failed runs of a scenario in its history** · P1 · Regression · US-18, US-23, US-25
- **Preconditions:** the demo data loaded ([test-data.md](../../database/test-data.md)): the scenario "Demo: Search"
  has 20 runs, 6 of them FAIL; signed in as `qa-dev`.
- **Steps:** 1. Open "Demo: Search" and scroll to *Run history*. 2. Choose the verdict *Fail*. 3. Add *From*
  29 November 2026. 4. Set *To* to 28 November, then to 29 November. 5. Reload the page; open the first run and go
  back. 6. *Clear filters*, then choose the status *Cancelled*. 7. Open **Runs**, choose the verdict *Fail*, then
  *Clear filters*; in a second window start a run of 10 s and watch the list in the first one. 8. Sign in as
  `qa-viewer` and repeat step 2. Do steps 1–6 at 360 px too.
- **Expected:** 1 "20 runs", newest first, each with version, status, verdict and target. 2 6 runs, all *Fail*,
  within 1 s; the address ends with `?verdict=FAIL`. 3 three runs: two of 30 November and one of 29 November. 4 "Must not be
  before "From"." and no list; then the one failed run of 29 November. 5 the same filters and the same
  runs, both times. 6 "No runs match these filters". 7 runs of every scenario, with its name; the new run appears,
  changes its status and gets its verdict without a reload. 8 the same 6 runs, who started them as `d***`; nothing
  scrolls sideways at 360 px.

### TC-45
**Compare two runs of a scenario** · P1 · Regression · US-19, US-23, US-25
- **Preconditions:** the demo data loaded ([test-data.md](../../database/test-data.md)); signed in as `qa-dev`.
  Times are UTC.
- **Steps:** 1. Open "Demo: Search"; in *Run history* tick the newest run with the verdict *Fail* (30 November 15:00), then
  go to the last run (26 November 03:00, the baseline) and tick it. 2. Press *Compare*. 3. Press *Swap the runs*. 4. Open
  the run of 30 November 15:00 and press *Compare with the baseline*. 5. In "Demo: Product catalogue" compare the runs of
  1 December 09:00 and 10:15. 6. There compare the run of 1 December 10:15 with the cancelled one of 2 December 14:00.
  7. In "Demo: Checkout" compare its two runs. 8. Change `b` in the address to the id of a run of another scenario, then
  to the same id as `a`. 9. Sign in as `qa-viewer` and repeat step 2. Do steps 1–4 at 360 px too, and once in the dark
  theme.
- **Expected:** 1 after the first tick "Run #… is chosen"; after the second the other boxes are locked; the bar with
  *Compare* stays in view while the list scrolls. 2 the older run is "Compared with"; "3 of 5 metrics are worse, none is
  better": p95 78.2 → 123 ms (+44.9 ms, +57.4 %) *Worse*, p99 254 → 363 ms (+43 %) *Worse*, error rate 0 → 0 % and
  20 → 20 req/s *About the same*, mean +56.1 % *Worse*; no warning; two lines in the chart, the reference dashed. 3 the
  same three metrics are *Better*. 4 the same page as in step 2. 5 warnings: another version, load and duration.
  6 also "Run … is CANCELLED: its results are partial." 7 "Run … has no results to compare". 8 "Only runs of one
  scenario can be compared" with both scenario names; then "Two different runs are needed." 9 the same numbers, who
  started the runs as `d***`; nothing scrolls sideways at 360 px.

### TC-46
**p95 trend of a scenario** · P2 · Regression · US-20, US-23, US-25
- **Preconditions:** the demo data loaded ([test-data.md](../../database/test-data.md)) and no run started since; signed in as
  `qa-dev`. Times are UTC.
- **Steps:** 1. Open "Demo: Product catalogue" and go to *p95 trend*. 2. Point at (or tap) the square mark. 3. Press *Show the
  values*, then open the run of the first row and go back. 4. Open "Demo: Search"; choose *Last 10*, then reload the page.
  5. In its *Run history* choose the verdict *Fail*. 6. Open "Demo: Smoke test". 7. Create a scenario and open it. 8. Start a
  run of 10 s of it, keep its page open in a second window and watch the trend there. 9. Sign in as `qa-viewer` and
  repeat step 1. Do steps 1–4 at 360 px too, and once in the dark theme.
- **Expected:** 1 five points; "Newest run #…: p95 104 ms, +18.8 % from the baseline (run #…, 87.5 ms)."; a dashed line at the
  baseline, whose point is a triangle (Fail) with a ring; the newest point a diamond (Warn); the cancelled run a hollow
  square, the oldest run a hollow circle; the legend explains each of these marks. 2 the run's number, "129 ms", its version
  and time, "Cancelled: partial results" and "Other load and duration than run #…". 3 the same five runs, newest first, with
  links. 4 20 points, then 10; the address has `last=10`, also after the reload; the baseline (78.2 ms) is still drawn,
  although its run is older. 5 the list changes, the chart does not. 6 two points and "The scenario has no baseline to
  measure it against."; the failed run is a hollow square. 7 "No run with results yet." 8 the point appears within a few
  seconds after the run ended, without a reload. 9 the same chart; nothing scrolls sideways at 360 px.

### TC-47
**Errors in plain words: failed runs, script errors, wrong input** · P2 · Regression · T-15, US-23, US-25
- **Preconditions:** the stack runs with a free worker and a verified target; the demo data loaded
  ([test-data.md](../../database/test-data.md)); signed in as `qa-dev`.
- **Steps:** 1. Create a scenario whose second line is `const url = settings.url;` and start it with 1 VU for 10 s. 2. Save a new
  version whose default function is `throw new Error('no items at ' + __ENV.BASE_URL + '/products?page=1')` after a
  `console.error('secret')`, and start it the same way. 3. Open the run of "Demo: Smoke test" of 2 December 09:30 and that of
  "Demo: Checkout" of 3 December 15:00. 4. On *Targets* add the host `not a host`. 5. Open `/api/v1/runs/abc` in the browser.
  6. Sign in as `qa-viewer` and open the runs of steps 1 and 2. Do steps 1 and 2 at 360 px too, and once in the dark theme.
- **Expected:** 1 *Failed*; the red box gives the reason with exit code 107 and, under "What k6 reported", "ReferenceError:
  settings is not defined" and "at script.js:2:…". 2 *Completed*; an orange box "The script threw errors" has the message
  once, with its line, and not the word "secret"; the page needed no reload in either step. 3 "test aborted: the home page
  answered 503 at default (script.js:6:43(22))" under the failure reason; the orange box in the completed run. 4 the
  message stands under the input as a sentence. 5 "'id' in the address must be a whole number, but is 'abc'". 6 the same
  lines, the URL as `http://demo-target:8090/…`; nothing scrolls sideways at 360 px.

### TC-48
**Delete a target while tests load it** · P1 · Regression · US-21, US-04 (DEF-14)
- **Preconditions:** the stack runs with at least two free workers; the Demo Target is verified. Two browsers: `admin` in one,
  `qa-dev` in the other.
- **Steps:** 1. As `qa-dev` start a run of 1 worker, 5 VUs, 120 s against `http://demo-target:8090` and keep its page
  open. 2. As `admin` open *Targets*, press *Delete* on `demo-target`, then *Keep it*. 3. *Delete* again, then *Delete target*;
  watch the page of step 1. 4. Look for k6 containers (`docker ps --filter label=ltp.managed=true`). 5. As `qa-dev`
  start the same run again. 6. As `admin` open *Audit log*. 7. As `qa-viewer` open the run. 8. `sh testing/qa-env.sh verify`,
  then delete the target again without a run. Do steps 2 and 3 at 360 px too.
- **Expected:** 2 the confirmation says "1 test is loading this host now. It is cancelled:" and names the run, its scenario and
  who started it; *Keep it* changes nothing. 3 without a reload the run page goes to *Cancelling*, then *Cancelled*:
  "Cancelled because its target demo-target was deleted by admin …"; its results are marked partial. 4 none after about 10 s.
  5 refused: the host is not a verified target. 6 `target.deleted`, and `run.cancelled` with `"reason": "target_deleted"` and
  the target's id. 7 the same sentence with `a***`. 8 "No test is loading this host now."
- **Afterwards:** `sh testing/qa-env.sh verify`; without it every later run is refused.

## Changes before cycle 3

The cases of cycles 1 and 2 were written before targets, tokens, baselines and verdicts existed. Before cycle 3 every
expected result was compared with the build under test. A text was corrected only where a later story changed the
product on purpose, or where the step could not show what it was meant to show; what each case checks stayed the same.

| Case | Change | Why |
|---|---|---|
| TC-01, 04 | Names of the menu entries; the limits are text for a developer, not disabled fields | Targets (US-21), Live (US-09) and API tokens (US-24) added entries; cycle 2 already noted that the limits are text |
| TC-03 | Buttons named as they are today, *Set as baseline* and *Add rule* added; a running run is looked at | US-11, US-12 |
| TC-06 | Opens *Runs* before the sign-out | Without a page to go back to, the Back button left the application and showed nothing |
| TC-11 | *Keep editing* instead of *Stay* | Name of the button |
| TC-12 | "just now" or a few seconds ago instead of a time that changes | The page rounds; the API has the exact times |
| TC-14, 16 | How the form refuses 3 VUs; *median* instead of p50 | Wording |
| TC-15 | The verdict beside the status | US-13 |
| TC-18, 26 | Which refusals are in the audit log | The form checks the limits itself and sends nothing; the API's refusal is in Postman folders 7 and 9 |
| TC-31 | A host added by the admin instead of `demo-target` | The text for "someone else's card" is only on cards that are not verified |
| TC-34 | A second developer is demoted; the token also tries to change the limits | `qa-dev` could not do the later cases; the decision table had the rule, the steps did not |
| TC-36, 40 | The script throws outside its default function | An error inside ends the iteration, not the run (T-15) |
| TC-40 | The baseline of 10 VUs is set again if TC-42 ran before (found during cycle 3) | Half the load broke nothing against the gate's baseline of 50 requests/s |
| TC-42 | The baseline has the load of the gate's runs | 10 VUs and 50 requests/s are not comparable |
| TC-43 | A run at normal speed before the slow ones | A new confirmation number does not start the count again, so the slow run of TC-42 was already the first of two |
| TC-43 to 48 | `qa-dev` instead of `qa-developer` | One name for one user |
