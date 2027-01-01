# Testing of LTP

Everything about how LTP is tested: strategy, requirements breakdown, test design, manual cases, API tests,
exploratory and heuristic evaluation, three execution cycles with defects and retests, KPI experiments,
metrics with a dashboard, and the technical report. The automated suites live with the code (`*/src/test`,
`web/src/**/*.test.tsx`, `web/e2e`) and run in CI ([cicd/README.md](../cicd/README.md)).

**Focus: combined, led by quantitative testing.** LTP is a measuring instrument, so the main question is
whether its numbers are right and its limits hold. That is measured: automated suites, metrics per cycle,
KPI experiments. Qualitative methods (an exploratory session, a heuristic evaluation) cover what numbers do
not show: whether a result is understood correctly. Why: [strategy.md §1](strategy.md#1-focus).

**Start here:** [report.md](report.md) (the technical report, 10 minutes) → [metrics/dashboard.md](metrics/dashboard.md)
(all numbers and charts) → the [criteria table](#criteria) (where each requirement of the criterion is met).

## Contents

| Document | What it holds |
|---|---|
| [report.md](report.md) | **Technical report**: system, strategy, work done, metrics, comparison of methods, conclusions, recommendations |
| [strategy.md](strategy.md) | Test strategy: focus, scope (and what is not tested, why), goals, **risk analysis** R1–R12 with priorities, entry/exit criteria, levels, tools, environments, cycles, roles |
| [requirements.md](requirements.md) | Requirements breakdown: 40 testable items (features, user flows, components, NFRs) with priority and the tests that cover them |
| [traceability.csv](traceability.csv) | The same as a matrix: requirement → manual cases, Postman folders, backend / web / e2e test classes, experiments |
| [test-design.md](test-design.md) | Design techniques: equivalence partitioning, boundary values, decision tables, state transitions (diagram), cause–effect, error guessing; what each found or saved |
| [manual/test-cases.md](manual/test-cases.md) | **48 manual test cases** with priority, suite (Smoke / Regression), preconditions, steps, expected results |
| [api/](api/README.md) | **Postman collection** run with Newman: 298 requests, 992 assertions; configuration and purpose |
| [exploratory/](exploratory/) | Exploratory sessions [ES-01](exploratory/session-01.md) (starting runs), [ES-02](exploratory/session-02.md) (getting round the target check) and [ES-03](exploratory/session-03.md) (restarts): charter, timeline, probes, findings |
| [heuristic-evaluation.md](heuristic-evaluation.md) | Heuristic evaluation of the UI against Nielsen's 10 heuristics, with screenshots and severity |
| [execution/cycle-1.md](execution/cycle-1.md), [cycle-2.md](execution/cycle-2.md), [cycle-3.md](execution/cycle-3.md) | **Execution reports**: environment, verdict per case, defects, retest, artifacts |
| [execution/defects.md](execution/defects.md) | Defects DEF-01…18: steps, expected / actual, root cause, fix, retest; GitHub issue texts. What stays open: [KNOWN_ISSUES.md](../KNOWN_ISSUES.md) |
| [experiments/](experiments/README.md) | KPI experiments KPI-1 (regression detection), KPI-2 (percentile accuracy), KPI-3 (scaling, loss of a worker), KPI-4 (verdict latency), KPI-5 (complete run records), KPI-6 (misuse); NFR-02, NFR-04, NFR-09 and the comparison by hand (T-10) |
| [metrics/](metrics/README.md) | `collect.py` computes every metric and draws the charts; [dashboard.md](metrics/dashboard.md) |

## Workflow

```mermaid
flowchart LR
    req["Requirements<br/>breakdown"] --> risk["Risk analysis<br/>R1–R12 → P1–P4"]
    risk --> design["Test design<br/>EP, BVA, decision tables,<br/>state transitions"]
    design --> cases["Manual cases,<br/>Postman collection,<br/>automated suites"]
    cases --> c1["Cycle 1<br/>P1 first"]
    explore["Exploratory session,<br/>heuristic evaluation"] --> c1
    c1 --> defects["Defects<br/>(GitHub Issues)"] --> fix["Fix + unit test"]
    fix --> c2["Cycle 2<br/>retest + regression,<br/>KPI experiments"]
    c2 --> metrics["Metrics, dashboard,<br/>report"]
    c2 -. "retest failed" .-> defects
```

1. **Analyse:** break the requirements into testable items ([requirements.md](requirements.md)), score the risks
   ([strategy.md §5](strategy.md#5-risk-analysis-and-priorities)); the score sets each test's priority.
2. **Design:** derive the cases with the techniques of [test-design.md](test-design.md); trace each to a requirement.
3. **Execute cycle 1** on the QA stack, P1 cases first; Newman; one exploratory session; heuristic evaluation.
4. **Report defects** in [defects.md](execution/defects.md) and as GitHub issues (label `defect` + severity).
   Life cycle: Open → Fixed (with a unit test) → Retested → Closed; a failed retest reopens it.
5. **Execute cycle 2** on the fixed build: every defect retested, full regression, Newman, KPI experiments.
   This cycle reopened DEF-01: its first fix failed the retest ([defects.md](execution/defects.md#def-01)).
6. **Measure and report:** `collect.py` → [dashboard](metrics/dashboard.md); [report.md](report.md).

CI runs the automated part on every change: backend, web unit and e2e on every pull request; on `main` also
the Postman collection against the deployed test stack, and a job that builds the dashboard from that run's
reports (artifact `test-metrics`).

## Environment

| Item | Value |
|---|---|
| Machine | Windows 11 Pro, Docker Desktop (Docker Engine 29.x, WSL 2), Git Bash |
| QA stack | Compose project `ltp-qa`, built from the checkout: test override (database in memory) + [docker-compose.qa.yml](docker-compose.qa.yml) (own port, network and volume; k6 output kept for KPI-2). HTTPS on https://localhost:18543, self-signed certificate, **4 workers** (1 CPU, 512 MB for k6 each). The Demo Target is made a verified target when the stack starts (US-21; `sh testing/qa-env.sh verify` repeats it) |
| Versions | as recorded in each cycle report and in `experiments/results/environment-*.json` (commit, workers, limits, k6 image) |
| Tools | Postman collection v2.1 + Newman 6.2.3; Playwright (Chromium) for evidence capture; Python 3.11+ with numpy / matplotlib; GitHub Issues; GitHub Actions |
| Secrets | random per QA stack, in `testing/.qa.env` (gitignored, never committed); `sh testing/qa-env.sh password` prints the admin password |

## Reproduce

Prerequisites: Docker with Compose 5.6 or newer, Node 24, Python 3.11+, Git Bash (on Windows) or any POSIX shell.

```sh
# 1. QA stack (builds the images from this checkout; about 5 minutes the first time)
sh testing/qa-env.sh up

# 2. Manual cases: follow manual/test-cases.md in a browser at https://localhost:18543.
#    Assisted capture of the evidence (screenshots + observations, no verdicts); needs sh, curl and jq.
#    Without case ids it runs all 48; TC-44 to TC-47 need the demo data, so they run last, on a new stack (step 7, step 1).
cd web && npm ci && npx playwright install chromium
node ../testing/manual/capture.mjs cycle-3 TC-01 TC-02          # … the cases in the order given
cd ..
sh testing/qa-env.sh compose exec -T postgres sh -c \
  'psql -q -v ON_ERROR_STOP=1 --single-transaction -U "$POSTGRES_USER" -d "$POSTGRES_DB"' < database/seed/demo-data.sql
cd web && node ../testing/manual/capture.mjs cycle-3 TC-44 TC-45 TC-46 TC-47 && cd ..

# 3. API tests (Postman collection with Newman)
cd testing/api && npm ci && npm test --silent -- --env-var "adminPassword=$(sh ../qa-env.sh password)" && cd ../..

# 4. KPI experiments (about 35 minutes)
pip install -r testing/metrics/requirements.txt
python testing/experiments/kpi.py all --reps 5

# 5. Automated suites (reports for the dashboard)
./mvnw verify
cd web && npx vitest run --reporter=default --reporter=junit --outputFile.junit=reports/unit-junit.xml && npm run e2e && cd ..

# 6. Metrics, charts and dashboard
python testing/metrics/collect.py

# 7. Remove the QA stack and its data
sh testing/qa-env.sh down
```

The QA stack never touches another stack: its own project name, network, volume and port.
Verdicts of the manual cases are recorded in `execution/cycle-N-results.csv` and `cycle-N.md`; the dashboard
reads them from there.

## Criteria

Criterion → where it is met → how to verify it. "Min" = minimum requirement, "Max" = maximum requirement.

### Minimum requirements

| Criterion | Where | How to verify |
|---|---|---|
| Structured workflow; focus (qualitative / quantitative / both) | [Workflow](#workflow); [strategy.md §1](strategy.md#1-focus): combined, quantitative-led, with reasons | Read; the cycle reports follow the workflow step by step |
| Scope, goals, objectives, entry/exit criteria, justified by complexity and risk | [strategy.md §3–§6](strategy.md#3-scope): out-of-scope table with reasons, goals G1–G8 with measures and targets, risk scores, entry/exit criteria | Each exit criterion is checked in [cycle-2.md](execution/cycle-2.md#exit-criteria) |
| Requirements analysis / feature breakdown as the basis | [requirements.md](requirements.md) (40 items), [traceability.csv](traceability.csv) | Every case and Postman folder names its requirement; coverage per requirement in the [dashboard](metrics/dashboard.md) |
| Manual test cases with preconditions, steps, expected results, priority | [manual/test-cases.md](manual/test-cases.md): 48 cases, P1–P4, Smoke / Regression | Read any case; the evidence of each execution is in `manual/evidence/cycle-N/` |
| Key testing metrics (pass rate, defect density, leakage, execution time, coverage) | [metrics/dashboard.md](metrics/dashboard.md), definitions in [metrics/README.md](metrics/README.md) | `python testing/metrics/collect.py` recomputes them from the CSV/XML files |
| Qualitative findings (usability, unclear flows) | [heuristic-evaluation.md](heuristic-evaluation.md), [exploratory/session-01.md](exploratory/session-01.md) | Screenshots linked from each finding |
| Execution report: defects, environment, retest, artifacts | [execution/cycle-1.md](execution/cycle-1.md), [cycle-2.md](execution/cycle-2.md), [defects.md](execution/defects.md) | Each verdict links to its screenshot; Newman reports in `execution/cycle-N/` |
| Professional tool, configuration and purpose | Postman + Newman ([api/README.md](api/README.md)); GitHub Issues for defects; GitHub Actions | `npm test` in `testing/api`; CI job 5 → "API tests · Postman/Newman"; repository → Issues → label `defect` |
| Git repository, meaningful history, reproduction docs | This repository; [Reproduce](#reproduce) | `git log -- testing/`; follow the steps above |
| Concise technical report | [report.md](report.md) | Read |

### Maximum requirements

| Criterion | Where | How to verify |
|---|---|---|
| Comprehensive strategy: functional, non-functional, usability, exploratory, regression; justified by risk | [strategy.md §7](strategy.md#7-test-levels-and-types) (levels × types), §5 (risks) | Every type has a place, a tool and a cycle |
| Advanced design techniques and their effect on coverage / redundancy | [test-design.md](test-design.md): EP, BVA, decision tables, state-transition diagram, cause–effect, error guessing; per technique the cases derived from it and what they found (e.g. the decision table gave 17 role checks instead of 24) | Defects by technique: chart in the [dashboard](metrics/dashboard.md) |
| Risk-based prioritisation with measurable impact | [strategy.md §5](strategy.md#5-risk-analysis-and-priorities): measured effect (P1 = 50 % of cases found 75 % of the case defects; the first 3 defects after 1.3 instead of 1.9 minutes) | Chart "Defects found over execution time" in the dashboard; data from `observations.json` |
| Quantitative: metrics collected, visualised, interpreted | [metrics/dashboard.md](metrics/dashboard.md) with 6 charts; interpretation in [report.md §6](report.md#6-results) | Read |
| Quantitative: metric collection automated | [metrics/collect.py](metrics/collect.py); CI job *Report · test metrics dashboard* | Run it; artifact `test-metrics` on a CI run |
| Quantitative: comparison of test cycles with conclusions | Dashboard "Cycle 1 → cycle 2"; [cycle-2.md](execution/cycle-2.md#comparison-with-cycle-1) | Same CSV columns in both cycles |
| Qualitative: exploratory session with charter, timeline, findings | [exploratory/session-01.md](exploratory/session-01.md) | Timeline table, probes in [session-01-probes.mjs](exploratory/session-01-probes.mjs), evidence folder |
| Qualitative: heuristic evaluation | [heuristic-evaluation.md](heuristic-evaluation.md) | Each issue: heuristic, severity 0–4, screenshot, outcome |
| Qualitative: UX evidence | screenshots in `exploratory/evidence/`, `manual/evidence/` | Linked from each finding |
| Automated checks (UI, API, static analysis) with good architecture | backend unit + integration (Testcontainers), web component tests, Playwright e2e at 3 widths with axe, Postman/Newman, lint/format/types in CI; [report.md §5](report.md#5-automated-checks) | `./mvnw verify`, `npm run test`, `npm run e2e`, `npm test` in `testing/api` |
| CI/CD runs the tests and produces logs, reports, artifacts | [.github/workflows/pipeline.yml](../.github/workflows/pipeline.yml), [cicd/README.md](../cicd/README.md) | Actions → CI/CD → a run: summary, artifacts `report-*`, `test-metrics` |
| Advanced visualisation, consolidated dashboard | [metrics/dashboard.md](metrics/dashboard.md), [metrics/charts/](metrics/charts/) | Read |
| Comparison of methods and tools; conclusions; recommendations | [report.md §7–§8](report.md#7-comparison-of-methods) | Read |
