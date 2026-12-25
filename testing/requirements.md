# Requirements breakdown

What there is to test, broken down from epics to stories to testable items (acceptance criteria and rules).
The source is the requirements of the project (business analysis: 10 epics, 26 user stories, 9 NFRs). Those
documents are kept outside the repository, so the parts that testing needs are summarised here.

Every testable item has an ID (`US-03.2`), a risk and a priority from [strategy.md §5](strategy.md#5-risk-analysis-and-priorities).
[traceability.csv](traceability.csv) maps each item to the tests that cover it, at every level: backend,
web unit, e2e, Postman, manual, experiment.

## Epics → stories → items

| Epic | Story | Status (Sprint 2/3) | Testable items | Priority |
|---|---|---|---|---|
| E1 Scenario management | US-01 Create a scenario from a k6 script | done | US-01.1 saved as v1 and listed · .2 empty name/script refused · .3 unique names ignoring case · .4 script ≤ 1 MB · .5 viewer refused | P1–P3 |
| | US-02 Immutable versions | done | US-02.1 changed script → v2, v1 unchanged · .2 identical script → no version · .3 no update/delete; stale save refused | P1–P2 |
| E2 Run orchestration | US-03 Configure and start a run | done | US-03.1 QUEUED → RUNNING, in the list · .2 too many workers refused · .3 host not allowed refused · .4 over a limit refused | P1–P2 |
| | US-04 Cancel a run | done | US-04.1 CANCELLED, containers stopped within 10 s | P1 |
| | US-05 Even split over the workers | done | US-05.1 400 VUs on 4 → 100 each (±1) · .2 fewer VUs than workers refused | P1–P2 |
| | US-26 Multi-region | Won't | — | — |
| E3 Workers | US-06 Register workers, see status | done | US-06.1 ONLINE within 10 s, heartbeat · .2 wrong token 401 · .3 restart reuses the record | P1–P3 |
| | US-07 Reassign a lost worker's work | done | US-07.1 LOST after 15 s, segment reissued · .2 none free → FAILED with reason | P1–P2 |
| | US-08 k6 in containers with limits | done | US-08.1 CPU/RAM limits, removed after the run · .2 too-small workers not booked | P1–P2 |
| E4 Aggregation | US-09 Live metrics (SSE) | **not yet** (the UI polls) | — | — |
| | US-10 Correct percentiles | done | US-10.1 p95/p99 within 5 % (merged t-digests) · .2 warm-up and tail left out | P1 |
| E5 Baseline and verdict | US-11 Mark run as baseline | done (Sprint 3) | US-11.1 a COMPLETED run becomes the only active baseline, the previous one stays in history · .2 only COMPLETED runs with complete results, refusals 409, setting again changes nothing · .3 developers and admins (also by token), viewers read masked · .4 flag in the run DTO, live, p95 line, version warning · .5 V13 rules and audit | P1–P2 |
| | US-12 Threshold rules | done (Sprint 4) | US-12.1 a valid rule is saved and attached to the scenario · .2 invalid values refused with a message per field (BVA 0 / 1000 % / 100 pp / 1 000 000), the error rate in points only, one rule per metric and direction · .3 the first baseline brings p95 and error-rate rules when there are none (D-1) · .4 the last rule of a scenario with a baseline stays · .5 developers and admins (also by token), viewers read masked · .6 V14 rules and audit | P1–P2 |
| | US-13 Automatic verdict | done (Sprint 4) | US-13.1 a run that ends gets a stored verdict within 5 s of the last worker report (KPI-4), PASS or FAIL, each rule with baseline value, actual value, limit and status · .2 not compared, fail closed: FAILED/CANCELLED → ERROR, no baseline → NO_BASELINE with how to set one, no requests or a missing value → ERROR; runs that ended before V15 get none · .3 computed once (D-2): later rule, baseline or summary changes do not change it, the rule as checked is kept · .4 in the run DTO, the run list and the run page, live through the stream; every role sees the same verdict; table/cards at every width · .5 V15 insert-only, set-once `runs.verdict`, status agrees with the limit, grants, demo rows | P1–P2 |
| | US-14 Confirmation before FAIL | done (Sprint 4) | US-14.1 a rule with confirmation on 2 runs: the first violating run is WARN, only the second consecutive violation is FAIL; the gate says WARN "not confirmed yet" with the count · .2 what counts: only runs compared with the same baseline under the same rule; runs that were not compared are skipped; a kept run, a new baseline or a change of what the rule checks starts the count again, a change of only the confirmation does not (decisions of 13 Dec) · .3 `confirmRuns` 1–5 on the rule (0 and 6 refused, BVA), left out = 1 for a new rule and unchanged for a changed one; the rules editor and list show it in words; each rule result shows "broken on k of N runs in a row" at 360/768/1280 px and in both themes · .4 the database keeps each result's count consistent with its status, and the verdict with its results (V16) | P1–P2 |
| E6 CI quality gate | US-15 Start a run from CI | done (Sprint 4) | US-15.1 with a valid token, `POST /api/v1/runs` with scenario and target → 202, a run id and `Location`, no CSRF header or session · .2 the run is `source: API` in the run, the list and the `run.started` audit entry (TOKEN, prefix); web app runs stay `UI` · .3 a revoked token starts nothing (401); the pipeline cancels its run with the same token; no `Idempotency-Key` (each call starts a run, documented) | P1–P2 |
| | US-16 Quality gate for the pipeline, with T-07 (`scripts/ltp-gate.sh`) and T-17 (the gate in our own pipeline) | done (Sprint 4) | US-16.1 with an API token, `GET /api/v1/runs/{id}/gate` → 200: `PENDING` while the run is active, then the verdict with only the broken rules (baseline, actual, limit, diffPct) and the run page's URL on the called address · .2 the gate follows the stored verdict: PENDING → PASS / FAIL / NO_BASELINE / ERROR, never changes afterwards (D-2); a run from before verdicts is ERROR; an unknown run 404 · .3 every role reads the same gate, which holds no login or target URL (RT-2) · T-07.1 the script's exit codes: PASS 0, WARN 0 with a warning, FAIL / ERROR / timeout 1, NO_BASELINE by `--on-no-baseline`, wrong arguments or a refused call 2 · T-17.1 every push to `main` runs an A/A gate on the test stack: a baseline run, then the same load must PASS | P1–P2 |
| | US-17 OpenAPI | partly (the OpenAPI document exists and is checked by Postman folder 1) | — | — |
| E7 History and comparison | US-18 Run history with filters | done (Sprint 5) | US-18.1 a scenario with ≥ 20 runs filtered by verdict FAIL lists only its failed runs, newest first, within 1 s (also with 1 000 runs) · .2 status, verdict, `from` (included) and `to` (not included) combine; runs of every version; an unknown scenario is an empty page · .3 wrong values are 400 naming the parameter; in the web app days in the wrong order are named at the field · .4 viewers see the same runs with logins masked · .5 the same list on the scenario page and the runs page, filters in the address, pages, an empty state per filter, 360/768/1280 px · .6 new, changed and ended runs and their verdicts appear without a reload · .7 V17 indexes | P1–P2 |
| | US-19 Compare two runs | done (Sprint 5) | US-19.1 two completed runs of one scenario: both values and the difference in % for p95, p99, error rate and RPS · .2 better, worse or about the same (from 5 %, for the error rate from 0.1 points; BVA), zero and missing values · .3 warnings for runs that are hard to compare (not completed, many failed requests, other version, load, duration, workers, target, warm-up, limits) · .4 refused with the reason: two scenarios or the same run twice (400), unknown (404), still going or without results (409) · .5 viewers see the same numbers, logins and targets masked · .6 from two ticked runs or the baseline link, swap, p95 of both over time, 360/768/1280 px in both themes | P1–P2 |
| | US-20 p95 trend | done (Sprint 5) | US-20.1 a scenario with ≥ 5 runs: the p95 of each run, oldest first, with the baseline marked · .2 every ended run with results of every version, cancelled and failed ones marked as partial · .3 another load, duration, number of workers or target than the baseline is named · .4 `last` 1 to 100 (BVA), the baseline stays when its run is older, unknown scenario 404, no runs empty · .5 the same answer for every role, without logins and URLs · .6 shape besides colour, the values as a list, 360/768/1280 px in both themes · .7 a run that ends appears without a reload | P1–P2 |
| E8 Misuse protection | US-21 Target ownership | done (Sprint 3) | US-21.1 file or DNS token verifies, runs allowed · .2 never added, wrong token, other sub-domain refused (exact host) · .3 reason per method, no redirects, size and time limits · .4 rights (creator or admin) · .5 never expires, delete keeps runs · .6 V11 rules and audit; refusal itself: US-03.3 | P1–P2 |
| | T-06 Egress control (closes DEF-07) | done (Sprint 3) | T-06.1 a request to another host aborts the run with the reason, other workers stopped, audited · .2 the verified host on any port/scheme passes; sub-domain, its IP or a redirect to another host count as other hosts · .3 known gap: a request `name` tag or the `hosts` option hides the host (URL-only check, accepted; ES-02) · .4 k6 runs only the pinned binary: a script importing a `k6/x/…` extension stops with "unknown modules", no download (DEF-12, ES-02) | P1–P2 |
| | US-22 Max RPS and duration | done | US-22.1 2 000 RPS refused naming the limit · .2 duration over the limit or 0 refused · .3 admin only, ranges · .4 later starts only | P1–P2 |
| E9 Access | US-23 Sign-in and roles | done | US-23.1 viewer cannot start (403) · .2 sign-in, same message · .3 decision table of roles · .4 password and login rules · .5 sign-out, deep link | P1–P2 |
| | T-18 Scenario authors masked for viewers (closes DEF-11) | done (Sprint 3) | T-18.1 a viewer sees the author of every scenario and version as `d***` in the list, the details, the version list and one version; developers and admins see the full login | P1 |
| | US-24 API tokens for CI | done (Sprint 3) | US-24.1 create, use, revoke → 401 · .2 shown once, hash and prefix only, never logged · .3 DEVELOPER rights at most, no CSRF · .4 malformed, unknown, revoked, expired 401 without session fallback; demotion to VIEWER revokes · .5 own tokens only, viewers none, name and expiry rules · .6 V12 rules, TOKEN audit | P1–P2 |
| E10 Adaptive UI | US-25 360/768/1280 px | done for all pages so far | US-25.1 no horizontal scrolling, actions reachable | P3 |
| NFRs | NFR-03 accuracy · NFR-04 worker loss · NFR-05 security · NFR-06 misuse · NFR-08 adaptivity | checkable on one machine | one item each | P1–P3 |
| | NFR-01/02 throughput, NFR-07 SUS, NFR-09 deploy time | need several hosts or real users; NFR-09 is checked by the CI/CD criterion | — | — |

## Totals

| | Count |
|---|---|
| Stories implemented and in scope | 23 of 26 (US-01–08, 10, 11, 12, 13, 14, 15, 16, 18, 19, 20, 21, 22, 23, 24, 25), plus the technical items T-06, T-07, T-17 and T-18 |
| Testable items (stories, technical items, NFRs, audit) | 105 |
| Items with at least one automated test | 105 (100 %) |
| Items also covered by a manual case | 92 (88 %). The other 13 are checked better by machine: script size, worker tokens, container limits, password lengths, percentile accuracy, the egress gaps, the pinned k6 binary, the A/A gate in CI, the run history indexes and the database rules of the verdict tables and of their confirmation |
| Items whose tests all pass in cycle 2 | 39 of 40; NFR-06 only partly met (DEF-07, deferred). The backend part is confirmed by `mvn verify` ([cycle-2.md](execution/cycle-2.md#exit-criteria)) |
| Items only partly met | 1: NFR-06, because of DEF-07 (deferred, [strategy.md §5](strategy.md#5-risk-analysis-and-priorities)) |

## Not implemented yet
US-09, US-17 and US-26 are planned for Sprints 3–5 (US-26 is *Won't*). They are not tested
because there is nothing to run. Where the platform has a stand-in, the stand-in is tested: polling
instead of SSE (US-09); the host allow-list that stood in for US-21 was replaced by target verification in Sprint 3. When a story is
delivered, its items are added here and to the traceability matrix, and they get cases in the next cycle.
