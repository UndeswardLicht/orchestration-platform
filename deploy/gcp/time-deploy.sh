#!/usr/bin/env bash
# NFR-09: how long does the complete stack need on a new VM? (target: at most 15 minutes)
#
#   bash deploy/gcp/time-deploy.sh                   create the VM, install, start, check; prints the time of each step
#   bash deploy/gcp/time-deploy.sh remove            delete the VM and its address again
#
# It runs the documented steps and nothing else: create-vm.sh, cloud-init, setup-server.sh with LTP_VERSION (which ends
# with the public check). The clock starts before create-vm.sh and stops after the last PASS. The network, the firewall
# rules and the deploy key of the production VM are used again, so they are not part of the time.
#
# A VM costs money or trial credit from its creation until "remove". It needs 4 vCPUs: with the production VM that is the
# whole limit of the free trial (8), so no other VM may run.
#
# Settings (environment variables), besides those of create-vm.sh:
#   GCP_VM_NAME   default ltp-timing. ltp-vm, the production host, is refused
#   LTP_VERSION   default: the image of the newest commit on origin/main. The VM clones main, so push first
#   RESULT_FILE   default testing/experiments/results/nfr09.json
set -euo pipefail

export GCP_VM_NAME="${GCP_VM_NAME:-ltp-timing}"
GCP_PROJECT="${GCP_PROJECT:-$(gcloud config get-value project 2>/dev/null || true)}"
export GCP_PROJECT="${GCP_PROJECT:?Set GCP_PROJECT to the project id, or run: gcloud config set project <project id>}"
export GCP_REGION="${GCP_REGION:-europe-west1}"
export GCP_ZONE="${GCP_ZONE:-$GCP_REGION-b}"
export GCP_MACHINE_TYPE="${GCP_MACHINE_TYPE:-e2-standard-4}"
export DEPLOY_USER="${DEPLOY_USER:-deploy}"
export SSH_PUBLIC_KEY="${SSH_PUBLIC_KEY:-$HOME/.ssh/ltp_deploy.pub}"
LIMIT_SEC=900

HERE="$(cd "$(dirname "$0")" && pwd)"
ROOT="$(cd "$HERE/../.." && pwd)"
RESULT_FILE="${RESULT_FILE:-$ROOT/testing/experiments/results/nfr09.json}"
G=(gcloud --project "$GCP_PROJECT" --quiet)

if [ "$GCP_VM_NAME" = ltp-vm ]; then
    echo "ltp-vm is the production host: this script creates and deletes its own VM only" >&2
    exit 1
fi
exists() { "${G[@]}" "$@" >/dev/null 2>&1; }

if [ "${1:-}" = remove ]; then
    if exists compute instances describe "$GCP_VM_NAME" --zone "$GCP_ZONE"; then
        "${G[@]}" compute instances delete "$GCP_VM_NAME" --zone "$GCP_ZONE"
    fi
    if exists compute addresses describe "$GCP_VM_NAME-ip" --region "$GCP_REGION"; then
        "${G[@]}" compute addresses delete "$GCP_VM_NAME-ip" --region "$GCP_REGION"
    fi
    echo "Left in the project (only the production VM and its address should be here):"
    "${G[@]}" compute instances list --format 'table(name,zone.basename(),status)'
    "${G[@]}" compute addresses list --format 'table(name,region.basename(),status)'
    exit 0
elif [ -n "${1:-}" ]; then
    echo "Usage: time-deploy.sh [remove]" >&2
    exit 1
fi

if exists compute instances describe "$GCP_VM_NAME" --zone "$GCP_ZONE"; then
    echo "The VM $GCP_VM_NAME exists already, so it is not a fresh one. First: bash deploy/gcp/time-deploy.sh remove" >&2
    exit 1
fi
if [ -z "${LTP_VERSION:-}" ]; then
    COMMIT="$(git -C "$ROOT" ls-remote origin refs/heads/main | cut -c1-7)"
    LTP_VERSION="sha-${COMMIT:?cannot read origin/main}"
fi
echo "Version $LTP_VERSION on a new $GCP_MACHINE_TYPE in $GCP_ZONE"

KNOWN_HOSTS="$(mktemp)" # a new VM can get an address that an older one had
trap 'rm -f "$KNOWN_HOSTS"' EXIT
on_vm() {
    ssh -i "${SSH_PUBLIC_KEY%.pub}" -o IdentitiesOnly=yes -o BatchMode=yes -o ConnectTimeout=5 -o ServerAliveInterval=15 \
        -o StrictHostKeyChecking=accept-new -o UserKnownHostsFile="$KNOWN_HOSTS" -o LogLevel=ERROR "$DEPLOY_USER@$IP" "$@"
}
STARTED_AT="$(date -u +%Y-%m-%dT%H:%M:%SZ)"
SECONDS=0 # bash counts from here
LAST=0
STEPS=""
step_done() {
    printf '\n## %-34s %4d s   (%d s since the start)\n\n' "$1" "$((SECONDS - LAST))" "$SECONDS"
    STEPS="$STEPS${STEPS:+, }{\"step\": \"$1\", \"sec\": $((SECONDS - LAST))}"
    LAST=$SECONDS
}

bash "$HERE/create-vm.sh"
IP="$("${G[@]}" compute addresses describe "$GCP_VM_NAME-ip" --region "$GCP_REGION" --format 'value(address)')"
HOST="${IP//./-}.sslip.io"
step_done "VM created"

until on_vm true 2>/dev/null; do
    if [ "$SECONDS" -gt "$LIMIT_SEC" ]; then echo "No SSH after $SECONDS s" >&2; exit 1; fi
    sleep 3
done
# 2 = finished with warnings that do no harm; the next step fails if Docker or the clone is missing
on_vm cloud-init status --wait || [ $? -eq 2 ]
step_done "Docker and the repository installed"

# A new sign-in, so the docker group applies
on_vm "cd ~/ltp && LTP_DOMAIN=$HOST LTP_IMAGE_PREFIX=ghcr.io/undeswardlicht/ltp LTP_VERSION=$LTP_VERSION bash deploy/server/setup-server.sh"
step_done "Stack started and checked"

TOTAL=$SECONDS
MET=$([ "$TOTAL" -le "$LIMIT_SEC" ] && echo true || echo false)
cat > "$RESULT_FILE" <<JSON
{
 "startedAt": "$STARTED_AT",
 "version": "$LTP_VERSION",
 "machine": "$GCP_MACHINE_TYPE",
 "zone": "$GCP_ZONE",
 "steps": [$STEPS],
 "totalSec": $TOTAL,
 "limitSec": $LIMIT_SEC,
 "met": $MET
}
JSON
cat <<EOT
NFR-09: $((TOTAL / 60)) min $((TOTAL % 60)) s (target: at most 15 min), written to $RESULT_FILE

Now one test run in the browser: https://$HOST, user admin, password:
  ssh -i ${SSH_PUBLIC_KEY%.pub} $DEPLOY_USER@$IP cat ltp/deploy/secrets/admin_password
Then delete the VM, it costs credit until then:
  bash deploy/gcp/time-deploy.sh remove
EOT
