# CI/CD

LTP is built, tested, packaged and deployed by one GitHub Actions workflow:
[`.github/workflows/pipeline.yml`](../.github/workflows/pipeline.yml), with two small helper scripts in
[`.github/scripts/`](../.github/scripts). The repository is public, so every run, log and report is
visible on the repository's **Actions** tab.

| | |
|---|---|
| Tool | GitHub Actions, hosted runners `ubuntu-latest` |
| Workflow | One file, 12 jobs in 6 stages + notification |
| Runs on | Pull requests, pushes to `main`, release tags `v*`, manual start |
| Artifacts | Service jars, web build, test/lint/scan reports, 5 Docker images in GHCR, GitHub Release for tags |
| Deploys to | Test environment: the whole Docker Compose stack on the runner, checked by a smoke test. Production: a Google Cloud VM over SSH, checked from outside |
| Notifications | E-mail through Gmail with the result of every stage |

**Why GitHub Actions:** the code is already on GitHub. Actions needs no server of its own, is free for
public repositories, and comes with the pieces the pipeline needs: encrypted secrets, a package registry
for the images (GHCR, using the run's own `GITHUB_TOKEN`), a cache for dependencies and Docker layers,
environments that record deployments, and required status checks for pull requests.

## Pipeline

```mermaid
flowchart LR
    trigger(["pull request · push to main<br/>tag v* · manual"])
    subgraph s1["1 · Checks"]
        chk["web: Prettier format,<br/>oxlint, tsc"]
    end
    subgraph s2["2 · Build"]
        bb["backend: mvn package<br/>→ backend-jars"]
        bw["web: vite build<br/>→ web-dist"]
    end
    subgraph s3["3 · Tests and security"]
        tb["backend: unit + integration<br/>(Testcontainers), JaCoCo"]
        tw["web unit: Vitest"]
        te["web e2e: Playwright<br/>360/768/1280 px + axe,<br/>3 parts at once on web-dist"]
        sec["npm audit,<br/>Trivy on the jars"]
    end
    subgraph s4["4 · Package"]
        img["java-base → control, worker,<br/>demo-target, web → GHCR;<br/>Trivy image scan"]
    end
    subgraph s5["5 · Deploy"]
        dt["test: Compose stack on the runner,<br/>up --wait, smoke test,<br/>API tests (Newman),<br/>quality gate A/A, remove"]
        dp["production: Google Cloud VM<br/>over SSH, public check"]
    end
    subgraph s6["6 · Release"]
        rel["GitHub Release:<br/>jars, web zip, checksums"]
    end
    tm["Report: test metrics<br/>dashboard → test-metrics"]
    mail["Notify: e-mail<br/>(Gmail SMTP)"]

    trigger --> chk --> bb & bw
    bb --> tb & sec
    bw --> tw & te
    tb & tw & te & sec -->|"main, tags,<br/>manual only"| img --> dt
    dt -. "LTP_DEPLOY_ENABLED" .-> dp
    dt -- "tags v* only" --> rel
    tb & tw & te & dt -. "reports" .-> tm
    rel -.-> mail
```

Every arrow is a `needs:` dependency: a job starts only when every job before it succeeded. A formatting
error, a compile error, a failed test or a vulnerable dependency therefore stops the run before anything
is packaged or deployed. Pull requests stop after stage 3: they prove the change, but publish nothing.

### When it runs

| Event | Stages | Why |
|---|---|---|
| Pull request (any branch → any branch) | 1–3, e-mail only on failure | Proves a change before it is merged; required for merging into `main` ([Branch rules](#branch-rules)) |
| Push to `main` (in practice: a merged pull request) | 1–5 + e-mail | Every change on `main` becomes images and a tested deployment |
| Tag `v*` (e.g. `v1.0.0`) | 1–6 + e-mail | A release: images tagged `v1.0.0` and a GitHub Release with the build files |
| Manual (**Actions → CI/CD → Run workflow**) | 1–5 for any branch (option "deliver" off: 1–3) | Re-run or try a branch without pushing |

A newer push to the same pull request cancels the older run; runs on `main` always finish, so a deploy is
never cut off halfway.

### Stages: what is automated and why

| Stage · job | What it does | Why | Fails when |
|---|---|---|---|
| **1 · Checks · web** | `prettier --check`, `oxlint --deny-warnings`, `tsc -b` | Style and obvious mistakes are found in seconds, before the long jobs start; reviews do not discuss formatting | A file is not formatted, any lint warning or error, a type error |
| **1 · Checks · API docs** | Redocly lint of `api-docs/reference/openapi.yaml`; regenerates the Markdown reference, the JSON Schemas and the web app's API types and fails on any difference | The documented API is valid and the generated docs and types match the committed contract ([api-docs strategy](../api-docs/guides/documentation-strategy.md#how-the-reference-stays-true)) | A lint rule fails, or `reference/`, `schemas/` or `schema.d.ts` was not regenerated |
| **2 · Build · backend** | `mvn package -DskipTests` for all modules; uploads the three service jars | Compile errors in any module stop the run early; the jars are the backend's build output | Compilation or packaging fails |
| **2 · Build · web** | `npm run build` (tsc + Vite); uploads `dist/` | The production UI bundle, as it goes into the web image | Build fails |
| **3 · Tests · backend** | `mvn verify`: unit tests and integration tests against real PostgreSQL and k6 (Testcontainers); JaCoCo coverage with a gate of 70 % of lines per module | The main safety net: the API, the database migrations, the worker protocol and the metrics maths | Any test fails, or a module's tests cover less than 70 % of its lines |
| **3 · Tests · web unit** | Vitest: components and pages in jsdom | UI logic and forms | Any test fails |
| **3 · Tests · web e2e** | Playwright in Chromium at 360, 768 and 1280 px, with axe accessibility checks (NFR-08), against the built UI of stage 2 (`vite preview` of `web-dist`). The suite (about 1 600 tests) runs in 3 parts at once (`test-e2e-part`, `--shard`); `test-e2e` merges their reports into one HTML report and one JUnit file | The UI must work on phone, tablet and desktop widths, as it is deployed. One runner for the whole suite went over the 20-minute job limit (Sprint 4); with the built UI and 3 parts each part should take about 4 min | Any test or accessibility check fails in any part |
| **3 · Security · dependencies** | `npm audit` on the web dependencies; Trivy on the Java libraries inside the built jars | Known vulnerabilities in third-party code are found before release | A high or critical vulnerability (Trivy: one with a fix available) |
| **4 · Package · Docker images** | Builds and pushes `java-base`, then `control`, `worker`, `demo-target` (on that base) and `web` to GHCR; Trivy scans the pushed images | Images are the deployable artifact; every commit on `main` gets its own immutable tag | A build fails, a push fails, or an image has a critical vulnerability with a fix |
| **5 · Deploy · test environment** | Starts the whole stack from the pushed images on the runner (`docker-compose.yml` + `docker-compose.test.yml` + `docker-compose.registry.yml`, which removes the build sections so nothing is built; 4 workers), waits until all containers are healthy, runs the smoke test, then the Postman collection with Newman ([testing/api](../testing/api/README.md)), then the quality gate as a team's pipeline uses it (T-17: [`gate-aa.sh`](../.github/scripts/gate-aa.sh) runs [`scripts/ltp-gate.sh`](../scripts/ltp-gate.sh) twice with an API token: a baseline run, then the same load, which must PASS; ≈ 3 min), prints logs on failure, removes everything | Proves the images work together: database migrations, sign-in, worker registration and a real 10-second load test; the API tests check every endpoint group, the validation rules, roles and the run life cycle on the deployed stack; the A/A gate shows US-16 working end to end on every push to `main` | A container does not become healthy within 5 min, a smoke check fails, an API test fails, or the A/A gate is not PASS |
| **5 · Deploy · production** | Over SSH on the production VM (Google Cloud): checks out the commit, pulls the images, `up --wait`, prunes old LTP images; then checks the public address from the runner (`public-check.sh`) | The real server, same images as the test environment; the check shows it is reachable from outside | Runs only when switched on (see [Environments](#environments)); fails when a container is not healthy or a public check fails |
| **6 · Release** | For tags `v*`: GitHub Release with the three jars, the web build as a zip and SHA-256 checksums | A versioned, downloadable release next to the `v*` images | Release creation fails |
| **Report · test metrics** | Downloads the test reports of this run and builds the test dashboard: `testing/metrics/collect.py` reads them together with the manual cycles, defects and KPI results in `testing/` ([testing/metrics](../testing/metrics/README.md)) | Test results of every run in one place, measured the same way each time | The collector fails (it runs also when tests failed, to show them) |
| **Notify · e-mail** | Sends the result of every stage by e-mail | The team learns about a broken `main` without watching the Actions tab | Never fails the pipeline; a sending problem shows as a warning |

### Reports in each run

The **Summary** page of a run collects the reports the scripts write
([`ci_summary.py`](../.github/scripts/ci_summary.py)):

| Report | Shows |
|---|---|
| Format check · Prettier | ✅ or the list of unformatted files |
| Lint · oxlint | Files and rules checked, errors, warnings, and each finding with file, line and rule |
| Backend tests · JUnit, Web unit tests · Vitest, Web e2e tests · Playwright | Number of tests, passed, failed, skipped, time; failed tests by name with their message; per-suite table |
| Backend coverage · JaCoCo | Line and branch coverage per module and in total; ✅ or ❌ per module against the 70 % gate |
| Dependency audit · npm audit, Dependency scan · Trivy, Image scan · Trivy | Findings per severity; each finding with package, installed and fixed version |
| Docker images | Every pushed image with tag and digest |
| Test environment | Containers with image and status, smoke test results |
| API tests · Postman/Newman | Requests and assertions passed and failed, failed assertions by name |
| Test metrics | The test dashboard: automated suites, manual cycles, defects, KPI results (charts in the artifact) |

Failed tests, lint findings and unformatted files also appear as **annotations** on the run page and on
the changed lines of a pull request. Each log step has a plain name ("Run all tests and the coverage gate (mvn verify)",
"Start the stack and wait until every container is healthy"), and Maven runs with
`--no-transfer-progress`, so the logs show the build, not download progress.

## Artifacts

| Artifact | Contents | Made by | Where | Kept |
|---|---|---|---|---|
| `backend-jars` | `control-service.jar`, `worker-service.jar`, `demo-target.jar` | 2 · Build · backend | Run page → Artifacts | 30 days |
| `web-dist` | Built UI (HTML, JS, CSS) | 2 · Build · web | Run page → Artifacts | 30 days |
| `report-*` | Surefire XML, JaCoCo HTML, Vitest and Playwright JUnit XML, Playwright HTML report, lint and format output, npm audit and Trivy JSON; `report-api-tests`: smoke test output, Newman JUnit XML | Stages 1, 3, 4, 5 | Run page → Artifacts | 14 days |
| `test-metrics` | `dashboard.md`, `metrics.json`, the charts (PNG) | Report · test metrics | Run page → Artifacts | 30 days |
| Docker images | `ghcr.io/<owner>/ltp/{java-base,control,worker,demo-target,web}:sha-<commit>`, plus `:v1.2.3` for release tags. Never `latest` | 4 · Package | Repository → Packages | Until deleted |
| GitHub Release | Jars, `ltp-web-<tag>.zip`, `SHA256SUMS`, generated release notes | 6 · Release | Repository → Releases | Permanent |

Nothing is uploaded by hand: every artifact above is produced by the pipeline from the commit it names.

## Environments

| Environment | Where | Started by | Configuration | Data |
|---|---|---|---|---|
| **Development** | Developer's machine | `docker compose -f deploy/docker-compose.yml -f deploy/docker-compose.dev.yml --profile demo up -d --build` | Images built locally; debugger ports, database port on localhost, readable logs | Docker volume, kept |
| **Test** | GitHub runner, one per pipeline run | Job "5 · Deploy · test environment" | Images from GHCR (`sha-<commit>`); `docker-compose.test.yml`: own project, database in memory, smoke test; `docker-compose.registry.yml`: registry images only; new random passwords each run | In memory, removed after the run |
| **Production** | Google Cloud VM (free trial; Azure works the same) | Job "5 · Deploy · production", after the test deploy succeeded | Same images; `docker-compose.prod.yml`: pulled images only, secrets from files on the VM, log rotation | Docker volume on the VM |

The test and production jobs use GitHub **Environments** (`test`, `production`), so every deployment is
listed under the repository's **Deployments**. The Compose override files are described in
[Containerization → Environments](../containerization/environments.md).

**Production runs only when switched on** (it is, since December 2026). The runbook [deploy/server/README.md](../deploy/server/README.md)
creates the VM ([`deploy/gcp/create-vm.sh`](../deploy/gcp/README.md) on Google Cloud, the host in use, or
[`deploy/azure/create-vm.sh`](../deploy/azure/README.md); cloud-init installs Docker and clones the
repository), prepares it (`setup-server.sh`: random secrets in
`~/ltp/deploy/secrets/`, settings in `deploy/.env`) and lists the GitHub settings that switch the job on:
the secrets `DEPLOY_HOST`, `DEPLOY_USER`, `DEPLOY_SSH_KEY` and the repository variables
`LTP_DEPLOY_ENABLED=true` and `LTP_PUBLIC_URL`. After each deploy the job runs
[`public-check.sh`](../deploy/smoke/public-check.sh) against `LTP_PUBLIC_URL` from the GitHub runner, so
the run proves the site works from the internet. While it is switched off, the job is shown as skipped.

## Caching

| What | How | Effect |
|---|---|---|
| npm packages | `actions/setup-node` with `cache: npm` (key: `web/package-lock.json`) | `npm ci` installs from the cache |
| Maven dependencies | `actions/setup-java` with `cache: maven` (key: all `pom.xml`) | No downloads from Maven Central after the first run |
| Docker layers | `cache-from/cache-to: type=gha` per image | Unchanged layers (base image, libraries) are not rebuilt; a code change rebuilds about 1 MB ([Containerization → Metrics](../containerization/metrics.md#build-time)) |
| Inside the Dockerfiles | BuildKit cache mounts for `~/.m2` and `~/.npm` | Dependencies are not downloaded again when only sources change |

## Errors and deploy safety

- **A failure stops the run.** Every stage `needs` the one before it. Scripts run in `bash -eo pipefail`, so
  a failing command fails its step even when its output is piped into a report file.
- **No deploy after a failed build.** The images job needs all tests and the security scan; the deploy
  job needs the images job. A red stage leaves packaging and deploying "skipped".
- **The deployment is checked.** `docker compose up --wait` waits until every container passes its health
  check (5 minutes at most), then the smoke test checks the stack from the outside: HTTPS, sign-in, API,
  worker registration, and a real load test that must finish `COMPLETED`.
- **Failures explain themselves.** When the deploy fails, the job prints the status of every container
  and the last 200 log lines of each before the environment is removed.
- **Nothing is left behind.** The test environment is removed with its data at the end of the job, also
  after a failure.
- The production job runs only after the test deployment of the same images succeeded, and uses
  `up --wait` as well.

## Security

| Secret | Stored in | Used by |
|---|---|---|
| `GITHUB_TOKEN` | Created by GitHub for each run; never stored | Pushing and pulling images in GHCR, creating releases |
| `MAIL_USERNAME`, `MAIL_APP_PASSWORD`, `MAIL_TO` | GitHub → Settings → Secrets and variables → Actions | E-mail notification |
| `DEPLOY_HOST`, `DEPLOY_USER`, `DEPLOY_SSH_KEY` | GitHub Secrets (environment `production`) | Production deploy (when switched on) |
| `LTP_DEPLOY_ENABLED`, `LTP_PUBLIC_URL` (not secret) | GitHub repository variables | Switch the production job on; address of the public check |
| Database passwords, worker token, admin password of the test environment | Generated with `openssl rand` inside the job; never printed; deleted with the runner | Test environment |
| Production passwords | Files in `deploy/secrets/` and `deploy/.env` on the VM only | Production stack |

- No password, token or key is in the code, in the workflow file or in an image; `deploy/.env` and
  `deploy/secrets/*` are ignored by Git and by Docker builds.
- Each job gets only the permissions it needs: `contents: read` by default, `packages: write` only for the
  images job, `contents: write` only for the release job.
- **Static security analysis:** `npm audit` (web dependencies), Trivy on the Java libraries in the jars,
  Trivy on every pushed image. Results are in the run summary and in the `report-security` and
  `report-image-scan` artifacts.

## Notifications

After each run on `main`, each tag and each manual run, and after every failed pull request run, the
pipeline sends an e-mail like this one ([`notify_email.py`](../.github/scripts/notify_email.py)):

```text
Subject: [orchestration-platform] ✅ Pipeline success on main (a1b2c3d)

Pipeline: CI/CD #42
Result:   SUCCESS
Branch:   main
Commit:   a1b2c3d Add CI/CD pipeline
Trigger:  push by <user>

Stages:
  ✅ checks-web           success
  ✅ build-backend        success
  …
  ⏭ deploy-production    skipped

Logs and reports: https://github.com/<owner>/<repo>/actions/runs/…
```

The e-mail is sent through Gmail's SMTP server with an **app password** (a separate 16-character password
that only allows sending mail and can be revoked at any time), never the account's real password. To set
it up:

1. Google Account → **Security** → turn on **2-Step Verification** (app passwords need it).
2. Google Account → search **App passwords** → create one named "GitHub Actions" → copy the 16 characters.
3. GitHub → repository → **Settings → Secrets and variables → Actions → New repository secret**:
   `MAIL_USERNAME` (the Gmail address), `MAIL_APP_PASSWORD` (the app password), `MAIL_TO` (recipients,
   comma-separated; optional, defaults to `MAIL_USERNAME`).

Without these secrets the job only notes that e-mail is not configured and stays green.

## Branch rules

`main` is protected by a repository ruleset (Settings → Rules → Rulesets):

| Rule | Effect |
|---|---|
| Require a pull request before merging | Nobody pushes to `main` directly; every change goes through a pull request and its pipeline run |
| Require status checks to pass (and branches to be up to date) | The merge button stays disabled until the jobs of stages 1–3 are green |
| Block force pushes, restrict deletions | The history of `main` cannot be rewritten or lost |

Required checks: `1 · Checks · web (format, lint, types)`, `1 · Checks · API docs (lint, reference, types)`,
`2 · Build · backend (mvn package)`, `2 · Build · web (vite build)`, `3 · Tests · backend (unit + integration)`, `3 · Tests · web unit (Vitest)`,
`3 · Tests · web e2e (360/768/1280 px + axe)`, `3 · Security · dependencies (npm audit, Trivy)`.

This is a one-person project and GitHub does not let an author approve their own pull request, so the
rule requires no approving review; the pull request and the green pipeline are the gate.

## Run the same checks locally

```sh
cd web && npm ci
npm run format:check && npm run lint && npm run typecheck   # stage 1 (npm run format fixes formatting)
npm run build && npm run test && npm run e2e                # stages 2–3, web
cd .. && ./mvnw verify                                      # stages 2–3, backend
(cd api-docs && npm ci && npm run check)                   # stage 1, API docs
export LTP_WORKER_REPLICAS=4                               # the API tests start a run on 4 workers
F="-f deploy/docker-compose.yml -f deploy/docker-compose.test.yml --profile demo"
docker compose $F up -d --build --wait && docker compose $F run --rm --no-deps smoke   # stage 5
(cd testing/api && npm ci && npm test --silent -- --env-var baseUrl=https://localhost:18443 --env-var "adminPassword=$(sed -n 's/^LTP_ADMIN_PASSWORD=//p' ../../deploy/.env)")
docker compose $F down -v
python testing/metrics/collect.py                           # test metrics (pip install -r testing/metrics/requirements.txt)
```

## Criteria

Criterion → where it is implemented → how to verify it. Paths are relative to the repository root;
"run page" means a run of the **CI/CD** workflow on the Actions tab.

### Documentation

| Criterion | Where | How to verify |
|---|---|---|
| Pipeline diagram build → tests → artifacts → deploy | [Pipeline](#pipeline) | Read it (Mermaid, rendered by GitHub); the run page draws the same graph |
| Tool description | [Top of this page](#cicd) | Read it |
| What is automated and why, each stage | [Stages](#stages-what-is-automated-and-why) | Read it |
| List of artifacts | [Artifacts](#artifacts) | Run page → Artifacts; repository → Packages, Releases |
| Environments dev / test / prod | [Environments](#environments) | Repository → Deployments shows `test` |

### Pipeline architecture

| Criterion | Where | How to verify |
|---|---|---|
| CI: code checks: lint | `pipeline.yml` job `checks-web`, step "Lint (oxlint …)"; rules in `web/.oxlintrc.json` | Run page → job 1 → lint report in the summary |
| CI: code checks: format check (Prettier) | Same job, step "Format check (Prettier)"; `web/.prettierrc.json` | Same; locally `cd web && npm run format:check` |
| CI: build | Jobs `build-backend` (`mvn package`), `build-web` (`npm run build`) | Run page → stage 2 logs and artifacts |
| CI: unit tests | Jobs `test-backend`, `test-web` | Test counts in the summary |
| CI: e2e / integration tests | `test-backend` (Testcontainers: PostgreSQL, k6), `test-e2e` (Playwright), API tests with Newman on the deployed stack in `deploy-test` | Same; "API tests · Postman/Newman" in the summary |
| CD: deploy (Docker, build and run containers) | Jobs `images` + `deploy-test`; `deploy-production` prepared | Run page → job 5 log and "Test environment" summary |
| CD can be manual | `workflow_dispatch` | Actions → CI/CD → Run workflow |

### Implementation

| Criterion | Where | How to verify |
|---|---|---|
| Starts on push, pull request, manually | `on:` in `pipeline.yml` | Actions tab: runs with event "push", "pull_request", "workflow_dispatch" |
| Dependency caching | `setup-node` `cache: npm`, `setup-java` `cache: maven`, `type=gha` for Docker layers | Job logs: "Cache restored from key …"; [Caching](#caching) |
| Produces build output, Docker images, zip | `backend-jars`, `web-dist`, GHCR images, release zip | [Artifacts](#artifacts) |
| At least one form of deployment (Docker Compose) | `deploy-test` | Run page → job 5 |
| Not one command in one job | 12 jobs, each with named steps | Run page graph |

### Quality and error handling

| Criterion | Where | How to verify |
|---|---|---|
| Fails on build or test errors | `needs:` chain; `shell: bash` (`-eo pipefail`) | Failed run in [Pipeline runs](#pipeline-runs): later stages "skipped" |
| Fails when test coverage drops | JaCoCo `check` (execution `coverage-gate` in `pom.xml`): at least 70 % of lines in every backend module | Locally `./mvnw verify -Djacoco.minLineCoverage=0.95`: "Rule violated for bundle worker-service", BUILD FAILURE |
| Clear, readable stage logs | Named jobs and steps, `mvn -ntp` | Open any job log |
| Reports: number of tests | `ci_summary.py junit` in the three test jobs and for the API tests; job `test-metrics` collects them into one dashboard (artifact `test-metrics`) | Run page → Summary: Tests / Passed / Failed / Skipped |
| Reports: linter results | `ci_summary.py lint` and `format`; oxlint `-f github` annotations | Run page → Summary and annotations |
| Cancel deployment on a failed build | `images` needs every test job; `deploy-test` needs `images` | Failed run: Package and Deploy "skipped" |
| Check that the containers started | `up --wait` (health checks) + smoke test; logs on failure | Job 5 log: every container "Healthy", "All smoke checks passed" |

### Security

| Criterion | Where | How to verify |
|---|---|---|
| Secrets in GitHub Secrets | `secrets.*` in `pipeline.yml`; [Security](#security) | Settings → Secrets and variables → Actions (names only) |
| No secrets in code or YAML | Test environment generates its passwords; `.gitignore` | `git grep -n -i -E "password\s*[:=]\s*\S{6,}"` finds placeholders only |
| Static security analysis (npm audit or similar) | Job `security`: `npm audit`, Trivy (jars); job `images`: Trivy (images) | Run page → Summary: "Dependency audit", "Dependency scan", "Image scan" |

### Restrictions

| Must not | How it is avoided |
|---|---|
| Upload artifacts manually | Every artifact is uploaded by a job ([Artifacts](#artifacts)) |
| Store secrets in the repository | See [Security](#security) |
| One command inside one job | 6 stages, 12 jobs |
| No tests | 3 test jobs: backend (JUnit), web unit (Vitest), e2e (Playwright) |
| No pipeline documentation | This page |
| Fully manual deployment | Deploy runs on every push to `main` |

### Maximum level: directions

| Direction | Status | Where | How to verify |
|---|---|---|---|
| 2 · Containerization: Docker multi-stage build | ✅ | All service Dockerfiles ([Containerization → Images](../containerization/images.md)) | Read the Dockerfiles |
| 2 · Containerization: Docker Compose with multiple services | ✅ | `deploy/docker-compose.yml` (7 services) + override files; deployed by job 5 | Job 5 summary lists the containers |
| 3 · Observability: auto-tagging containers with versions | ✅ | Job `images`: `sha-<commit>` for every build, `v1.2.3` for release tags, OCI revision label | Repository → Packages → tags |
| 3 · Observability: notifications about pipeline status | ✅ (e-mail) | Job `notify`, [`notify_email.py`](../.github/scripts/notify_email.py) | [Notifications](#notifications); the e-mail of a run |
| 1 · Advanced CD: automatic database migration | ✅ | Flyway applies migrations when the Control Service starts, in every deployment | Job 5 log: control becomes healthy only after migrations |
| 4 · Quality gates: successful pipeline required for PRs | ✅ | [Branch rules](#branch-rules) | Screenshot of the ruleset; blocked pull request |
| 4 · Quality gates: test coverage > 70 % | ✅ | JaCoCo `check` in `pom.xml` (`jacoco.minLineCoverage` = 0.70, every module); `mvn verify` and so stage 3 fail below it. On 2026-12-05: 94.4 % of lines in total, lowest module Worker Service 88.5 % | Run page → "Backend coverage · JaCoCo" (Gate column); the check is a required status check |
