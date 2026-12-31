# Test strategy

How LTP is tested: what, why, how much, with which tools, and when testing is done. The plan is driven by
risk: the parts whose failure does the most harm get the most and the earliest testing (§5).

Contents: 1 Focus · 2 System under test · 3 Scope · 4 Goals · 5 Risk analysis and priorities ·
6 Entry and exit criteria · 7 Test levels and types · 8 Design techniques · 9 Tools and configuration ·
10 Environments · 11 Cycles and schedule · 12 Roles · 13 Deliverables

## 1. Focus

**Combined, led by quantitative testing.** LTP is a measuring instrument. Its users act on the numbers it
reports (p95, requests/s), so the main question is quantitative: *are the numbers right, and does the
platform keep to its limits?* We answer it with measured, repeatable evidence: automated suites in CI,
metrics per test cycle compared across cycles, and the KPI experiments (KPI-2 accuracy, KPI-5 history,
KPI-6 misuse). Qualitative testing is added where numbers cannot see the problem: is a result
*understood* correctly, does a message help? For that there is one structured exploratory session and a
heuristic evaluation of the UI with screenshots.

Why not only quantitative: a fully green automated suite still let DEF-08 through (a run where every
request failed looked like a good run). Only a person reading the page sees that. Why not only
qualitative: the percentile merge (R2) can be wrong by a few per cent. Nobody sees that on a screen; only
a comparison with the raw samples shows it (KPI-2).

## 2. System under test

| Item | What | Version under test |
|---|---|---|
| Control Service | Spring Boot 4 / Java 25: API, run state machine, scheduling of segments, merge of t-digests, limits, audit | cycle 1: `4996212`; cycle 2: `4996212` + the defect fixes ([execution/](execution/)) |
| Worker | Spring Boot: registers, starts k6 in Docker per segment, tails k6 output, sends per-second t-digests | same |
| Web | React + TypeScript + Mantine SPA, served by Caddy (HTTPS) | same |
| k6 | `grafana/k6:2.4.0`, pinned | — |
| Demo Target | a shop API with a known latency model (log-normal + slow tail) | same |
| Database | PostgreSQL 18.7, schema by Flyway (V1–V10) | — |

## 3. Scope

**In scope:** everything implemented by the end of Sprint 2/3. This means the user stories US-01–08, US-10,
US-22, US-23, US-25 and the audit log (NFR-06), and the NFRs that can be checked on one machine:
NFR-03 (accuracy, KPI-2), NFR-04 (worker loss), NFR-05 (security of the API), NFR-06 (misuse, KPI-6),
NFR-08 (360/768/1280 px). The breakdown is in [requirements.md](requirements.md).

**Out of scope, and why:**

| Not tested | Why | When |
|---|---|---|
| US-09 live updates (SSE), US-26 | not implemented yet ([requirements.md](requirements.md#not-implemented-yet)); there is nothing to test. The UI polls instead of SSE; that is tested | with their sprint (S3–S5) |
| Scripts that hide where they send load (T-06.3, DEF-13) | egress control checks the URL of each request; a request `name` tag, the `hosts` option and a gRPC connect without a call are not seen (ES-02 E1, E2, E11) | with an IP check or an egress proxy (future work) |
| KPI-1 (regression detection), KPI-3 (scaling), KPI-4 (verdict latency) | many hours of runs, KPI-3 on separate machines (evaluation plan: about 6 h). The short subset KPI-2/5/6 was chosen for this criterion. KPI-1 and KPI-4 were measured on 29–30 Dec 2026 ([results](experiments/README.md#results)) | KPI-3: measured on 30 Dec 2026 on separate VMs |
| Usability with real users | an expert heuristic evaluation is done instead, with its limits stated | not planned |
| NFR-01 live latency on the public host | measured on one laptop so far ([analytics](../analytics/README.md#measurements)). NFR-02 was measured on 30 Dec 2026, on a laptop ([results](experiments/README.md#nfr-02-capacity-of-the-control-service-30-dec-2026)) | Sprint 6 |
| Browsers other than Chromium; screen readers | e2e runs Chromium at 3 widths with axe-core. Firefox and Safari are not in CI yet | before release |
| Load testing of the Control Service itself | only its CPU with 8 workers (NFR-02) and KPI-3; no search for its limit | not planned |

## 4. Goals

Each goal is measured; [metrics/dashboard.md](metrics/dashboard.md) shows the values per cycle.

| ID | Goal | Measure | Target |
|---|---|---|---|
| G1 | The main functions work | pass rate of the P1 manual cases | 100 % |
| G2 | No serious defect ships | open Critical/High defects | 0 (a deferred one needs a recorded risk decision) |
| G3 | The numbers are right (NFR-03) | KPI-2: error of the platform's p95/p99 against the exact value | ≤ 5 % |
| G4 | Every run can be repeated (KPI-5) | share of complete run records | 100 % |
| G5 | No misuse (NFR-06) | KPI-6: not-allowed starts accepted / allowed starts accepted | 0 / 20 and 20 / 20 |
| G6 | The code is tested | line coverage per module (CI gate) | ≥ 70 % |
| G7 | Every requirement is tested | acceptance criteria of implemented stories with at least one test | 100 % |
| G8 | Tests are trustworthy | flaky tests in CI (pass on retry) | 0 known |

## 5. Risk analysis and priorities

Each risk is scored *likelihood × impact*, each on a scale of 1 (low) to 3 (high). The score sets the
priority of the tests that cover it: **P1** = score 6–9, **P2** = 4, **P3** = 2–3, **P4** = 1. P1 is tested
first, in every cycle and at every level. P4 only gets the full regression.

| ID | Risk | L | I | Score | Priority | Where it is tested |
|---|---|---|---|---|---|---|
| R1 | Wrong load is generated: VUs or rate split wrongly over the workers, rate cap missing | 2 | 3 | 6 | **P1** | unit (`SegmentLoadTest`, `SegmentMathTest`, `K6CommandTest`), TC-14, TC-15, TC-18, Postman 7 |
| R2 | Wrong results: percentiles averaged instead of merged, wrong window (warm-up) | 2 | 3 | 6 | **P1** | unit (`ClusterMathTest`, `DigestCodecTest`, `K6ContainerRunnerTest`), TC-16, **KPI-2** |
| R3 | A run never ends or ends wrongly: lost worker, cancel, k6 start failure | 2 | 3 | 6 | **P1** | integration (`RunCancelApiTests`, `RunReassignApiTests`, `RunTransitionsTest`), TC-15, TC-21, TC-22, ES-01 — found **DEF-01** |
| R4 | Misuse: load against a host that is not a verified target, or above the limits | 2 | 3 | 6 | **P1** | TC-17–19, TC-24, TC-29–31, Postman 6–7, **KPI-6**, ES-01 — found **DEF-07** (fixed by US-21 + T-06), ES-02 — found **DEF-12**, **DEF-13**, **DEF-14** (see below); TC-48 |
| R5 | Access without the right role; CSRF; data of the API without sign-in | 2 | 3 | 6 | **P1** | `AllEndpointsRequireSignInTests`, `BrowserSignInFlowTests`, TC-01–06, Postman 1, 7 |
| R6 | A scenario version changes or is lost (versions are immutable) | 1 | 3 | 3 | P3 → **P2*** | integration (`ScenarioVersionApiTests`, `ScenarioVersionConcurrencyTests`), TC-09, TC-10, Postman 4, ES-01 P5 |
| R7 | A run's record is incomplete, so it cannot be repeated | 2 | 2 | 4 | **P2** | **KPI-5**, TC-16 |
| R8 | Users misread results or cannot start a run | 2 | 2 | 4 | **P2** | heuristic evaluation, ES-01 — found **DEF-08** |
| R9 | Layout breaks on a phone or tablet (NFR-08) | 1 | 2 | 2 | P3 | e2e at 360/768/1280 px with axe-core, TC-27 — found **DEF-10** (cycle 2) |
| R10 | Admin settings out of range break runs | 1 | 2 | 2 | P3 | TC-25, Postman 5 |
| R11 | Audit log misses an entry | 1 | 2 | 2 | P3 | TC-26, Postman 9, KPI-6 — found **DEF-09** (cycle 2) |
| R12 | Cosmetic: wording, 404 page | 1 | 1 | 1 | P4 | TC-28 |
| R13 | Wrong verdict or gate: a regression passes (false PASS) or a good build is stopped (false FAIL); a run that cannot be compared passes | 2 | 3 | 6 | **P1** | unit decision table (`RegressionDetectorTest`, 27 rows: every metric, operator and tolerance type at, beyond and inside the limit), integration (`VerdictApiTests`, `SchemaV15Tests`, `DemoDataTests`), **KPI-4** (`VerdictTimingTests`), TC-39, TC-40, Postman 13; the gate (US-16): `GateApiTests`, TC-42, Postman 15, the A/A gate on every push to `main` (T-17); confirmation before FAIL (US-14), against a false FAIL from noise: `ConfirmationTest` (decision table over consecutive runs: kept runs, skipped runs, a new baseline, rule edits, 1 to 5 runs), `SchemaV16Tests`, TC-43, Postman 16; a comparison that misleads (US-19): `RunComparisonTest` (decision table: direction, limits, zero and missing values, every warning), TC-45, Postman 18; a trend that misleads (US-20): `TrendTest` (which run is the reference, every other set-up), TC-46, Postman 19 |
| R14 | A user cannot tell why a run failed or an input was refused, or takes the results of a broken script for real ones | 2 | 2 | 4 | P2 | unit tests on real k6 logs (`K6ErrorLinesTest`), the real k6 (`K6ContainerRunnerTest`), API (`RunApiTests`, `ValidationMessagesTest`), TC-47, Postman 20 — found by HE-02, HE-03 and O-1 |

\* R6 is raised to P2 by a project rule: *scenario versions are immutable* (CLAUDE.md). A broken version
history destroys the comparison of runs, which is the purpose of the tool.

**Accepted risk.** DEF-07 (a script can call other hosts) is fixed by target verification (US-21) and egress
control (T-06); ES-02 confirmed the fix. What remains of R4 are the gaps of a URL-only check: the request
`name` tag and the `hosts` option (accepted when T-06 was designed) and a gRPC connect without a call
(DEF-13, found by ES-02). They are accepted for the QA and demo stacks because only signed-in developers can
start runs, every start is audited, and the rate and duration limits still apply. The decision on
DEF-13, what limits it and when to decide again are in [defects.md](execution/defects.md#def-13). DEF-12 (k6
fetching extension binaries) and DEF-14 (deleting a target did not stop its runs) are fixed.

**Effect of the prioritisation, measured in cycle 1:** the 14 P1 cases are 50 % of the 28 cases and
74 % of the execution time (the P1 cases are the long ones: they start runs). They found 3 of the 4
defects that the cases found (75 %); the 14 P2–P4 cases found 1 (DEF-05, Low). Both High/Medium defects
found by cases (DEF-01, DEF-02) came from P1 cases; the other two (DEF-07, DEF-08) came from the
exploratory session. Run P1 first, the cycle had 3 defects after 1.3 minutes of execution; run in ID
order, it needed 1.9 minutes. The last, Low defect came later in P1-first order (4.6 instead of 2.7
minutes), which is the intended trade-off: the important defects first.
Details: [metrics/dashboard.md](metrics/dashboard.md#risk-based-prioritisation).

## 6. Entry and exit criteria

**Entry to a test cycle** (all must hold):
1. The build passed the pipeline: format, lint and types; unit and integration tests; e2e at 3 widths; the
   coverage gate (≥ 70 % lines per module); the image scans.
2. The QA stack is up from that commit: `sh testing/qa-env.sh up`, 4 workers ONLINE.
3. The smoke cases TC-01, TC-07, TC-12 and TC-15 pass. If one fails, the cycle is **suspended**. It resumes
   with a new build.
4. Test data is set up (users per role, a base scenario: [manual/test-cases.md#set-up](manual/test-cases.md#set-up)).

**Exit from a cycle, release-ready** (all must hold):
1. 100 % of the P1 and P2 cases executed; every P1 case passes.
2. No open Critical or High defect, except one with a recorded risk decision (§5).
3. The Newman collection passes 100 % of its assertions.
4. KPI-2 ≤ 5 %, KPI-5 = 100 %, KPI-6 = 0 / 20 and 20 / 20.
5. Every acceptance criterion of an implemented story has at least one passing test ([traceability.csv](traceability.csv)).
6. Every fixed defect is retested in the next cycle.

**Why these criteria:** each is tied to a P1/P2 risk. Criteria 1 and 2 cover R1–R5, criterion 4 covers R2, R4
and R7, and criterion 5 makes sure no requirement is left untested by accident.

## 7. Test levels and types

| Level / type | What it checks | Tool | Runs | Automated |
|---|---|---|---|---|
| Static | format, lint, types; vulnerable dependencies | Prettier, oxlint, tsc; npm audit, Trivy | every push (CI stage 1, 3) | yes |
| Unit | one class or component: split, merge, state rules, forms | JUnit 5 + AssertJ; Vitest + Testing Library | every push (CI stage 3) | yes |
| Integration | Control Service with a real PostgreSQL (Testcontainers), Flyway, security, worker protocol | Spring Boot Test, Testcontainers | every push | yes |
| End-to-end (UI) | user flows in a real browser against a fake API; 360/768/1280 px; accessibility | Playwright + axe-core | every push | yes |
| API (system) | the real stack through Caddy: security, BVA, decision tables, runs, roles, audit | **Postman** collection, run by **Newman** | every push (CI stage 5) and each cycle | yes |
| Smoke (system) | the deployed stack: health, sign-in, a finished load test | `deploy/smoke/smoke.sh` | every push (CI stage 5) | yes |
| System, manual | 28 cases on the real stack, with screenshots | [manual/test-cases.md](manual/test-cases.md), helper [capture.mjs](manual/capture.mjs) | each cycle | assisted |
| Exploratory | what the cases do not expect | session-based ([exploratory/](exploratory/)) | once per release | no |
| Usability | Nielsen's heuristics | [heuristic-evaluation.md](heuristic-evaluation.md) | once per UI release | no |
| Non-functional | accuracy (KPI-2), history (KPI-5), misuse (KPI-6); detection (KPI-1) and verdict latency (KPI-4) once, on the public host; scaling and loss of a worker (KPI-3) once, on separate VMs | [experiments/kpi.py](experiments/kpi.py) | each cycle | yes |
| Regression | everything above that is automated, plus the manual cases | CI + cycles | every push / cycle | mostly |

## 8. Design techniques
Equivalence partitioning, boundary value analysis, decision tables, state transitions, cause–effect and
error guessing. Where each is used and what it found: [test-design.md](test-design.md).

## 9. Tools and configuration

| Tool | Version | Used for | Configuration |
|---|---|---|---|
| Postman / Newman | collection v2.1, Newman 6.2.3 | API tests | [api/ltp.postman_collection.json](api/ltp.postman_collection.json), [api/qa.postman_environment.json](api/qa.postman_environment.json), [api/package.json](api/package.json) (`npm test`). See [api/README.md](api/README.md) |
| GitHub Issues | — | defect tracking | label `defect` + `severity:*`; drafts in [execution/defects.md](execution/defects.md) |
| GitHub Actions | — | CI: runs every automated level, keeps the reports as artifacts | [.github/workflows/pipeline.yml](../.github/workflows/pipeline.yml), [cicd/README.md](../cicd/README.md) |
| JUnit 5, AssertJ, Testcontainers, JaCoCo | from the Spring Boot 4 BOM; JaCoCo gate 70 % | backend tests and coverage | root [pom.xml](../pom.xml) (`coverage-gate`) |
| Vitest, Testing Library | see [web/package.json](../web/package.json) | web unit/component tests | `web/vite.config.ts` |
| Playwright, axe-core | 1.65.1 | e2e at 3 widths; driving the manual cases | `web/playwright.config.ts`; [manual/capture.mjs](manual/capture.mjs) |
| Docker Compose | Engine 29.9 | QA stack | [docker-compose.qa.yml](docker-compose.qa.yml), [qa-env.sh](qa-env.sh) |
| Python 3.14, numpy, matplotlib | — | KPI experiments, metrics and charts | [experiments/kpi.py](experiments/kpi.py), [metrics/collect.py](metrics/collect.py) |

## 10. Environments

| Environment | Where | What runs there |
|---|---|---|
| CI | GitHub-hosted Ubuntu runner | static checks, unit, integration, e2e; stage 5 starts the whole stack with Compose and runs the smoke test and Newman |
| QA | the developer's machine, Compose project `ltp-qa` (own network, volumes and ports, never touching the dev stack). HTTPS on `localhost:18543`, 4 workers, k6 outputs kept for KPI-2 | manual cycles, exploratory session, KPI experiments, Newman |
| Dev | `docker-compose.dev.yml` | development only, not used for testing |

The QA stack is built from the checked-out commit and gets new random secrets in `testing/.qa.env`
(gitignored). How to start it: [README.md](README.md#reproduce).

## 11. Cycles and schedule

| Cycle | Build | Content | Result |
|---|---|---|---|
| 1 | `4996212` | smoke; 28 manual cases; Newman; exploratory session ES-01; heuristic evaluation | 8 defects; exit criteria not met ([cycle-1.md](execution/cycle-1.md)) |
| fix | `4996212` + fixes | 7 defects fixed, each with a test; DEF-07 deferred | — |
| 2 | fixes, new images | full regression: 28 manual cases, Newman, KPI-2/5/6, automated suites | 28 of 28 pass, KPIs met, 2 new defects fixed in the cycle, DEF-01 needed a second fix; exit criteria met ([cycle-2.md](execution/cycle-2.md)) |

## 12. Roles

| Role | Who |
|---|---|
| Test owner; developer; spot-checks the evidence and creates the GitHub issues | the project author |
| Test design, execution of the manual cases with the Playwright helper, exploratory session, heuristic evaluation, experiments, reports | Claude (AI assistant), on the author's request. Each report says so |

## 13. Deliverables
Strategy (this file) · [requirements breakdown](requirements.md) and [traceability](traceability.csv) ·
[test design](test-design.md) · [manual cases](manual/test-cases.md) · [Postman collection](api/) ·
[execution reports and defects](execution/) · [exploratory session](exploratory/session-01.md) ·
[heuristic evaluation](heuristic-evaluation.md) · [KPI experiments](experiments/) ·
[metrics and dashboard](metrics/) · [technical report](report.md).
