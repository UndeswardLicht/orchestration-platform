# Command reference

Every command used to build, run, test, deploy and operate LTP, in one place, grouped by where you use it. The
explanations live in the linked READMEs; this file only collects the commands.

**Where to run them.** On Windows, run the `sh`/`bash` commands in **Git Bash** from the repository root (PowerShell
works for `docker`, `npm`, `gcloud` and `.\mvnw.cmd`). When a command passes a container path such as `/smoke/…`,
prefix it with `MSYS_NO_PATHCONV=1` in Git Bash. Commands marked **VM** run on the server after SSH (§8), as the
`deploy` user, in `~/ltp`.

**Shortcuts used below** (set them once per shell):

```sh
L="-f deploy/docker-compose.yml"                                               # local stack
T="-f deploy/docker-compose.yml -f deploy/docker-compose.test.yml --profile demo"  # test stack (like CI stage 5)
F="-f deploy/docker-compose.yml -f deploy/docker-compose.prod.yml"             # production (VM)
Z="--zone europe-west1-b"                                                      # Google Cloud zone of ltp-vm
```

| § | Area |
|---|---|
| 1 | [Build and checks (what CI runs)](#1--build-and-checks-what-ci-runs) |
| 2 | [Local stack (Docker Compose)](#2--local-stack-docker-compose) |
| 3 | [Test stack and smoke test](#3--test-stack-and-smoke-test) |
| 4 | [QA stack, manual and API tests, experiments](#4--qa-stack-manual-and-api-tests-experiments) |
| 5 | [API documentation, web types, mockups, DB schema](#5--api-documentation-web-types-mockups-db-schema) |
| 6 | [Using the API from a shell](#6--using-the-api-from-a-shell) |
| 7 | [Google Cloud: the VM itself](#7--google-cloud-the-vm-itself) |
| 8 | [Production server (VM)](#8--production-server-vm) |
| 9 | [CI/CD and GitHub](#9--cicd-and-github) |
| 10 | [Images](#10--images) |

---

## 1 · Build and checks (what CI runs)

[cicd/README.md](cicd/README.md)

```sh
# Backend: all Java modules, tests, JaCoCo gate (PowerShell: .\mvnw.cmd verify)
./mvnw verify
./mvnw -pl control-service -am test -Dtest=SomeTests -Dsurefire.failIfNoSpecifiedTests=false   # one test class

# Web (stage 1: format, lint, types; stages 2-3: build, unit tests, e2e)
cd web && npm ci
npm run format          # Prettier fixes; npm run format:check only checks
npm run lint            # oxlint, zero warnings
npm run typecheck       # tsc -b
npm run test            # Vitest (npm run test:watch while coding)
npm run build           # production build
npx playwright install chromium   # once
npm run e2e             # Playwright: 8 projects (360/768/1280, landscape, zoom, dark, large text) + axe
npm run dev             # Vite dev server
cd ..

# API docs (stage 1)
(cd api-docs && npm ci && npm run check)   # Redocly lint + reference up to date
```

## 2 · Local stack (Docker Compose)

[containerization/README.md](containerization/README.md) · [environments](containerization/environments.md) ·
UI and API at `https://localhost` (self-signed certificate)

```sh
cp deploy/.env.example deploy/.env      # once; then set every value marked REQUIRED

# Start
docker compose $L up -d --build                      # caddy + control + postgres
docker compose $L --profile demo up -d --build       # + socket proxy, 2 workers, Demo Target
docker compose $L --profile demo up -d --wait        # wait until all are healthy (time it: cold start)
docker compose $L -f deploy/docker-compose.dev.yml --profile demo up -d --build   # debugger on 5005-5007

# Look at it
docker compose $L --profile demo ps                  # all "healthy" after about 45 s
docker compose $L logs -f control
docker compose $L logs --no-log-prefix control worker | grep '"runId":"42"' \
  | jq -r '[."@timestamp", .service.name, .log.level, .message] | @tsv'          # one run, readable
docker compose $L logs --no-log-prefix control worker | grep '"correlationId":"<id>"'   # one request
docker compose $L logs --since 1h --no-log-prefix control | jq -c 'select(.log.level == "ERROR")'
docker stats --no-stream                             # CPU/RAM per container
sed -n 's/^LTP_ADMIN_PASSWORD=//p' deploy/.env       # admin password (login "admin")

# Stop / remove
docker compose $L --profile demo stop
docker compose $L --profile demo down                # keep the data volume
docker compose $L --profile demo down -v             # remove everything, data included

# Database
docker compose $L exec postgres sh -c 'psql -U "$POSTGRES_USER" -d "$POSTGRES_DB"'   # superuser
docker compose $L exec postgres psql -h localhost -U ltp_readonly -d ltp            # read-only role
docker compose $L exec postgres sh /docker-entrypoint-initdb.d/10-ltp-roles.sh      # (re)create LTP roles

# Caddy volume owned by root after an old start
docker compose $L run --rm --no-deps --user root --entrypoint chown caddy -R caddy:caddy /data /config
```

**Demo Target admin calls** (the token is `DEMO_ADMIN_TOKEN` in `deploy/.env`; [README](README.md)):

```sh
DT="docker compose $L exec demo-target curl -s -H X-Admin-Token:<token>"
$DT -X POST "localhost:8090/admin/latency?factor=1.2"       # +20 % latency (inject a regression)
$DT -X POST "localhost:8090/admin/errors?rate=0.05"         # 5 % of requests answer 500
$DT -X POST "localhost:8090/admin/reset"                    # back to normal
$DT "localhost:8090/admin/settings"                         # current settings
$DT -X POST "localhost:8090/admin/verification-tokens?token=<token>"   # publish a target's verification token
```

`<token>` in the last line is the 43-character **File content (the token)** the Targets page shows after you add
the host `demo-target`; then press **Verify now**.

## 3 · Test stack and smoke test

The stack CI stage 5 starts, on other ports (`https://localhost:18443`), so it runs next to the local one.

```sh
export LTP_WORKER_REPLICAS=4                         # the API tests start a run on 4 workers
docker compose $T up -d --build --wait               # build, start, wait until healthy
docker compose $T run --rm --no-deps smoke           # 13 end-to-end checks; exit code = result
(cd testing/api && npm ci && npm test --silent -- --env-var baseUrl=https://localhost:18443 \
  --env-var "adminPassword=$(sed -n 's/^LTP_ADMIN_PASSWORD=//p' ../../deploy/.env)")   # Newman
docker compose $T down -v

# The same images CI pushed, instead of building
LTP_IMAGE_PREFIX=ghcr.io/undeswardlicht/ltp LTP_VERSION=sha-<commit> \
  docker compose $T -f deploy/docker-compose.registry.yml pull

# Smoke test against the running local stack
docker compose -p ltp $T run --rm --no-deps smoke
```

## 4 · QA stack, manual and API tests, experiments

[testing/README.md](testing/README.md) · QA stack at `https://localhost:18543`, 4 workers, Demo Target verified

```sh
sh testing/qa-env.sh up              # build from this checkout and start (about 5 min the first time)
sh testing/qa-env.sh password        # admin password
sh testing/qa-env.sh verify          # verify the Demo Target again (after restarting it alone)
sh testing/qa-env.sh raw <dir>       # copy kept raw k6 outputs (*.json.gz)
sh testing/qa-env.sh compose <args>  # any docker compose command against the QA stack, e.g.:
sh testing/qa-env.sh compose exec demo-target sh -c 'wget -qO- --post-data= \
  --header "X-Admin-Token: $(cat /run/secrets/DEMO_ADMIN_TOKEN)" "http://127.0.0.1:8090/admin/latency?factor=5"'
sh testing/qa-env.sh down            # stop and delete its data

# API tests (Postman collection via Newman)
cd testing/api && npm ci && npm test --silent -- --env-var "adminPassword=$(sh ../qa-env.sh password)" && cd ../..

# Manual test cycle: assisted evidence capture
cd web && npm ci && npx playwright install chromium
MSYS_NO_PATHCONV=1 node ../testing/manual/capture.mjs cycle-3 && cd ..

# KPI experiments (testing/experiments/README.md)
pip install -r testing/metrics/requirements.txt
python testing/experiments/kpi.py all --reps 5       # kpi2 + kpi5 + kpi6, about 15 min
python testing/experiments/kpi.py kpi2 --reps 5      # or kpi5, kpi6 alone
python testing/experiments/kpi.py analyse-kpi2       # re-analyse without new runs
python testing/experiments/kpi.py kpi1               # KPI-1 + KPI-4, 30 repetitions, about 5 h; --resume goes on
python testing/experiments/kpi.py kpi4               # KPI-4 again from the KPI-1 runs
LTP_QA_RAW_ARCHIVE_DIR= sh testing/qa-env.sh up      # before KPI-3: k6's raw output off
python testing/experiments/kpi.py kpi3 --part scale  # or: --part kill; --resume goes on
python testing/experiments/kpi.py kpi1 --reps 2 --out <dir>   # try one without touching the results
python -m unittest discover testing/experiments      # tests of the experiments' own logic

# Capacity of the Control Service (NFR-02), about 14 min
LTP_WORKER_REPLICAS=8 LTP_QA_RAW_ARCHIVE_DIR= sh testing/qa-env.sh up
python testing/experiments/nfr02.py

# Availability of the public platform (NFR-04); needs gcloud, signed in
python testing/experiments/uptime.py report          # or: create | delete (report first)

# Live latency (NFR-01): clients, seconds
cd web && node ../analytics/measure-latency.mjs 20 600 && cd ..      # on the public host: analytics/README.md, Measurements

# Test metrics, charts and dashboard
python testing/metrics/collect.py
cd web && npx vitest run --reporter=default --reporter=junit --outputFile.junit=reports/unit-junit.xml && cd ..

# Thesis notebooks
cd experiments && python -m venv .venv && . .venv/Scripts/activate && pip install -r requirements.txt && jupyter lab
python -m unittest discover -s tests -t .            # tests of the analysis (in the same environment)
```

## 5 · API documentation, web types, mockups, DB schema

After any controller, DTO or annotation change ([documentation strategy](api-docs/guides/documentation-strategy.md)):

```sh
./mvnw -pl control-service -am test -Dtest=OpenApiDocumentTests -Dsurefire.failIfNoSpecifiedTests=false \
  -Dltp.openapi.write=true                           # 1. write the YAML from the code
cd api-docs && npm ci && npm run lint && npm run reference   # 2. lint, rebuild reference/*.md + schemas
cd ../web && npm run api:gen && cd ..                # 3. regenerate src/api/schema.d.ts

cd web && npm run mockups && cd ..                   # mockup PDF + component sheet (adaptive-ui/mockups/)
python database/tools/draw_logical_schema.py database/logical-schema.svg   # after a migration
```

## 6 · Using the API from a shell

Create an API token on the **API tokens** page first. Swagger UI: `https://<host>/swagger-ui.html`.

```sh
curl -k https://localhost/actuator/health

# The tutorial as a script: scenario → run on the Demo Target → results → gate (PowerShell: first-load-test.ps1)
read -rs LTP_TOKEN && LTP_TOKEN=$LTP_TOKEN LTP_INSECURE=1 sh api-docs/examples/first-load-test.sh
LTP_URL=https://<host> LTP_TOKEN=$LTP_TOKEN sh api-docs/examples/first-load-test.sh   # against production

# Quality gate for CI: start a run, wait, exit 0 (PASS/WARN) or 1 (FAIL/ERROR)
LTP_URL=https://<host> LTP_TOKEN=$LTP_TOKEN scripts/ltp-gate.sh \
  --scenario 12 --target http://demo-target:8090 --vus 50 --duration 120 --workers 2
scripts/ltp-gate.sh --run 481 --on-no-baseline pass  # wait for a run started already
scripts/ltp-gate.sh --help
```

## 7 · Google Cloud: the VM itself

[deploy/gcp/README.md](deploy/gcp/README.md). From your machine or Cloud Shell.

```sh
# Once
gcloud auth login
gcloud config set project <project id>
GCP_PROJECT=<project id> bash deploy/gcp/create-vm.sh   # network, firewall, static IP, VM (safe to re-run)

# What exists
gcloud compute instances list
gcloud compute addresses list                         # the static IP → https://<ip-with-dashes>.sslip.io
gcloud compute firewall-rules list --filter="network~ltp-net"

# Stop / start / resize (the stack restarts by itself)
gcloud compute instances stop ltp-vm $Z
gcloud compute instances start ltp-vm $Z
gcloud compute instances set-machine-type ltp-vm $Z --machine-type e2-standard-2   # stopped first; back: e2-standard-4

# Connect
ssh -i ~/.ssh/ltp_deploy deploy@<ip>                  # as deploy (Docker, no sudo)
gcloud compute ssh ltp-vm $Z                          # as your Google user, with sudo
sudo -iu deploy                                       # then switch to deploy (on the VM)

# First boot and the VM's own log (Docker logs are on the VM, §8)
ssh -i ~/.ssh/ltp_deploy deploy@<ip> cloud-init status --wait
gcloud compute instances get-serial-port-output ltp-vm $Z | grep -i cloud-init

# Extra VMs of the KPI-3 experiment (testing/experiments/runbook-vms.md)
GCP_PROJECT=<project id> bash deploy/gcp/experiment-vms.sh create    # then: connect, status, delete

# Remove everything
gcloud projects delete <project id>
```

Costs and the free-trial limits (8 vCPUs at once): [deploy/gcp/README.md#costs-on-the-trial-credit](deploy/gcp/README.md#costs-on-the-trial-credit).
Azure alternative: [deploy/azure/README.md](deploy/azure/README.md) (`az vm deallocate|start -g ltp-production -n ltp-vm`, `az group delete -n ltp-production`).

## 8 · Production server (VM)

[deploy/server/README.md](deploy/server/README.md). **VM**, as `deploy`, in `~/ltp`, with `F` from the top.

```sh
# First setup (secrets in deploy/secrets/, settings in deploy/.env; safe to repeat, also repairs file modes)
cloud-init status --wait
LTP_DOMAIN=<host> LTP_IMAGE_PREFIX=ghcr.io/undeswardlicht/ltp LTP_VERSION=sha-<7 chars of a main commit> \
  bash deploy/server/setup-server.sh
cat deploy/secrets/admin_password                    # admin password

# State and logs
docker compose $F ps -a
docker compose $F logs -f control
docker compose $F logs --no-log-prefix control | grep -o '"message":"[^"]*"' | tail -5   # why it did not start
docker compose $F logs postgres | tail -30
docker compose $F logs control worker | grep '"runId":"42"'

# Deploy / roll back by hand (CD does the same on every push to main)
git fetch --tags origin && git checkout --detach <commit>
LTP_VERSION=sha-<commit> docker compose $F pull
LTP_VERSION=sha-<commit> docker compose $F up -d --no-build --wait
docker image prune -f

# Demo Target on the VM: publish a target token, inject latency
docker compose $F exec demo-target curl -s -X POST -H "X-Admin-Token: $(cat deploy/secrets/demo_admin_token)" \
  "localhost:8090/admin/verification-tokens?token=<token>"
docker compose $F exec demo-target curl -s -X POST -H "X-Admin-Token: $(cat deploy/secrets/demo_admin_token)" \
  "localhost:8090/admin/latency?factor=1.3"

# Database
docker compose $F exec -T postgres pg_dump -U ltp ltp | gzip > ltp-$(date +%F).sql.gz   # backup
docker compose $F exec postgres sh /docker-entrypoint-initdb.d/10-ltp-roles.sh           # roles missing

# Repairs
chmod 700 deploy/secrets && (cd deploy/secrets && chmod 444 postgres_password db_migrator_password \
  db_app_password db_readonly_password worker_registration_token admin_password demo_admin_token)   # Permission denied
docker compose $F down -v                            # NEW server only: wipe a database created without roles

# Own domain instead of sslip.io: set LTP_DOMAIN in deploy/.env, then
docker compose $F up -d caddy
```

From anywhere, no sign-in: `sh deploy/smoke/public-check.sh https://<host>` (local stack:
`PUBLIC_CHECK_INSECURE=1 sh deploy/smoke/public-check.sh https://localhost`).

## 9 · CI/CD and GitHub

[cicd/README.md](cicd/README.md). One workflow, `.github/workflows/pipeline.yml`.

| Setting (GitHub → Settings) | Where | Value |
|---|---|---|
| `DEPLOY_HOST`, `DEPLOY_USER`, `DEPLOY_SSH_KEY` | Environments → production → Environment secrets | `<ip>`, `deploy`, the private key `~/.ssh/ltp_deploy` |
| `LTP_DEPLOY_ENABLED`, `LTP_PUBLIC_URL` | Secrets and variables → Actions → Variables → **Repository** variables | `true`, `https://<host>` |

```sh
gh workflow run pipeline.yml --ref main              # manual run, packages + deploys (also from the Actions tab)
gh workflow run pipeline.yml --ref <branch> -f deliver=false   # checks only, no images or deploy
gh run list --workflow pipeline.yml --limit 5
gh run watch                                         # follow the latest run
gh run view <run id> --log-failed                    # only the failed steps' logs

# Work on a story (branch per story, PR to main; CI must be green)
git switch main && git pull && git switch -c s5/<story>
gh pr create --fill
git branch -d <merged branch>                        # clean up after the merge
```

## 10 · Images

[containerization/images.md](containerization/images.md)

```sh
sh deploy/images.sh build              # java-base first, then every service image
sh deploy/images.sh build --no-cache
LTP_VERSION=1.2.0 sh deploy/images.sh build
sh deploy/images.sh list               # tag, size, age
sh deploy/images.sh prune 3            # keep the 3 newest of each image
sh deploy/images.sh scan               # Trivy, HIGH + CRITICAL
docker run --rm -v /var/run/docker.sock:/var/run/docker.sock -v ltp-trivy-cache:/root/.cache/ \
  aquasec/trivy:0.76.2 image --scanners vuln ltp/control:dev   # one image, all severities
docker image ls 'ltp/*' && docker system df -v
docker pull ghcr.io/undeswardlicht/ltp/control:sha-<commit>     # a CI image (packages are public)
```
