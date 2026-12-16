#!/usr/bin/env bash
# Creates the production VM of LTP on Google Cloud with the gcloud CLI (deploy/gcp/README.md, step 1).
#
#   gcloud auth login
#   GCP_PROJECT=<project id> bash deploy/gcp/create-vm.sh
#
# What it creates in the project (each step is skipped when the resource already exists, so running it
# again is safe; deploy/gcp/README.md "Remove everything" deletes it all):
#   - the Compute Engine API switched on
#   - a VPC network of its own with one subnet, so no default rule (RDP, internal) applies to the VM
#   - firewall rules: HTTP 80 + HTTPS 443 from anywhere, SSH 22 from GCP_SSH_SOURCE (default anywhere, because
#     the pipeline deploys from GitHub's runners, which have no fixed addresses; keys only)
#   - a reserved static external IP: the host name <ip-with-dashes>.sslip.io and the GitHub secret
#     DEPLOY_HOST stay valid across stop/start. Caddy gets a Let's Encrypt certificate for that name
#   - an Ubuntu 24.04 LTS VM (Shielded VM, no service account: it needs no Google Cloud API) whose first boot
#     runs ../server/cloud-init.yml: the deploy user with the deploy key, Docker, the repository in ~/ltp
#
# Settings (environment variables):
#   GCP_PROJECT        default: the gcloud configuration's project
#   GCP_REGION         default europe-west1
#   GCP_ZONE           default <region>-b
#   GCP_VM_NAME        default ltp-vm
#   GCP_MACHINE_TYPE   default e2-standard-4 (4 vCPU, 16 GB): the recommended host for the demo profile
#                      (containerization/resources.md). The free trial allows 8 vCPUs running at once
#   GCP_DISK_GB        default 30 (balanced persistent disk)
#   GCP_NETWORK        default ltp-net (the subnet is <network>-<region>, 10.10.0.0/24)
#   GCP_SSH_SOURCE     default 0.0.0.0/0; a narrower range only if CD is not used (deploy/gcp/README.md)
#   DEPLOY_USER        default deploy; the Linux user CD signs in as (GitHub secret DEPLOY_USER)
#   SSH_PUBLIC_KEY     default ~/.ssh/ltp_deploy.pub; created with its private key if missing. The private key
#                      becomes the GitHub secret DEPLOY_SSH_KEY
#   REPO_URL           default https://github.com/UndeswardLicht/orchestration-platform.git
set -euo pipefail

GCP_PROJECT="${GCP_PROJECT:-$(gcloud config get-value project 2>/dev/null || true)}"
: "${GCP_PROJECT:?Set GCP_PROJECT to the project id, or run: gcloud config set project <project id>}"
GCP_REGION="${GCP_REGION:-europe-west1}"
GCP_ZONE="${GCP_ZONE:-$GCP_REGION-b}"
GCP_VM_NAME="${GCP_VM_NAME:-ltp-vm}"
GCP_MACHINE_TYPE="${GCP_MACHINE_TYPE:-e2-standard-4}"
GCP_DISK_GB="${GCP_DISK_GB:-30}"
GCP_NETWORK="${GCP_NETWORK:-ltp-net}"
GCP_SSH_SOURCE="${GCP_SSH_SOURCE:-0.0.0.0/0}"
DEPLOY_USER="${DEPLOY_USER:-deploy}"
SSH_PUBLIC_KEY="${SSH_PUBLIC_KEY:-$HOME/.ssh/ltp_deploy.pub}"
REPO_URL="${REPO_URL:-https://github.com/UndeswardLicht/orchestration-platform.git}"

HERE="$(cd "$(dirname "$0")" && pwd)"
SUBNET="$GCP_NETWORK-$GCP_REGION"
ADDRESS="$GCP_VM_NAME-ip"
TAG="ltp-server"
G=(gcloud --project "$GCP_PROJECT" --quiet)

if [[ ! "$DEPLOY_USER" =~ ^[a-z][a-z0-9_-]{0,30}$ ]]; then
    echo "DEPLOY_USER must be a Linux user name: lower-case letters, digits, _ and -, starting with a letter" >&2
    exit 1
fi

if [ ! -f "$SSH_PUBLIC_KEY" ]; then
    echo "Creating the deploy key pair ${SSH_PUBLIC_KEY%.pub} (no passphrase: GitHub Actions uses it)"
    ssh-keygen -t ed25519 -N "" -C "ltp-deploy" -f "${SSH_PUBLIC_KEY%.pub}"
fi

# Runs a "describe" command quietly: true when the resource exists
exists() { "${G[@]}" "$@" >/dev/null 2>&1; }

echo "== Project $GCP_PROJECT: Compute Engine API"
"${G[@]}" services enable compute.googleapis.com

echo "== Network $GCP_NETWORK, subnet $SUBNET"
exists compute networks describe "$GCP_NETWORK" ||
    "${G[@]}" compute networks create "$GCP_NETWORK" --subnet-mode=custom
exists compute networks subnets describe "$SUBNET" --region "$GCP_REGION" ||
    "${G[@]}" compute networks subnets create "$SUBNET" \
        --network "$GCP_NETWORK" --region "$GCP_REGION" --range 10.10.0.0/24

echo "== Firewall: 80 and 443 from anywhere, 22 from $GCP_SSH_SOURCE"
exists compute firewall-rules describe "$GCP_NETWORK-allow-web" ||
    "${G[@]}" compute firewall-rules create "$GCP_NETWORK-allow-web" \
        --network "$GCP_NETWORK" --direction INGRESS --action ALLOW --rules tcp:80,tcp:443 \
        --source-ranges 0.0.0.0/0 --target-tags "$TAG" \
        --description "LTP: Caddy (HTTPS, and HTTP for redirects and Let's Encrypt)"
exists compute firewall-rules describe "$GCP_NETWORK-allow-ssh" ||
    "${G[@]}" compute firewall-rules create "$GCP_NETWORK-allow-ssh" \
        --network "$GCP_NETWORK" --direction INGRESS --action ALLOW --rules tcp:22 \
        --source-ranges "$GCP_SSH_SOURCE" --target-tags "$TAG" \
        --description "LTP: SSH, keys only (CD from GitHub Actions, the author)"

echo "== Static external IP $ADDRESS"
exists compute addresses describe "$ADDRESS" --region "$GCP_REGION" ||
    "${G[@]}" compute addresses create "$ADDRESS" --region "$GCP_REGION" --network-tier PREMIUM
IP="$("${G[@]}" compute addresses describe "$ADDRESS" --region "$GCP_REGION" --format 'value(address)')"
HOST="${IP//./-}.sslip.io"

echo "== VM $GCP_VM_NAME ($GCP_MACHINE_TYPE, Ubuntu 24.04 LTS, $GCP_DISK_GB GB) in $GCP_ZONE"
if exists compute instances describe "$GCP_VM_NAME" --zone "$GCP_ZONE"; then
    echo "   exists, kept (cloud-init ran on its first boot)"
else
    # cloud-init with this repository, user and key filled in; kept only for the gcloud call
    CLOUD_INIT="$(mktemp)"
    trap 'rm -f "$CLOUD_INIT"' EXIT
    PUBLIC_KEY="$(tr -d '\r\n' < "$SSH_PUBLIC_KEY")"
    sed -e "s|__DEPLOY_USER__|$DEPLOY_USER|g" -e "s|__REPO_URL__|$REPO_URL|g" \
        -e "s|__SSH_PUBLIC_KEY__|$PUBLIC_KEY|g" "$HERE/../server/cloud-init.yml" > "$CLOUD_INIT"
    # Git Bash on Windows: gcloud is a Windows program and needs a Windows path inside "user-data=..."
    if command -v cygpath >/dev/null 2>&1; then CLOUD_INIT="$(cygpath -m "$CLOUD_INIT")"; fi
    # OS Login off and project-wide keys blocked: only the key in cloud-init (and keys you add to this VM
    # with gcloud compute ssh) can sign in
    "${G[@]}" compute instances create "$GCP_VM_NAME" \
        --zone "$GCP_ZONE" \
        --machine-type "$GCP_MACHINE_TYPE" \
        --image-family ubuntu-2404-lts-amd64 --image-project ubuntu-os-cloud \
        --boot-disk-size "${GCP_DISK_GB}GB" --boot-disk-type pd-balanced \
        --subnet "$SUBNET" --address "$IP" --network-tier PREMIUM \
        --tags "$TAG" \
        --no-service-account --no-scopes \
        --shielded-secure-boot --shielded-vtpm --shielded-integrity-monitoring \
        --metadata enable-oslogin=FALSE,block-project-ssh-keys=TRUE \
        --metadata-from-file user-data="$CLOUD_INIT"
fi

cat <<EOF

Done. The VM installs Docker and clones the repository now (about 3 minutes; check with
  ssh -i ${SSH_PUBLIC_KEY%.pub} $DEPLOY_USER@$IP cloud-init status --wait
).

Static IP:       $IP
Address:         https://$HOST
GitHub secrets:  DEPLOY_HOST=$IP  DEPLOY_USER=$DEPLOY_USER  DEPLOY_SSH_KEY=<contents of ${SSH_PUBLIC_KEY%.pub}>
GitHub variable: LTP_PUBLIC_URL=https://$HOST
Server setting:  LTP_DOMAIN=$HOST

Next: deploy/server/README.md, step 2 (let the VM pull the images).
EOF
