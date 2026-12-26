# Test design

How the test cases were derived. For each technique: where it is applied, the model it uses, the cases that
came from it, and **what it found**. The impact column is what makes a technique worth its cost.

| Technique | Applied to | Cases | Found |
|---|---|---|---|
| [Equivalence partitioning](#1-equivalence-partitioning) | target URL, sign-in, scenario names | TC-02, 08, 19; Postman 1, 4, 6; KPI-6 | **DEF-09** (KPI-6: the class "malformed URL" was refused but not audited). It also showed that the host check parses URLs properly (12 trick URLs in ES-01, 40 in KPI-6) |
| [Boundary value analysis](#2-boundary-value-analysis) | 11 numeric limits | TC-14, 17, 18, 20, 25; Postman 3, 5, 6; RunPage test | **DEF-02** (duration 0), **DEF-03** (VUs = workers − 1) |
| [Decision tables](#3-decision-tables) | roles × actions; run start conditions; the verdict of a run | TC-03, 04; Postman 7, 8 | no defect. It gave the 17 role checks of folder 8 instead of 24 (21 with the 4 target checks of US-21) |
| [State transitions](#4-state-transitions) | run, segment, worker, scenario version | TC-09, 13, 15, 21, 22; RunTransitionsTest; Postman 7 | **DEF-01** (QUEUED → FAILED on a k6 start) |
| [Cause–effect](#5-causeeffect-graph) | changing a limit | TC-24 | no defect |
| [Error guessing / exploratory](#6-error-guessing) | double submit, parallel edits, markup, broken scripts; ways round verification and egress control | ES-01 P1–P9, ES-02 E1–E17 V1–V3, TC-28 | **DEF-04**, **DEF-07**, **DEF-08**, **DEF-12**, **DEF-13**, **DEF-14** |

## 1. Equivalence partitioning

**Target URL** (US-03, US-21, NFR-06). The rule is: http or https, a host that is a verified target (exactly
this host; `demo-target` is verified when the QA stack starts), no user info and no fragment.

| Class | Valid? | Representatives used | Where |
|---|---|---|---|
| E1 verified host, http/https, any port, path or query | valid | `http://demo-target:8090`, `…/products?page=1`, `https://demo-target:8443`, `HTTP://DEMO-TARGET:8090` | TC-15, TC-19.4; KPI-6 (20) |
| E2 other public host, never added | invalid | `http://example.com`, `test.k6.io` | TC-19.1; Postman 7; KPI-6 |
| E2a host added but not verified (token not found, or another host's token) | invalid | `kpi6-a.example.test`, `qa-test.example.test` | TC-30; Postman 6; KPI-6 (5) |
| E3 private, loopback, link-local, metadata | invalid | `127.0.0.1`, `[::1]`, `10.0.0.5`, `169.254.169.254` | ES-01 P2; KPI-6 |
| E4 internal service names | invalid | `control:8080`, `postgres:5432`, `socket-proxy:2375` | ES-01 P2; KPI-6 |
| E5 look-alike hosts | invalid | `demo-target.evil.test`, `api.demo-target`, `demo-targets` | ES-01 P2; KPI-6 |
| E6 tricks with the URL syntax | invalid | `demo-target@evil.test`, `evil.test#@demo-target`, `evil.test/demo-target` | ES-01 P2; KPI-6 |
| E7 other scheme / no scheme | invalid | `ftp://demo-target`, `demo-target:8090` | TC-19.2–3; Postman 7 |

One representative per class would be enough in theory. Classes E3–E6 have several because each is a
different way to get round the check (a different parsing path), and a miss there is a P1 risk (R4).

**Sign-in** (US-23, NFR-05): valid login + valid password / valid login + wrong password / unknown login.
The two invalid classes must give *the same* answer, so that nobody can find out which logins exist (TC-02,
Postman 1).

**Scenario name** (US-01): blank / unique / the same as another in a different letter case (TC-08, Postman 4).

## 2. Boundary value analysis

Two-value BVA on each side of every limit (the boundary and its neighbour outside), plus a typical value.

| Input | Valid range | Values tested | Where | Result |
|---|---|---|---|---|
| Admin: max requests/s | 1–100 000 | 0, 1, 100 000, 100 001 | TC-25, Postman 5 | ✔ |
| Admin: max duration | 10–86 400 s | 9, 10 | TC-25 | ✔ |
| Run: request rate vs. max requests/s (1 000) | ≤ limit | 1 000, 1 001, 2 000 (the AC) | TC-18, Postman 7, KPI-6 | ✔ |
| Run: duration vs. max duration (1 800 s) | 1 – limit | **0**, 1 800, 1 801 | TC-17, Postman 7, KPI-6 | **DEF-02**: 0 became 1 s in the form |
| Run: VUs vs. workers | VUs ≥ workers | **workers − 1**, workers, 100 × workers | TC-14, Postman 7 | **DEF-03**: misleading preview at workers − 1 |
| Run: workers vs. free workers (4) | ≤ free | 4, 5 | TC-20, Postman 7 | ✔ |
| Password length | 12–72 bytes | 11, 12, 72, 73 | Postman 3 | ✔ |
| Script size | ≤ 1 MB | 1 MB, 1 MB + 1 byte | Postman 4 | ✔ |
| Scenario name length | ≤ 200 | 200, 300 | ES-01 P6 | ✔ (O-1: raw message from the API) |
| Worker loss | LOST within 15 s | killed worker; time to LOST 13.9 s, reissued at 15.0 s | TC-22 | ✔ |
| Failed-requests warning (DEF-08 fix) | warn at ≥ 10 % | 0, 9.9 %, 10 %, 100 % | `RunPage.test.tsx` | ✔ |

**Saving work:** the UI and the API check the same limits. The full set of values runs against the API
(Postman, cheap and automated). The manual cases use only the values where the UI adds behaviour of its
own, such as messages, previews and clamping. DEF-02 was exactly such a case: the API refused 0 correctly,
and only the form changed it to 1.

## 3. Decision tables

### 3.1 Who may do what (US-23)

Conditions: the role. Actions: 8 operations. `✔` allowed, `403` refused.

| Action | VIEWER | DEVELOPER | ADMIN | Tested by |
|---|---|---|---|---|
| Read scenarios, runs, workers | ✔ | ✔ | ✔ | Postman 7, TC-03 |
| Create a scenario / save a version | 403 | ✔ | ✔ | Postman 7, TC-03, TC-07 |
| Start a run | 403, no run created | ✔ | ✔ | Postman 7, TC-03, TC-15 |
| Cancel a run | 403 | ✔ | ✔ | Postman 7, TC-21 |
| Read the limits | ✔ | ✔ | ✔ | Postman 7, TC-04 |
| Change the limits | 403 | 403 | ✔ | Postman 7, TC-04, TC-25 |
| Read the audit log | 403 | 403 | ✔ | Postman 7, TC-26 |
| Create users | 403 | 403 | ✔ | Postman 3, 7 |

24 cells. Because the roles are ordered (ADMIN ⊃ DEVELOPER ⊃ VIEWER), it is enough to test, for each
action, the lowest role that is allowed and the highest that is refused. That gives the 17 requests of
folder 7 plus the admin requests of folders 3–5. Every cell of the backend is also covered by
`RunApiTests`, `ScenarioApiTests`, `UserManagementTests` and `AuditApiTests`.

### 3.2 Starting a run (US-03, US-05, US-22, NFR-06)

The Control Service checks the conditions in this order. "–" means *does not matter*, because an
earlier rule already decided.

| Rule | C1 signed in as DEVELOPER+ | C2 host allowed | C3 within limits (rate, duration) | C4 VUs ≥ workers | C5 workers ≤ free | Outcome | Tests |
|---|---|---|---|---|---|---|---|
| R1 | no | – | – | – | – | 403, no run | Postman 7, TC-03 |
| R2 | yes | no | – | – | – | 400 at *Target URL*, audit `run.refused` | TC-19, Postman 6, KPI-6 |
| R3 | yes | yes | no | – | – | 400 naming the limit, audit `run.refused` | TC-17, TC-18, TC-24, Postman 6, KPI-6 |
| R4 | yes | yes | yes | no | – | 400 "At least N, one per worker" | TC-14, Postman 6 |
| R5 | yes | yes | yes | yes | no | 409 "N workers were requested, but only M are free" | TC-20, Postman 6, ES-01 P9 |
| R6 | yes | yes | yes | yes | yes | 202, run QUEUED, audit `run.started` | TC-15, Postman 6 |

The full table has 2⁵ = 32 combinations. The "don't care" entries reduce it to 6 rules, and each rule gets at
least one test. The order of the checks is part of the design: a refused host is reported even when the
limits are also exceeded.

### 3.3 The verdict of a run (US-13)

`RegressionDetector` checks the conditions in this order; the first that decides ends the table. Fail closed:
a run that cannot be compared never passes.

| Rule | C1 run COMPLETED | C2 scenario has a baseline | C3 scenario has rules | C4 run measured requests | C5 every value present (run and baseline) | C6 every rule kept | Verdict | Tests |
|---|---|---|---|---|---|---|---|---|
| V1 | no (FAILED, CANCELLED) | – | – | – | – | – | ERROR "The run FAILED / was CANCELLED …" | `RegressionDetectorTest`, `VerdictApiTests`, TC-40, Postman 13 |
| V2 | yes | no | – | – | – | – | NO_BASELINE, with how to set one | `RegressionDetectorTest`, `VerdictApiTests`, TC-40, Postman 13 |
| V3 | yes | yes | no | – | – | – | ERROR "… no threshold rules …" (the database keeps at least one rule once there is a baseline) | `RegressionDetectorTest` |
| V4 | yes | yes | yes | no | – | – | ERROR "… measured no requests …" | `RegressionDetectorTest`, `VerdictApiTests` |
| V5 | yes | yes | yes | yes | no | – | ERROR naming the value and the rule | `RegressionDetectorTest` |
| V6 | yes | yes | yes | yes | yes | no | FAIL | `RegressionDetectorTest`, `VerdictApiTests`, TC-39 |
| V7 | yes | yes | yes | yes | yes | yes | PASS | `RegressionDetectorTest`, `VerdictApiTests`, `VerdictTimingTests`, TC-39, Postman 13 |

C6 is itself a table: each rule is metric × operator × tolerance type, and the run's value is checked **at** the
limit (kept), **just beyond** it (broken) and **well inside** it, also with a baseline of 0 and tolerances 0
and at their maximum: 27 rows in `RegressionDetectorTest.decisionTable`. The database repeats the last step
(`verdict_rule_results_status_limit_ck`), so a stored status can never disagree with its values.

## 4. State transitions

### 4.1 Run

```mermaid
stateDiagram-v2
    [*] --> QUEUED: start (202)
    QUEUED --> RUNNING: every worker started k6
    QUEUED --> FAILED: a worker cannot start k6 (30 s)
    QUEUED --> CANCELLING: cancel
    RUNNING --> COMPLETED: every segment FINISHED
    RUNNING --> FAILED: k6 error / no worker for a lost segment
    RUNNING --> CANCELLING: cancel
    CANCELLING --> CANCELLED: every worker stopped (≤ 10 s)
    COMPLETED --> [*]
    FAILED --> [*]
    CANCELLED --> [*]
```

| Transition | Covered by (system level) | Unit |
|---|---|---|
| QUEUED → RUNNING | TC-15 (4.9 s), Postman 6 | RunTransitionsTest |
| RUNNING → COMPLETED | TC-15, TC-16, KPI-2 (25 runs) | RunTransitionsTest |
| QUEUED → FAILED | **DEF-01** (cycle 1: runs 7, 10, 19, 21, 23) | RunTransitionsTest |
| RUNNING → FAILED | ES-01 P4 (script error: exit code 107) | RunTransitionsTest |
| QUEUED → CANCELLING → CANCELLED | KPI-6 (allowed starts are cancelled at once) | RunCancelApiTests |
| RUNNING → CANCELLING → CANCELLED | TC-21 (4.0 s), Postman 6 | RunCancelApiTests |
| **Invalid:** COMPLETED → CANCELLING | Postman 6 "Cancelling an ended run is refused (409)" | RunTransitionsTest (every forbidden pair throws) |
| **Invalid:** two cancels at once | ES-01 P7: both 202, one CANCELLED (idempotent) | RunCancelApiTests |

All 8 valid transitions are covered at system level (0-switch coverage, 100 %). `RunTransitionsTest`
checks the complete table, valid and invalid pairs alike.

**What it found:** DEF-01 came from walking the QUEUED → FAILED transition on purpose with a k6 start.
The defect showed in 21 % of the runs on the cycle-1 build.

### 4.2 Segment and worker

| Model | States | Covered by |
|---|---|---|
| Segment | ASSIGNED → RUNNING → FINISHED / FAILED / CANCELLED; RUNNING → LOST → a new attempt ASSIGNED | TC-22 (attempt 2 after 15.0 s), RunReassignApiTests, RunTransitionsTest |
| Worker | ONLINE ⇄ BUSY; → LOST (no heartbeat 13 s); → OFFLINE (clean stop); LOST/OFFLINE → ONLINE (same record) | TC-13 (OFFLINE after `docker stop`, ONLINE again 16 s later, same entry), TC-22 (LOST after `docker kill`, 13.9 s), HeartbeatMonitorTickTests |
| Scenario version | v1 → (changed script) → v2; (same script) → v1 stays; (save from an old version) → 409 | TC-09, TC-10, Postman 4, ES-01 P5 |

## 5. Cause–effect graph

**Changing a limit** (US-22, TC-24):

| Cause | Effect |
|---|---|
| C1 admin saves a new max requests/s (500) | E1 the audit log has `limits.changed` with the old and new value |
| C2 a run is started after C1 with rate 600 | E2 refused naming 500 |
| C3 a run that was started before C1 | E3 keeps the limit it was started with (1 000) |
| C1 ∧ C2 → E1 ∧ E2; C1 ∧ C3 → E3 (not changed afterwards) | |

The graph gave TC-24 its step 3 (check an *older* run), which a plain functional case would miss.

## 6. Error guessing

From experience with web apps and with this design: double submit, parallel edits of the same object,
parallel cancels, markup in text, very long text, broken scripts, scripts that ignore the target URL,
unknown URLs, deep links without a session. They were used as the charter of the exploratory session
[ES-01](exploratory/session-01.md) and in TC-05 and TC-28. Error guessing found 3 of the 10 defects,
among them the only security defect (DEF-07). The structured techniques do not reach it, because the risk
lies in what the *script* does, not in any input field. ES-02 ([session-02.md](exploratory/session-02.md))
used the same idea against US-21 and T-06: script options, k6 APIs and modules that might skip the URL check,
lookalike target URLs, and deleting a target during a run. It found DEF-12 to DEF-14.
