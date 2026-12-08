# Production on an Azure VM

**Status (7 Dec 2026): prepared, the VM does not exist yet.** Everything below is ready to run. Creating
the VM, switching CD on and seeing the first deploy pass takes about 30 minutes.

Production is the same Docker Compose stack as every other environment, from the images the pipeline
pushed to GHCR, on one Ubuntu VM. The pipeline deploys every push to `main` over SSH, then checks the site
from the internet ([`public-check.sh`](../smoke/public-check.sh)).

```mermaid
flowchart LR
    user(["Users, reviewers<br/>(browser, API clients)"])
    gh["GitHub Actions<br/>pipeline.yml"]
    ghcr[("GHCR<br/>ltp/* images")]
    subgraph azure["Azure · resource group ltp-production"]
        nsg{{"Network security group<br/>22 · 80 · 443"}}
        subgraph vm["VM · Ubuntu 24.04 · Docker"]
            caddy["caddy<br/>HTTPS (Let's Encrypt)"]
            control["control"]
            pg[("postgres<br/>volume")]
            workers["2 workers + k6"]
            demo["demo-target"]
        end
    end
    user -->|"https://&lt;label&gt;.&lt;region&gt;.cloudapp.azure.com"| nsg --> caddy --> control --> pg
    workers --> control
    gh -->|"SSH (key): git checkout,<br/>compose pull + up --wait"| nsg
    gh -->|"public-check.sh<br/>from the internet"| nsg
    vm -->|"docker pull"| ghcr
```

| File | What it does | Runs on |
|---|---|---|
| [`create-vm.sh`](create-vm.sh) | Resource group, VM, static public IP with an Azure DNS name, open ports 80/443 | Your machine (Azure CLI) |
| [`cloud-init.yml`](cloud-init.yml) | First boot: Docker Engine + Compose, clone of this repository in `~/ltp`, automatic OS security updates, SSH keys only | The VM, once |
| [`setup-server.sh`](setup-server.sh) | Random secrets in `deploy/secrets/`, settings in `deploy/.env`; optionally starts a version | The VM, once (safe to repeat) |
| [`../docker-compose.prod.yml`](../docker-compose.prod.yml) | Registry images only, secrets from files, log rotation, `LTP_ENVIRONMENT=production` | Every deploy |
| [`../smoke/public-check.sh`](../smoke/public-check.sh) | Certificate, UI, health, API docs, 401 without sign-in, `/internal` hidden, `X-Correlation-Id` | Pipeline after each deploy; anyone, any time |

## Before you start

- An Azure subscription (Azure for Students gives credit without a card) and the
  [Azure CLI](https://learn.microsoft.com/cli/azure/install-azure-cli), signed in with `az login`.
- Admin rights on the GitHub repository (secrets, variables, package visibility).

**Size and cost.** `create-vm.sh` uses `Standard_B4ms` (4 vCPU, 16 GB): the recommended host for the
platform with 2 workers and the Demo Target ([resources](../../containerization/resources.md)). Set
`AZ_VM_SIZE=Standard_B2ms` (2 vCPU, 8 GB) for the smallest one that works. Check the current prices in the
Azure portal for the region you choose. Stop the VM (`az vm deallocate`) when nobody needs it: a stopped
VM costs only its disk.

## 1 · Create the VM

```sh
az login
AZ_DNS_LABEL=ltp-<something-unique> bash deploy/azure/create-vm.sh
```

The script prints the address (`https://<label>.westeurope.cloudapp.azure.com`) and the values for step 4.
It creates the deploy key pair `~/.ssh/ltp_deploy` if it does not exist; GitHub Actions signs in with it.
Optional settings (region, size, user, disk) are listed at the top of the script.

The Azure DNS name is enough for HTTPS: Caddy gets a Let's Encrypt certificate for it on the first start.
To use your own domain instead, point its DNS record at the VM's IP and use that name as `LTP_DOMAIN` in
step 3.

## 2 · Let the VM pull the images

The images in GHCR are private when first pushed. Either:

- **make them public** (recommended; the repository is public anyway, and the VM then needs no token):
  GitHub → your profile → *Packages* → each of `ltp/control`, `ltp/worker`, `ltp/demo-target`, `ltp/web`
  → *Package settings* → *Change visibility* → *Public*; or
- sign in on the VM once with a fine-grained token that may only read packages:
  `echo <token> | docker login ghcr.io -u <github user> --password-stdin`.

## 3 · Prepare the server

```sh
ssh -i ~/.ssh/ltp_deploy deploy@<label>.westeurope.cloudapp.azure.com
cloud-init status --wait            # Docker and the clone are ready when this says "done"
exit                                # sign in again so the docker group applies
ssh -i ~/.ssh/ltp_deploy deploy@<label>.westeurope.cloudapp.azure.com
cd ~/ltp
LTP_DOMAIN=<label>.westeurope.cloudapp.azure.com LTP_IMAGE_PREFIX=ghcr.io/undeswardlicht/ltp \
  LTP_VERSION=sha-<7 characters of the latest main commit> bash deploy/azure/setup-server.sh
```

The script creates a random value for every secret in `deploy/secrets/` (readable only by `deploy`; they
never leave the VM), writes `deploy/.env` with settings only, starts the given version and runs the public
check. Leave out `LTP_VERSION` to let the first CD run start the stack. The image tags are listed in the
**Docker images** section of a pipeline run's summary.

Sign in at the address as `admin`; the password is on the VM: `cat ~/ltp/deploy/secrets/admin_password`.

## 4 · Switch CD on

In GitHub → *Settings*:

| Where | Name | Value |
|---|---|---|
| *Environments → production → Environment secrets* | `DEPLOY_HOST` | `<label>.westeurope.cloudapp.azure.com` |
| | `DEPLOY_USER` | `deploy` |
| | `DEPLOY_SSH_KEY` | contents of `~/.ssh/ltp_deploy` (the private key) |
| *Secrets and variables → Actions → Variables* | `LTP_DEPLOY_ENABLED` | `true` |
| | `LTP_PUBLIC_URL` | `https://<label>.westeurope.cloudapp.azure.com` |

From the next push to `main` (or a manual run), the job **5 · Deploy · production** checks out that
commit on the VM, pulls its images, starts them with `up --wait`, and runs `public-check.sh` against
`LTP_PUBLIC_URL` from the GitHub runner. The run page and the repository's *Deployments* link to the site.

## 5 · Check it

From any machine, without signing in:

```sh
sh deploy/smoke/public-check.sh https://<label>.westeurope.cloudapp.azure.com
```

Then in the browser: sign in as `admin`; on **Targets** add `demo-target`, publish its token on the VM
(`docker compose -f deploy/docker-compose.yml -f deploy/docker-compose.prod.yml exec demo-target curl -s -X POST
-H "X-Admin-Token: $(cat deploy/secrets/demo_admin_token)" "localhost:8090/admin/verification-tokens?token=<token>"`)
and press **Verify now**; then create a scenario and start a run against `http://demo-target:8090`.

## Operating it

All commands on the VM in `~/ltp`, with `F="-f deploy/docker-compose.yml -f deploy/docker-compose.prod.yml"`:

| Task | Command |
|---|---|
| State of the containers | `docker compose $F ps` |
| Logs (JSON lines) | `docker compose $F logs -f control` |
| Everything about one request or run | `docker compose $F logs control worker \| grep '"correlationId":"<id from the error or X-Correlation-Id>"'` or `grep '"runId":"42"'` ([backend/logging.md](../../backend/logging.md)) |
| Roll back to an earlier version | `LTP_VERSION=sha-<older commit> docker compose $F up -d --no-build --wait` |
| Database backup | `docker compose $F exec -T postgres pg_dump -U ltp ltp \| gzip > ltp-$(date +%F).sql.gz` |
| Stop / start the VM (from your machine) | `az vm deallocate -g ltp-production -n ltp-vm` / `az vm start -g ltp-production -n ltp-vm` |
| Remove everything | `az group delete -n ltp-production` |

## Security

- Open ports: 22 (SSH), 80 (redirect to HTTPS and Let's Encrypt), 443. Every other port of the stack stays
  on Docker's internal networks ([security](../../containerization/security.md)).
- SSH accepts only keys, no passwords and no root. It is open to the internet because GitHub's runners
  have no fixed addresses; the deploy key is used only by the pipeline.
- No secret passes through Azure or GitHub: `setup-server.sh` creates them on the VM. GitHub holds only the
  SSH key and the host name.
- Ubuntu installs security updates by itself (`unattended-upgrades`); Docker images change only with a
  deploy, and every image is scanned by Trivy in the pipeline before it is pushed.
