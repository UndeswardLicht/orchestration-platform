# Production on Google Cloud

The production host of LTP: one VM on the Google Cloud **free trial** ($300 credit for 90 days). This
README covers what is specific to Google Cloud — the account, step 1 (create the VM), costs, stop/start and
removal. Everything from step 2 on is the same on every cloud: [deploy/server/README.md](../server/README.md).

Why Google Cloud and not Azure (named in the diploma application): the Azure VM would have to be paid in full
and Azure for Students is not available to the author; the architecture (one Ubuntu VM, Docker Compose, Caddy,
CD over SSH) is the same, and [deploy/azure/](../azure/README.md) still creates the identical server there.

## What gets created

| Resource | Name | Why |
|---|---|---|
| Project | your choice, e.g. `ltp-prod-<something>` | Holds everything below; deleting it removes everything |
| Compute Engine API | `compute.googleapis.com` | Needed for VMs, networks and IPs |
| VPC network + subnet | `ltp-net`, `ltp-net-europe-west1` (10.10.0.0/24) | A network of its own: the default network's rules (RDP 3389, all internal traffic) do not apply |
| Firewall rule | `ltp-net-allow-web` | TCP 80 and 443 from anywhere → Caddy (HTTPS; HTTP only redirects and answers Let's Encrypt) |
| Firewall rule | `ltp-net-allow-ssh` | TCP 22 → SSH with keys only, for the pipeline's deploy and for you |
| Static external IP | `ltp-vm-ip` | A fixed address, so the host name `<ip-with-dashes>.sslip.io`, the certificate and the GitHub secret `DEPLOY_HOST` survive stop/start |
| VM | `ltp-vm`, `e2-standard-4` (4 vCPU, 16 GB), Ubuntu 24.04 LTS, 30 GB balanced disk, Shielded VM, no service account | Runs the whole stack ([resources](../../containerization/resources.md)): platform, 2 workers, Demo Target |
| Budget with alerts | e.g. `ltp-trial` | E-mails at 50 % and 83 % of $300 (≈ $150 and $250) |

**Host name.** Google Cloud gives a VM no DNS name, so the platform uses [sslip.io](https://sslip.io): the
name `203-0-113-10.sslip.io` resolves to `203.0.113.10`. It is free and needs no setup; Caddy gets a Let's
Encrypt certificate for it (or from ZeroSSL, Caddy's automatic fallback). To use your own domain later, see
*Change the host name* in the [operating table](../server/README.md#operating-it).

## Before you start

1. **Free trial and project** (once, in the browser): sign in at <https://console.cloud.google.com> with a
   Google account, start the free trial (a card is checked but not charged), then *IAM & Admin → Create a
   project* and note its **project id**.
2. **Budget alerts**: *Billing → Budgets & alerts → Create budget* → scope: this project → amount: 300 in the
   billing account's currency → alert thresholds 50 % and 83 % of the actual spend → e-mail to billing
   admins. The trial stops the resources by itself when the credit is used up or the 90 days end; nothing is
   charged unless you upgrade the account.
3. **gcloud CLI**, either:
   - **on your machine**: install the [Google Cloud CLI](https://cloud.google.com/sdk/docs/install), run
     `gcloud auth login`, and run the script from Git Bash (Windows) or a terminal in the repository; or
   - **in Cloud Shell** (the `>_` button in the console; gcloud is already signed in): `git clone` this
     repository there. The deploy key is then created in Cloud Shell's `~/.ssh/`; copy both files to your
     machine (`cloudshell download ~/.ssh/ltp_deploy`) to sign in with SSH from there.
4. Admin rights on the GitHub repository (secrets, variables, package visibility).
5. The `deploy/server/` folder is on `main` (the VM clones `main` on its first boot).

## 1 · Create the VM

```sh
gcloud auth login                                   # skip in Cloud Shell
GCP_PROJECT=<project id> bash deploy/gcp/create-vm.sh
```

Every step is skipped when its resource already exists, so the script can be run again after an error.
Optional settings (region, zone, machine type, disk, SSH source range) are listed at the top of the script; the
default region is `europe-west1` (Belgium). The script creates the deploy key pair `~/.ssh/ltp_deploy` if it
does not exist and prints the static IP, the address `https://<ip-with-dashes>.sslip.io` and the values for the
GitHub secrets.

Then continue with [step 2 of the server README](../server/README.md#2--let-the-vm-pull-the-images).

## Costs on the trial credit

Estimates for `europe-west1` from mid-2026 — check the current prices in the console
(*Billing → Reports* shows the real spend per day).

| Item | Price | Per month (running non-stop) |
|---|---|---|
| `e2-standard-4` VM | ≈ $0.15 per hour | ≈ $108 |
| Static IP while attached to a running VM | ≈ $0.005 per hour | ≈ $4 |
| 30 GB balanced disk | ≈ $0.11 per GB-month | ≈ $3.5 |
| Network egress to the internet | ≈ $0.12 per GB (images are pulled, i.e. ingress: free) | < $2 for the UI and API |
| **Total** | | **≈ $115**, i.e. ≈ $230 from mid-December to mid-February |

That leaves ≈ $70 for the experiment VMs of Sprint 6 (a few hours of 8 vCPUs costs a few dollars). Stopping
the VM between review windows saves the VM price; the disk and the reserved IP (≈ $0.01 per hour while not
attached to a running VM) are still charged.

**Trial limit: at most 8 vCPUs running at once** in the project, and the quota cannot be raised. The platform
VM uses 4. For the KPI-3 scaling experiment (Demo Target 2 vCPU + 4 workers × 1 vCPU) shrink the platform VM to
`e2-standard-2` for the runs (see *Operating it*) and back afterwards.

[`experiment-vms.sh`](experiment-vms.sh) creates those extra VMs, joins them to the platform and deletes them again;
they also delete themselves after 12 hours. The whole procedure is in
[runbook-vms.md](../../testing/experiments/runbook-vms.md).

## Operating it

From your machine (or Cloud Shell), with `Z="--zone europe-west1-b"`:

| Task | Command |
|---|---|
| Stop the VM (keeps disk, IP, secrets and data) | `gcloud compute instances stop ltp-vm $Z` |
| Start it again (the stack starts by itself: `restart: unless-stopped`) | `gcloud compute instances start ltp-vm $Z` |
| Change the machine type (VM must be stopped) | `gcloud compute instances set-machine-type ltp-vm $Z --machine-type e2-standard-2` |
| SSH as the deploy user | `ssh -i ~/.ssh/ltp_deploy deploy@<ip>` |
| SSH with your Google account and sudo (OS maintenance) | `gcloud compute ssh ltp-vm $Z` |
| What is running and what it costs | *Compute Engine → VM instances*; *Billing → Reports* |
| Remove everything | `gcloud projects delete <project id>` (or delete the VM, the IP `ltp-vm-ip`, the two firewall rules and the network `ltp-net` one by one) |

Everything else (logs, rollback, backup, host name) is in the
[server README](../server/README.md#operating-it).

## Security on Google Cloud

In addition to the [server's security notes](../server/README.md#security):

- **OS Login is off and project-wide SSH keys are blocked** on the VM: only the deploy key from cloud-init,
  and the keys `gcloud compute ssh` adds for you, can sign in. The deploy user has no sudo; `gcloud compute
  ssh` signs you in as your own user with sudo for OS maintenance.
- **No service account**: the VM cannot call any Google Cloud API, so a compromised container cannot reach the
  project.
- **Shielded VM** (Secure Boot, vTPM, integrity monitoring) on the Ubuntu image.
- **Own VPC network**: only the two firewall rules above let traffic in.
