# Test metrics and dashboard

[collect.py](collect.py) computes every test metric from files, draws the charts and writes the dashboard.
No number in the dashboard is typed by hand: change a verdict in a cycle CSV or add a defect, run the script,
and the dashboard follows.

| Output | What it is |
|---|---|
| [dashboard.md](dashboard.md) | The dashboard: tables and charts, with the targets of [strategy.md §4](../strategy.md#4-goals) |
| [metrics.json](metrics.json) | Every number of the dashboard, machine-readable |
| [charts/](charts/) | `cycles.png` (the cycles side by side), `kpi2.png`, `risk-order.png`, `defects-by-technique.png`, `automated-suites.png`, `coverage.png` |

## Run

```sh
pip install -r testing/metrics/requirements.txt     # matplotlib, numpy (pinned)
python testing/metrics/collect.py                   # reads the checkout, writes to testing/metrics/
```

The automated suites and coverage come from the reports the build leaves in the checkout
(`*/target/surefire-reports`, `*/target/site/jacoco`, `web/reports`). Run `./mvnw verify` and
`cd web && npx vitest run --reporter=junit --outputFile.junit=reports/unit-junit.xml && npm run e2e` first; a
suite without a report is left out of the dashboard, not counted as 0.

**In CI** the job *Report · test metrics dashboard* runs
`collect.py --reports ci-reports --out metrics-out` on the reports of the same pipeline run (backend, web
unit, e2e and, on `main`, the Newman run against the deployed stack). The dashboard text goes to the run
summary, the whole output to the artifact `test-metrics` ([cicd/README.md](../../cicd/README.md#artifacts)).

## Inputs and the metrics computed from them

| Input | Metric | Definition |
|---|---|---|
| `execution/cycle-N-results.csv` | Pass rate; first-attempt pass rate; pass rate per priority; new cases; regression pass rate | passed / cases; a case passed at the first attempt if `first_attempt` = PASS; a case is new if no earlier cycle has it; regression = passed / cases that an earlier cycle has too, which is what makes cycles with different numbers of cases comparable |
| `manual/evidence/cycle-N/observations.json` | Execution time per case; risk-based order effect | time of each case as recorded by `capture.mjs`; defects found over time, P1 first vs ID order |
| `execution/cycle-N/newman-junit.xml` | API assertions passed / failed per cycle | Newman JUnit report of that cycle |
| `execution/defects.csv` | Defects by severity, source, technique, status; open after each cycle; retest result | counted per column; "open after cycle N" = found in cycle N or before and not retested as passed by cycle N. `found_cycle` is `cycle-N`, or `after cycle-N` for a defect that a review or a session found before the next cycle started; any other value stops the script |
| `traceability.csv` | Requirement coverage | requirement items covered by an automated test (backend, web, e2e or Postman), by a manual case, by an experiment; per priority; items only partly covered are listed |
| `experiments/results/kpi2.csv` | KPI-2 accuracy | worst and mean error of the platform's p95/p99 against the exact value, per condition (load × workers); the same for the naive mean of the workers' percentiles; target: worst platform error ≤ 5 % |
| `experiments/results/kpi5.csv` | KPI-5 completeness | complete run records / all run records |
| `experiments/results/kpi6.csv` | KPI-6 misuse | accepted starts per group (hosts never added, added but not verified, the verified host, limits) |
| JUnit XML of the automated suites | Tests, failures, skipped, time per suite | sums over all report files of the suite |
| `jacoco.csv` | Backend line coverage | covered lines / lines per module and in total |

## Charts

Colours follow one palette (blue = the platform or the current cycle, orange = the comparison: the naive
method, the earlier cycle, ID order; aqua = a third cycle), grey grid, values written on the bars, so the
charts can be read in black and white as well. Each chart is a single measure on a single axis; targets are
dashed lines with a label.
