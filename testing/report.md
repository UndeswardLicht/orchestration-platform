# Technical report: testing of LTP

**LTP** (Load Testing Platform) runs k6 load tests on several workers at once and merges their results into
one set of cluster numbers: requests per second, error rate, and percentiles (p50, p95, p99) built by
merging t-digests. This report summarises how it was tested in December 2026 (Sprints 2/3), what was found,
what the numbers say, and what should come next. All evidence is in this folder ([README](README.md)).

Contents: 1 System under test · 2 Strategy · 3 Work done · 4 Defects · 5 Automated checks · 6 Results ·
7 Comparison of methods · 8 Conclusions and recommendations · 9 Limits of this work

## 1. System under test

| Part | What it does | Risk if it is wrong |
|---|---|---|
| Control Service (Spring Boot 4, Java 25, PostgreSQL) | API, users and roles, scenarios with immutable versions, run state machine, splits a run into segments, merges the workers' t-digests, limits, audit log | wrong load, wrong numbers, misuse, lost history |
| Worker (×N) | registers, starts k6 2.4.0 in Docker for its segment, sends a t-digest per second | runs that do not start, stop or report |
| Web (React, Mantine) | starts runs and shows results at 360/768/1280 px | results misread |
| Demo Target | a shop API with a known latency model, the only allowed target in test stacks | — |

12 of the 26 user stories were implemented at the time of testing; the testable part was broken down into
40 items ([requirements.md](requirements.md)).

## 2. Strategy

**Combined, led by quantitative testing** ([strategy.md](strategy.md)). LTP is a measuring instrument:
users act on its p95. So the main questions are measured: is the p95 right (KPI-2), is every run recorded
completely (KPI-5), can it be misused (KPI-6), do the functions pass in each cycle. Qualitative methods (an
exploratory session, a heuristic evaluation) cover what a number cannot: whether a person reads the result
correctly.

**Risk-based.** 12 risks were scored likelihood × impact ([strategy.md §5](strategy.md#5-risk-analysis-and-priorities)).
The five P1 risks are wrong load (R1), wrong results (R2), runs that never end or end wrongly (R3), misuse
(R4) and access control (R5). The score sets the priority of each test case (P1–P4), the order of
execution, and the depth: P1 risks are covered at every level, from unit test to KPI experiment.

**Scope.** Everything implemented. Not tested, with reasons and a date ([strategy.md §3](strategy.md#3-scope)):
stories that do not exist yet, KPI-1/3/4 (need later features or hours on separate machines), usability with
real users (not planned), other browsers.

**Entry and exit criteria** ([strategy.md §6](strategy.md#6-entry-and-exit-criteria)): a cycle starts on a build
that passed the whole pipeline and the 4 smoke cases; the system is release-ready when all P1 cases pass, no
High defect is open without a risk decision, Newman is 100 %, the three KPIs meet their targets, and every
fixed defect has been retested.

## 3. Work done

| Activity | Size | Where |
|---|---|---|
| Requirements breakdown, traceability | 40 items, each traced to its tests | [requirements.md](requirements.md), [traceability.csv](traceability.csv) |
| Test design | 6 techniques; e.g. BVA on 11 numeric limits, a role × action decision table (17 checks instead of 24), a run state diagram | [test-design.md](test-design.md) |
| Manual test cases | 28 (14 P1), 4 of them smoke | [manual/test-cases.md](manual/test-cases.md) |
| API tests | Postman collection, 72 requests / ~240 assertions, run with Newman locally and in CI | [api/](api/README.md) |
| Cycle 1 | 28 cases, Newman, on build `4996212` | [execution/cycle-1.md](execution/cycle-1.md) |
| Exploratory session ES-01 | 40 min, 9 probes, charter on starting and reading runs | [exploratory/session-01.md](exploratory/session-01.md) |
| Heuristic evaluation | 16 findings against Nielsen's 10 heuristics, severity 0–4 (14 in cycle 1, 2 in cycle 2) | [heuristic-evaluation.md](heuristic-evaluation.md) |
| Fixes | 9 defects fixed, each with a unit, component, API or e2e test; 1 deferred | [execution/defects.md](execution/defects.md) |
| Cycle 2 | retest of every fix, full regression, Newman, KPI experiments | [execution/cycle-2.md](execution/cycle-2.md) |
| KPI experiments | KPI-2: 25 runs; KPI-6: 45 start attempts (twice); KPI-5: all 81 runs of the cycle | [experiments/](experiments/README.md) |
| Metrics, dashboard, CI | collector + 6 charts; Newman and the dashboard added to the pipeline | [metrics/](metrics/README.md), [cicd/README.md](../cicd/README.md) |

## 4. Defects

10 defects, 2 High, 3 Medium, 5 Low ([defects.md](execution/defects.md)). Each is also a GitHub issue.

| ID | Defect | Severity | Found by | Outcome |
|---|---|---|---|---|
| DEF-01 | Runs fail at random with "Cannot start k6: NoHttpResponseException" (5 of 24 runs) | High | TC-17, TC-21 (state transition) | fixed in the Docker transport; **the first fix failed its retest** |
| DEF-02 | Duration 0 silently becomes 1 s and the run starts | Medium | TC-17 (BVA) | fixed |
| DEF-03 | 3 VUs on 4 workers: preview "0–1 VUs" instead of a warning | Low | TC-14 (BVA) | fixed |
| DEF-04 | "Must not be null." after a broken link | Low | exploratory | fixed |
| DEF-05 | "1 VUs" | Low | TC-20 | fixed |
| DEF-06 | Smoke test always prints "2 workers" | Low | review | fixed |
| DEF-07 | A script can send load to any host; only the Target URL is checked | High | exploratory | **deferred** to Sprint 3 (US-21), risk accepted for test stacks |
| DEF-08 | A run where every request failed looks like a good run (green, p95 0 ms) | Medium | exploratory | fixed: warning on the run page |
| DEF-09 | A start refused for a malformed target URL is not audited | Medium | KPI-6 (cycle 2) | fixed, retested by repeating KPI-6 |
| DEF-10 | Status and version badges cut ("CANCE…") by long neighbouring cells | Low | TC-23 (cycle 2) | fixed in the theme; e2e check added |

**DEF-01 is the most instructive.** The worker talks to Docker through HAProxy, which closes idle
connections after 10 s; the Docker client reused such dead connections. The first fix retried the three
container calls once. Its retest, the first KPI runs on the new build, still failed 4 of 9 runs: the
failures had moved to an image check before the container calls, and the pool could hold more than one
dead connection. The second fix retries at the transport level, for every Docker call, up to 4 times, with
the request body kept for each attempt (6 unit tests). Its retest: 81 runs in cycle 2, none failed at the start. Without a retest cycle
the first fix would have been reported as done.

## 5. Automated checks

| Layer | Tool | Size | Architecture |
|---|---|---|---|
| Static | Prettier, oxlint, tsc; npm audit, Trivy | whole web app; all dependencies and images | CI stage 1 and 3; warnings fail |
| Backend unit + integration | JUnit 5, AssertJ, Spring Boot Test, Testcontainers (PostgreSQL, k6) | 487 tests before the DEF-09 test (+4 cases), line coverage 94.4 % (gate 70 % per module); exact current numbers in the dashboard after `mvn verify` | real database and real k6 instead of mocks where it matters (percentile maths, migrations, worker protocol); one test class per behaviour (`RunTransitionsTest`, `ClusterMathTest`, …) |
| Web unit / component | Vitest, Testing Library | 142 tests | user-level queries (role, label), no implementation details; boundary tests as `it.each` tables |
| Web e2e | Playwright + axe-core | 78 tests × 3 viewports = 234 (15 user flows; every page checked for overflow, badge text and axe) | one reusable fake API module (`web/e2e/fakeApi.ts`) that behaves like the real endpoints; role-based locators and auto-waiting instead of sleeps; every test at 360/768/1280 px |
| API (system) | Postman collection + Newman | 72 requests, ~240 assertions | collection-level scripts for CSRF and timing (written once); variables chain the folders; polling with a try counter, not sleeps; no secrets in files |
| System, manual-assisted | Playwright script [capture.mjs](manual/capture.mjs) | 28 cases | drives the steps and records evidence; the verdict stays with the tester |
| Experiments | Python ([kpi.py](experiments/kpi.py)) | 3 KPIs | one small API client; every result as CSV + environment JSON |
| Metrics | Python ([collect.py](metrics/collect.py)) | 6 charts, dashboard | reads only files; the same script locally and in CI |

**CI** ([cicd/README.md](../cicd/README.md)) runs static checks, backend, web unit and e2e on every pull request;
on `main` it also deploys the stack, runs the smoke test and the Postman collection against it, and builds the
dashboard from that run's reports (artifact `test-metrics`).

The page-object pattern was not used: the e2e tests are short user flows over small pages, and Playwright's
role locators (`getByRole('button', { name: 'Start run' })`) already name elements the way a user does, so a
change of markup does not break them. The reusable part is the fake API, which every e2e test shares.

## 6. Results

All numbers below come from [metrics/dashboard.md](metrics/dashboard.md), computed by `collect.py` from the
committed CSV and XML files.

### 6.1 Cycles compared

| Measure | Cycle 1 | Cycle 2 | Target |
|---|---|---|---|
| Manual cases passed | 26 of 28 (92.9 %) | 28 of 28 (100 %) | — |
| P1 cases passed | 12 of 14 (85.7 %) | 14 of 14 (100 %) | 100 % (G1) |
| Passed at the first attempt | 89.3 % | 96.4 % | — |
| Newman assertions passed | 239 of 239 | 236 of 236 | 100 % |
| Runs that failed at the start | 2 of 13 | 0 of 81 | 0 |
| Open High defects at the end | 2 | 1 (DEF-07, deferred with a risk decision) | 0 without a decision (G2) |

**Interpretation.** The cases and the helper were the same in both cycles, so the rise in pass rate is the
effect of the fixes. The change that matters most is stability: in cycle 1 one run in five could fail before it
started (DEF-01); in cycle 2 none of 81 did. Cycle 2 still found two defects, both in places cycle 1 had not
looked at (an audit entry for a malformed URL; a layout that breaks only with long data). Testing did not run
dry, but what it finds has become smaller: 2 High + 2 Medium in cycle 1, 1 Medium + 1 Low in cycle 2.

### 6.2 KPI experiments

| KPI | Result | Target | Met |
|---|---|---|---|
| KPI-2 accuracy of p95 / p99 (25 runs, 84 175 requests) | worst error 0.83 % / 3.19 % | ≤ 5 % | ✅ |
| KPI-5 complete run records | 81 of 81 | 100 % | ✅ |
| KPI-6 misuse | not allowed 0 of 20; allowed 20 of 20; over a limit 0 of 3 | 0/20, 20/20 | ✅ |

![KPI-2](metrics/charts/kpi2.png)

**Interpretation.** The percentile merge works: the platform's p95 is within 1 % of the exact value in every
run, and it counts exactly the requests the raw output contains. The comparison line is the point of the
experiment: averaging the workers' percentiles, which a simpler design would do, is as good as merging when the
load is even (≤ 1.3 % for p95) but wrong by **12–23 %** for p95 when one worker sees slower responses, in every one
of the 10 uneven runs. A demo with even load would never show the difference. The p99 errors of the platform are
larger (up to 3.2 %) because the p99 of 20 s rests on 15–60 requests; that is a property of the sample size, not of
the merge, and it stays within the target.

### 6.3 Defects

10 defects: 2 High, 3 Medium, 5 Low. 8 closed after a passing retest, 1 needed two fixes (DEF-01), 1 deferred
(DEF-07). Defect density: 0.25 per testable requirement item.

| Found by | Defects | Which |
|---|---|---|
| Scripted manual cases | 5 | DEF-01, 02, 03, 05, 10 |
| Exploratory session | 3 | DEF-04, **DEF-07**, DEF-08 |
| Experiment (KPI-6) | 1 | DEF-09 |
| Review of test tooling | 1 | DEF-06 |
| Automated suites in CI | 0 | — (all 10 were in builds whose suites were green) |

![Defects by technique](metrics/charts/defects-by-technique.png)

**Interpretation.** Boundary values and state transitions found the functional defects (DEF-01, 02, 03); error
guessing and exploration found the ones nobody had written a case for, among them the only security gap (DEF-07)
and the most misleading screen (DEF-08). Leakage past the automated suites is 10 of 10: the suites check what the
developer expected, and every defect here was something not expected. They are still the reason the fixes are
safe: each fix came with a test, and the e2e suite caught a regression introduced by a fix (HE-10) before it was
used.

### 6.4 Risk-based prioritisation

![Defects over execution time](metrics/charts/risk-order.png)

In cycle 1 the 14 P1 cases were 50 % of the cases and 74 % of the execution time and found 3 of the 4 defects the
cases found, including both High/Medium ones. Run P1 first, 3 defects were known after 1.3 minutes of execution
instead of 1.9 minutes in ID order. The cost: the last, Low defect (DEF-05) came later (4.6 instead of 2.7 min).
That is the intended trade-off.

### 6.5 Coverage and automated suites

- **Requirements:** 40 of 40 items have an automated test, 33 also a manual case, 13 an experiment; 39 of 40 pass
  fully, NFR-06 partly (DEF-07). ([traceability.csv](traceability.csv))
- **Automated suites** and **backend line coverage** per module: see the dashboard; numbers from the reports of the
  last local run and, for every push, from the CI job *Report · test metrics dashboard*.

![Automated suites](metrics/charts/automated-suites.png)

## 7. Comparison of methods

| Method | Defects (of 10) | Effort in this work | What it is good at | What it missed |
|---|---|---|---|---|
| Automated suites (unit, integration, component, e2e) | 0 new; 1 regression of a fix caught | runs in CI on every push, ~10 min | keeping fixed things fixed; exact rules (BVA tables, state machine, maths) | anything the author did not foresee: all 10 defects |
| API tests (Postman / Newman) | 0 | 30–40 s per run; ~240 assertions | the deployed stack end to end: TLS, cookies, CSRF, roles, limits | the UI: the API refused duration 0 while the form turned it into 1 s (DEF-02) |
| Scripted manual cases (28) | 5 | ~35 min per cycle, 5 min of it the helper | the UI as a user meets it; state transitions with timing | rare inputs nobody wrote a case for |
| Exploratory session (40 min) | 3, incl. the security gap | 40 min | new risks: DEF-07 (High), DEF-08 | coverage is not repeatable unless the probes are kept (they are) |
| Heuristic evaluation | 3 overlap + 2 recommendations | ~1 h | why a screen misleads (HE-01 = DEF-08) | how real users manage: that needs a study with users |
| KPI experiments | 1 (DEF-09) | ~45 min of machine time | numbers no other method gives (percentile accuracy); load on 81 runs, which made DEF-01's retest meaningful | — |
| Review of test tooling | 1 (DEF-06) | minutes | cheap | — |

**Quantitative vs qualitative.** The quantitative methods give the evidence a measuring tool needs: KPI-2
proves the merge right to within 1 %, KPI-5 and KPI-6 prove properties over every run and every attempt, and
the cycle metrics show the effect of the fixes. But the two defects with the worst consequences for a user
were found qualitatively: DEF-07 by trying something "wrong" on purpose, DEF-08 by a person looking at a page
that was technically correct. The quantitative lead was right for this product; without the qualitative part,
the report would have said "100 % passed" about a page that told users a failed test was fast.

**Tools.**
- *Postman + Newman vs the backend's MockMvc tests.* MockMvc runs inside the service: fast, precise, but without
  Caddy, TLS, the real session cookie and CSRF. Newman runs against the deployed stack as a browser would; it
  is slower and needs a running stack, so it is the system-level check, not the unit one. Both are needed; the
  collection is also readable by non-developers in Postman.
- *Playwright-assisted manual testing vs fully manual.* The helper made the 28 cases repeatable for the retest
  (same steps, same screenshots in both cycles: that is how DEF-10 was seen) and recorded timings no person
  could (QUEUED → RUNNING in 2.3 s). The judgement stayed manual. Fully automating the verdicts would turn the
  cases into a second e2e suite and lose exactly that comparison by eye.
- *GitHub Issues vs Jira / TestRail.* For one developer, issues next to the code and commits are enough; a test
  management tool would add a second place for the same information. With a team, test runs and their history
  would be worth a tool such as TestRail.

## 8. Conclusions and recommendations

**Conclusions.**
1. The platform meets its quantitative goals: correct cluster percentiles (KPI-2 ≤ 3.2 %), complete records
   (KPI-5 100 %), host allow-list and limits that hold (KPI-6), all P1 cases passing, Newman 100 %.
2. Merging t-digests is necessary, not a detail: averaging percentiles would misreport p95 by up to 23 % under
   uneven load, the normal case in distributed tests.
3. Release-ready for Sprints 2/3, with one accepted risk: a script can still load any host (DEF-07). It must be
   closed before a public deployment.
4. The retest cycle paid for itself: it reopened DEF-01, whose first fix had passed its unit tests.

**Recommendations for the product** (from the defects, the exploratory session and the heuristic evaluation):

| ID | Recommendation | From | Priority |
|---|---|---|---|
| R-1 | Close DEF-07 with egress control on the k6 network (a proxy with the allow-list), and extend KPI-6 to scripts that call other hosts | DEF-07, R4 | before public deployment |
| R-2 | On a failed run, show the last lines of k6's error output (which line of the script, what error) | HE-03, I-1 | done in Sprint 5 (T-15, TC-47) |
| R-3 | Failure reasons and API validation messages in plain words ("Docker did not answer, the run can be started again" instead of a Java class name; no raw "size must be between 0 and 200") | HE-02, O-1 | done in Sprint 5 (T-15, TC-47) |
| R-4 | Readable worker names (`LTP_WORKER_NAME`, default the host name) instead of container ids | HE-07 | Sprint 4 |
| R-5 | A label for every audit action, and a link to help and the API docs in the UI | HE-14, HE-15 | Sprint 4 (labels done after the Sprint 3 exit demo; the help link is cut) |

**Recommendations for the testing process:**

| ID | Recommendation | Why |
|---|---|---|
| R-6 | Run a short KPI-2 (uneven load, 2 workers, 3 runs) nightly in CI | it is the only end-to-end check of the merge on real k6 output; a regression would not show in unit tests |
| R-7 | After any change to the worker's Docker access, a soak test of 50+ runs | DEF-01's first fix passed its unit tests and failed on the real stack |
| R-8 | Test data with long values in every e2e page (and visual snapshots) | DEF-10 depended on data; the e2e check found it on three more pages once it looked |
| R-9 | ES-02 after US-21 (try to get round target verification); 3–5 evaluators for the heuristic evaluation | the qualitative methods found the most serious defects but were run once, by one evaluator |
| R-10 | Firefox and WebKit in the e2e matrix | only Chromium is tested today |

## 9. Limits of this work

- **Who tested.** The cases, the exploratory session and the heuristic evaluation were carried out by an AI
  assistant (Claude) on the author's request, with a Playwright helper driving the browser; the author
  spot-checked the evidence. A human tester would see more in the exploratory session; one evaluator
  finds fewer usability problems than the 3–5 Nielsen recommends, and no real users were asked.
- **One machine.** All stacks ran on one laptop; KPI-2 measures accuracy, not capacity. Response times of
  the Demo Target vary with the laptop's load, which does not affect the comparison (the exact and the
  platform value come from the same requests).
- **Short KPI subset.** KPI-1, 3 and 4 wait for their features (Sprint 6).
- **The in-app browser** of the authoring tool refused the stack's self-signed certificate, so the cases were
  driven through Playwright's Chromium, which was told to accept it. The certificate itself was not changed.
