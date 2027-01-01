# Production server

Production is the same Docker Compose stack as every other environment, from the images the pipeline
pushed to GHCR, on one Ubuntu VM. The pipeline deploys every push to `main` over SSH, then checks the site
from the internet ([`public-check.sh`](../smoke/public-check.sh)).

Everything in this folder works on any cloud. Only creating the VM is cloud-specific:

| Cloud | Status | Step 1 |
|---|---|---|
| **Google Cloud** (free trial) | **The production host** | [deploy/gcp/README.md](../gcp/README.md) |
| Azure | Alternative, same server | [deploy/azure/README.md](../azure/README.md) |

```mermaid
flowchart LR
    user(["Users, reviewers<br/>(browser, API clients)"])
    gh["GitHub Actions<br/>pipeline.yml"]
    ghcr[("GHCR<br/>ltp/* images")]
    subgraph cloud["Cloud project"]
        fw{{"Firewall<br/>22 · 80 · 443"}}
        subgraph vm["VM · Ubuntu 24.04 · Docker · static IP"]
            caddy["caddy<br/>HTTPS (Let's Encrypt)"]
            control["control"]
            pg[("postgres<br/>volume")]
            workers["2 workers + k6"]
            demo["demo-target"]
        end
    end
    user -->|"https://&lt;host name&gt;"| fw --> caddy --> control --> pg
    workers --> control
    gh -->|"SSH (key): git checkout,<br/>compose pull + up --wait"| fw
    gh -->|"public-check.sh<br/>from the internet"| fw
    vm -->|"docker pull"| ghcr
```

| File | What it does | Runs on |
|---|---|---|
| `../gcp/create-vm.sh` or `../azure/create-vm.sh` | Network, firewall, static public IP, the VM with this cloud-init | Your machine (the cloud's CLI) |
| [`cloud-init.yml`](cloud-init.yml) | First boot: the deploy user with the deploy key, Docker Engine + Compose, clone of this repository in `~/ltp`, automatic OS security updates, SSH keys only | The VM, once |
| [`setup-server.sh`](setup-server.sh) | Random secrets in `deploy/secrets/`, settings in `deploy/.env`; optionally starts a version | The VM, once (safe to repeat) |
| [`../docker-compose.prod.yml`](../docker-compose.prod.yml) | Registry images only, secrets from files, log rotation, `LTP_ENVIRONMENT=production` | Every deploy |
| [`../smoke/public-check.sh`](../smoke/public-check.sh) | Certificate, UI, health, API docs, 401 without sign-in, `/internal` hidden, `X-Correlation-Id` | Pipeline after each deploy; anyone, any time |

Below, `<host>` is the public host name (`<ip-with-dashes>.sslip.io` on Google Cloud) and `<ip>` the VM's
static IP; `create-vm.sh` prints both.

## 1 · Create the VM

Follow step 1 of your cloud: [Google Cloud](../gcp/README.md#1--create-the-vm) or
[Azure](../azure/README.md#1--create-the-vm). The VM's first boot clones `main` of this repository, so
everything in this folder must be on `main` before the VM is created.

**NFR-09 (deploy ≤ 15 min on a fresh VM):** [`deploy/gcp/time-deploy.sh`](../gcp/time-deploy.sh) runs steps 1 to 3 on a VM of
its own, prints the time of each and writes the result to `testing/experiments/results/nfr09.json`. The clock stops at the last
`PASS` of the public check. `time-deploy.sh remove` deletes that VM and its address; it costs credit until then.

## 2 · Let the VM pull the images

The images in GHCR are private when first pushed. Either:

- **make them public** (recommended; the repository is public anyway, and the VM then needs no token):
  GitHub → your profile → *Packages* → each of `ltp/control`, `ltp/worker`, `ltp/demo-target`, `ltp/web`
  → *Package settings* → *Change visibility* → *Public*; or
- sign in on the VM once with a fine-grained token that may only read packages:
  `echo <token> | docker login ghcr.io -u <github user> --password-stdin`.

## 3 · Prepare the server

```sh
ssh -i ~/.ssh/ltp_deploy deploy@<ip>
cloud-init status --wait            # Docker and the clone are ready when this says "done"
exit                                # sign in again so the docker group applies
ssh -i ~/.ssh/ltp_deploy deploy@<ip>
cd ~/ltp
LTP_DOMAIN=<host> LTP_IMAGE_PREFIX=ghcr.io/undeswardlicht/ltp \
  LTP_VERSION=sha-<7 characters of the latest main commit> bash deploy/server/setup-server.sh
```

The script creates a random value for every secret in `deploy/secrets/` (a folder only `deploy` can open;
the values never leave the VM), writes `deploy/.env` with settings only, starts the given version and runs the public
check. Caddy gets the Let's Encrypt certificate for `<host>` on this first start (the check waits up to two
minutes for it). Leave out `LTP_VERSION` to let the first CD run start the stack. The image tags are listed in
the **Docker images** section of a pipeline run's summary.

Sign in at `https://<host>` as `admin`; the password is on the VM: `cat ~/ltp/deploy/secrets/admin_password`.

### If a container does not start

`up --wait` reports only *"container ltp-control-1 is unhealthy"*; the reason is in the container's own log
on the VM (Google Cloud's console shows only the VM's serial output, not Docker's logs):

```sh
cd ~/ltp && F="-f deploy/docker-compose.yml -f deploy/docker-compose.prod.yml"
docker compose $F ps -a                                       # which container is not healthy
docker compose $F logs --no-log-prefix control | grep -o '"message":"[^"]*"' | tail -5
docker compose $F logs postgres | tail -30                    # the first start: roles created or not
```

| Log line | Cause | Fix |
|---|---|---|
| `cat: can't open '/run/secrets/…': Permission denied` (postgres), *Failed to bind properties under 'spring.flyway.password'* (control), *'ltp.worker.registration-token'* (worker) | Secret files are `0600`: the containers' users cannot read them (servers prepared before 23 Dec 2026) | `git pull`, run `setup-server.sh` again (it sets the modes), then the line below, because the database was created without its roles |
| `password authentication failed for user "ltp_migrator"` (control) | The database's first start ran without readable secrets, so `ltp_app`, `ltp_migrator`, `ltp_readonly` do not exist; that step never runs again on an existing database | On a new server with no data: `docker compose $F down -v` and run `setup-server.sh` with `LTP_VERSION` again. With data to keep: `docker compose $F exec postgres sh /docker-entrypoint-initdb.d/10-ltp-roles.sh` |

## 4 · Switch CD on

In GitHub → *Settings*:

| Where | Name | Value |
|---|---|---|
| *Environments → production → Environment secrets* | `DEPLOY_HOST` | `<ip>` (or `<host>`) |
| | `DEPLOY_USER` | `deploy` |
| | `DEPLOY_SSH_KEY` | contents of `~/.ssh/ltp_deploy` (the private key) |
| *Secrets and variables → Actions → Variables → **Repository variables*** (not environment variables: the job's `if` is checked before it enters the `production` environment) | `LTP_DEPLOY_ENABLED` | `true` |
| | `LTP_PUBLIC_URL` | `https://<host>` |

From the next push to `main` (or a manual run), the job **5 · Deploy · production** checks out that
commit on the VM, pulls its images, starts them with `up --wait`, and runs `public-check.sh` against
`LTP_PUBLIC_URL` from the GitHub runner. The run page and the repository's *Deployments* link to the site.

## 5 · Check it

From any machine, without signing in:

```sh
sh deploy/smoke/public-check.sh https://<host>
```

Then in the browser: sign in as `admin`; on **Targets** add the host `demo-target` (the name only, no scheme or
port). The page then shows its proof; copy **File content (the token)**, 43 characters such as
`Xk3v…_9Qa`. On the VM, publish that token on the Demo Target, so it serves it at
`/.well-known/ltp-verification/<token>`:

```sh
docker compose -f deploy/docker-compose.yml -f deploy/docker-compose.prod.yml exec demo-target curl -s -X POST \
  -H "X-Admin-Token: $(cat deploy/secrets/demo_admin_token)" "localhost:8090/admin/verification-tokens?token=<token>"
```

Press **Verify now** on the Targets page; then create a scenario (**Use sample script**) and start a run against
`http://demo-target:8090`. The script must call the run's target through `__ENV.BASE_URL`, as the sample does: a
request to any other host (e.g. `https://test.k6.io` from k6's examples) stops the run on purpose (egress
control: only the verified target may be loaded).
A new token is issued each time the target is added again, so publish the new one then.

**Accounts for reviewers:** there is no users page; as `admin`, create one DEVELOPER and one VIEWER account
per reviewer with `POST /api/v1/users` (*Try it out* in Swagger UI at `https://<host>/swagger-ui.html`, or
[authentication guide](../../api-docs/guides/authentication.md)) and hand the passwords over privately.
Never give out `admin`.

## Operating it

All commands on the VM in `~/ltp`, with `F="-f deploy/docker-compose.yml -f deploy/docker-compose.prod.yml"`.
Stopping, starting and deleting the VM itself: see your cloud's README.

| Task | Command |
|---|---|
| State of the containers | `docker compose $F ps` |
| Logs (JSON lines) | `docker compose $F logs -f control` |
| Everything about one request or run | `docker compose $F logs control worker \| grep '"correlationId":"<id from the error or X-Correlation-Id>"'` or `grep '"runId":"42"'` ([backend/logging.md](../../backend/logging.md)) |
| Roll back to an earlier version | `LTP_VERSION=sha-<older commit> docker compose $F up -d --no-build --wait` |
| More workers for a measurement (until the next deploy; the other containers are not restarted) | `export LTP_VERSION=$(docker inspect -f '{{.Config.Image}}' ltp-control-1 \| sed 's/.*://')`, then `docker compose $F up -d --no-build --no-recreate --no-deps --wait --scale worker=4 worker`; back with `worker=2` |
| Database backup | `docker compose $F exec -T postgres pg_dump -U ltp ltp \| gzip > ltp-$(date +%F).sql.gz` |
| Change the host name (e.g. to your own domain) | point the domain's A record at `<ip>`, set `LTP_DOMAIN` in `deploy/.env`, `docker compose $F up -d caddy`; update `LTP_PUBLIC_URL` in GitHub |

## Security

- Open ports: 22 (SSH), 80 (redirect to HTTPS and Let's Encrypt), 443. Every other port of the stack stays
  on Docker's internal networks ([security](../../containerization/security.md)).
- SSH accepts only keys, no passwords and no root. It is open to the internet because GitHub's runners
  have no fixed addresses; the deploy key is used only by the pipeline and the author.
- No secret passes through the cloud provider or GitHub: `setup-server.sh` creates them on the VM. GitHub
  holds only the SSH key and the host name.
- Ubuntu installs security updates by itself (`unattended-upgrades`); Docker images change only with a
  deploy, and every image is scanned by Trivy in the pipeline before it is pushed.
- A public platform that generates load is protected by target verification (US-21), the run limits
  (US-22), foreign-host detection (T-06) and roles: reviewers get DEVELOPER or VIEWER, never ADMIN.
