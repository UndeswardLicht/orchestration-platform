#!/usr/bin/env bash
# The machines of the KPI-3 experiment on Google Cloud: the Demo Target and every worker on a VM of its own,
# next to the platform VM that create-vm.sh made (testing/experiments/runbook-vms.md has the whole procedure).
#
#   GCP_PROJECT=<project id> bash deploy/gcp/experiment-vms.sh create    network rules and the VMs
#   GCP_PROJECT=<project id> bash deploy/gcp/experiment-vms.sh connect   start the parts and join them to the platform;
#                                                                        writes testing/experiments/site.toml
#   GCP_PROJECT=<project id> bash deploy/gcp/experiment-vms.sh status    what exists and what is running
#   GCP_PROJECT=<project id> bash deploy/gcp/experiment-vms.sh delete    remove the VMs and rules, put the platform back
#
# Every command can be repeated. The VMs cost about $0.30 per hour together and delete themselves after
# EXPERIMENT_HOURS if "delete" is forgotten; the platform VM is never created, resized or deleted here.
# "connect" changes the running platform until "delete": the Control Service also listens on the VM's private
# address, and the platform VM's own workers and Demo Target are stopped, so that they take no part.
# Switch CD off meanwhile (GitHub variable LTP_DEPLOY_ENABLED=false): a deployment would undo this.
#
# Settings (environment variables): GCP_PROJECT, GCP_REGION, GCP_ZONE, GCP_VM_NAME, GCP_NETWORK, GCP_SSH_SOURCE,
# DEPLOY_USER, SSH_PUBLIC_KEY, REPO_URL as in create-vm.sh, and
#   WORKERS                default 4; one n1-standard-1 VM (1 vCPU) each
#   WORKER_MACHINE_TYPE    default n1-standard-1
#   TARGET_MACHINE_TYPE    default e2-standard-2 (2 vCPU)
#   MAX_VCPUS              default 8: what the free trial lets run at once, the platform VM included
#   EXPERIMENT_HOURS       default 12
set -euo pipefail

COMMAND="${1:-}"
case "$COMMAND" in
    create | connect | status | delete) ;;
    *) sed -n '2,9p' "$0"; exit 2 ;;
esac

GCP_PROJECT="${GCP_PROJECT:-$(gcloud config get-value project 2>/dev/null || true)}"
: "${GCP_PROJECT:?Set GCP_PROJECT to the project id, or run: gcloud config set project <project id>}"
GCP_REGION="${GCP_REGION:-europe-west1}"
GCP_ZONE="${GCP_ZONE:-$GCP_REGION-b}"
GCP_VM_NAME="${GCP_VM_NAME:-ltp-vm}"
GCP_NETWORK="${GCP_NETWORK:-ltp-net}"
GCP_SSH_SOURCE="${GCP_SSH_SOURCE:-0.0.0.0/0}"
DEPLOY_USER="${DEPLOY_USER:-deploy}"
SSH_PUBLIC_KEY="${SSH_PUBLIC_KEY:-$HOME/.ssh/ltp_deploy.pub}"
REPO_URL="${REPO_URL:-https://github.com/UndeswardLicht/orchestration-platform.git}"
WORKERS="${WORKERS:-4}"
WORKER_MACHINE_TYPE="${WORKER_MACHINE_TYPE:-n1-standard-1}"
TARGET_MACHINE_TYPE="${TARGET_MACHINE_TYPE:-e2-standard-2}"
MAX_VCPUS="${MAX_VCPUS:-8}"
EXPERIMENT_HOURS="${EXPERIMENT_HOURS:-12}"

HERE="$(cd "$(dirname "$0")" && pwd)"
ROOT="$(cd "$HERE/../.." && pwd)"
SITE="$ROOT/testing/experiments/site.toml"
SUBNET="$GCP_NETWORK-$GCP_REGION"
TAG=ltp-experiment
TARGET_VM=ltp-exp-target
# The deploy key signs in, as on the platform VM. New VMs may get an address another one had, so their host keys
# go into a file of their own that "create" starts afresh
KNOWN_HOSTS="$HOME/.ssh/ltp_experiment_known_hosts"
SSH_KEY="${SSH_PUBLIC_KEY%.pub}"
# Git Bash on Windows: C:/… paths, which every ssh there understands (kpi.py may find Windows' own)
if command -v cygpath >/dev/null 2>&1; then SSH_KEY="$(cygpath -m "$SSH_KEY")"; KNOWN_HOSTS="$(cygpath -m "$KNOWN_HOSTS")"; fi
SSH=(ssh -i "$SSH_KEY" -o BatchMode=yes -o ConnectTimeout=10 -o StrictHostKeyChecking=accept-new -o "UserKnownHostsFile=$KNOWN_HOSTS")
G=(gcloud --project "$GCP_PROJECT" --quiet)

exists() { "${G[@]}" "$@" >/dev/null 2>&1; }
fail() { echo "ERROR: $*" >&2; exit 1; }
instance() { "${G[@]}" compute instances describe "$1" --zone "$GCP_ZONE" --format "value($2)" | tr -d '\r'; }
private_ip() { instance "$1" 'networkInterfaces[0].networkIP'; }
public_ip() { instance "$1" 'networkInterfaces[0].accessConfigs[0].natIP'; }
vcpus() { "${G[@]}" compute machine-types describe "$1" --zone "$GCP_ZONE" --format 'value(guestCpus)' | tr -d '\r'; }
on() { local host="$1"; shift; "${SSH[@]}" "$DEPLOY_USER@$host" "$@"; }
worker_vms() { local i; for ((i = 1; i <= WORKERS; i++)); do echo "ltp-exp-worker-$i"; done; }
# The experiment VMs that exist, found by their label (also those of an earlier call with more WORKERS)
experiment_vms() { "${G[@]}" compute instances list --filter "labels.purpose=$TAG" --format 'value(name)' | tr -d '\r'; }

create_vm() {
    local name="$1" type="$2"
    if exists compute instances describe "$name" --zone "$GCP_ZONE"; then
        echo "   $name exists, kept"
        return
    fi
    "${G[@]}" compute instances create "$name" \
        --zone "$GCP_ZONE" \
        --machine-type "$type" \
        --image-family ubuntu-2404-lts-amd64 --image-project ubuntu-os-cloud \
        --boot-disk-size 20GB --boot-disk-type pd-balanced \
        --subnet "$SUBNET" --tags "$TAG" --labels "purpose=$TAG" \
        --no-service-account --no-scopes \
        --shielded-secure-boot --shielded-vtpm --shielded-integrity-monitoring \
        --max-run-duration "${EXPERIMENT_HOURS}h" --instance-termination-action DELETE \
        --metadata enable-oslogin=FALSE,block-project-ssh-keys=TRUE \
        --metadata-from-file user-data="$CLOUD_INIT"
}

create() {
    [ -f "$SSH_PUBLIC_KEY" ] || fail "$SSH_PUBLIC_KEY not found: create-vm.sh makes the deploy key"
    exists compute instances describe "$GCP_VM_NAME" --zone "$GCP_ZONE" || fail "no platform VM $GCP_VM_NAME: run create-vm.sh first"

    echo "== vCPUs: at most $MAX_VCPUS at once"
    local platform_type total
    platform_type="$(instance "$GCP_VM_NAME" machineType)"
    platform_type="${platform_type##*/}"
    total=$(($(vcpus "$platform_type") + $(vcpus "$TARGET_MACHINE_TYPE") + WORKERS * $(vcpus "$WORKER_MACHINE_TYPE")))
    if [ "$total" -gt "$MAX_VCPUS" ]; then
        cat >&2 <<EOF
ERROR: platform ($platform_type) + Demo Target ($TARGET_MACHINE_TYPE) + $WORKERS workers ($WORKER_MACHINE_TYPE) need $total vCPUs.
Make the platform VM smaller for the experiment (the site is down for about 2 minutes), or use fewer WORKERS:
  gcloud compute instances stop $GCP_VM_NAME --zone $GCP_ZONE
  gcloud compute instances set-machine-type $GCP_VM_NAME --zone $GCP_ZONE --machine-type e2-standard-2
  gcloud compute instances start $GCP_VM_NAME --zone $GCP_ZONE
EOF
        exit 1
    fi
    echo "   $total: platform $platform_type, Demo Target $TARGET_MACHINE_TYPE, $WORKERS × $WORKER_MACHINE_TYPE"

    echo "== Firewall: 80, 8080 and 8090 inside the network only; 22 from $GCP_SSH_SOURCE"
    exists compute firewall-rules describe "$GCP_NETWORK-allow-experiment" ||
        "${G[@]}" compute firewall-rules create "$GCP_NETWORK-allow-experiment" \
            --network "$GCP_NETWORK" --direction INGRESS --action ALLOW --rules tcp:80,tcp:8080,tcp:8090 \
            --source-ranges 10.10.0.0/24 --target-tags "$TAG,ltp-server" \
            --description "LTP KPI-3 experiment: workers to the Control Service and the Demo Target"
    exists compute firewall-rules describe "$GCP_NETWORK-allow-experiment-ssh" ||
        "${G[@]}" compute firewall-rules create "$GCP_NETWORK-allow-experiment-ssh" \
            --network "$GCP_NETWORK" --direction INGRESS --action ALLOW --rules tcp:22 \
            --source-ranges "$GCP_SSH_SOURCE" --target-tags "$TAG" \
            --description "LTP KPI-3 experiment: SSH, keys only"

    echo "== VMs (they delete themselves after $EXPERIMENT_HOURS h)"
    # The same first boot as the platform VM: deploy user with the deploy key, Docker, the repository in ~/ltp
    CLOUD_INIT="$(mktemp)"
    trap 'rm -f "$CLOUD_INIT"' EXIT
    sed -e "s|__DEPLOY_USER__|$DEPLOY_USER|g" -e "s|__REPO_URL__|$REPO_URL|g" \
        -e "s|__SSH_PUBLIC_KEY__|$(tr -d '\r\n' < "$SSH_PUBLIC_KEY")|g" "$HERE/../server/cloud-init.yml" > "$CLOUD_INIT"
    # Git Bash on Windows: gcloud needs a Windows path inside "user-data=..."
    if command -v cygpath >/dev/null 2>&1; then CLOUD_INIT="$(cygpath -m "$CLOUD_INIT")"; fi
    rm -f "$KNOWN_HOSTS"
    create_vm "$TARGET_VM" "$TARGET_MACHINE_TYPE"
    local vm
    for vm in $(worker_vms); do create_vm "$vm" "$WORKER_MACHINE_TYPE"; done
    echo
    echo "Done. Their first boot takes about 3 minutes; then: bash deploy/gcp/experiment-vms.sh connect"
}

# Compose with the files of a server plus the experiment's; settings come from deploy/.env on that machine
F="-f deploy/docker-compose.yml -f deploy/docker-compose.prod.yml"
FX="$F -f deploy/docker-compose.experiment.yml"

# Puts the platform's commit and its settings on an experiment VM:  prepare <vm> <private ip>
prepare() {
    local vm="$1" private="$2" host
    host="$(public_ip "$vm")"
    echo "   $vm: waiting for its first boot"
    local try
    for try in $(seq 1 40); do
        if on "$host" "cloud-init status --wait >/dev/null 2>&1; docker info >/dev/null 2>&1" 2>/dev/null; then break; fi
        [ "$try" -lt 40 ] || fail "$vm is not ready after 7 minutes: gcloud compute instances get-serial-port-output $vm"
        sleep 10
    done
    on "$host" "set -e; cd ltp; git fetch -q origin; git checkout -q $COMMIT; chmod 700 deploy/secrets; umask 077; cat > deploy/.env" <<EOF
LTP_IMAGE_PREFIX=$IMAGE_PREFIX
LTP_VERSION=$VERSION
LTP_ENVIRONMENT=experiment
LTP_PRIVATE_IP=$private
LTP_CONTROL_URL=http://$PLATFORM_PRIVATE:8080
LTP_WORKER_REPLICAS=1
EOF
}

connect() {
    local platform image target_private target_host vm host
    platform="$(public_ip "$GCP_VM_NAME")"
    PLATFORM_PRIVATE="$(private_ip "$GCP_VM_NAME")"
    [ -n "$platform" ] || fail "$GCP_VM_NAME has no public address: is it running?"

    echo "== Platform $GCP_VM_NAME"
    # The same version everywhere: what the platform runs now
    image="$(on "$platform" "docker inspect --format '{{.Config.Image}}' ltp-control-1")"
    VERSION="${image##*:}"
    IMAGE_PREFIX="${image%/control:*}"
    COMMIT="$(on "$platform" "git -C ltp rev-parse HEAD")"
    echo "   version $VERSION, commit ${COMMIT:0:7}"
    on "$platform" "test -f ltp/deploy/docker-compose.experiment.yml" || fail "the platform's version is older than docker-compose.experiment.yml: deploy a newer one first"

    # Every machine is prepared before the platform changes, so a VM that does not come up changes nothing there
    target_private="$(private_ip "$TARGET_VM")"
    prepare "$TARGET_VM" "$target_private"
    for vm in $(worker_vms); do prepare "$vm" "$(private_ip "$vm")"; done

    echo "== Platform: Control Service on $PLATFORM_PRIVATE:8080; its own workers and Demo Target stopped"
    on "$platform" "set -e; cd ltp; export LTP_VERSION=$VERSION LTP_PRIVATE_IP=$PLATFORM_PRIVATE
        docker compose $FX stop worker demo-target
        docker compose $FX up -d --no-build --no-deps --wait --wait-timeout 180 control"

    echo "== Demo Target on $target_private"
    target_host="$(public_ip "$TARGET_VM")"
    on "$target_host" "set -e; cd ltp
        [ -s deploy/secrets/demo_admin_token ] || openssl rand -hex 24 > deploy/secrets/demo_admin_token
        chmod 444 deploy/secrets/demo_admin_token
        docker compose $FX pull -q demo-target
        docker compose $FX up -d --no-build --no-deps --wait --wait-timeout 180 demo-target"

    for vm in $(worker_vms); do
        echo "== $vm"
        host="$(public_ip "$vm")"
        # The registration token goes from the platform to the worker through this pipe: not shown, not stored here
        on "$platform" "cat ltp/deploy/secrets/worker_registration_token" |
            on "$host" "set -e; cd ltp; rm -f deploy/secrets/worker_registration_token; cat > deploy/secrets/worker_registration_token; chmod 444 deploy/secrets/worker_registration_token"
        on "$host" "set -e; cd ltp
            docker compose $FX pull -q worker socket-proxy
            docker pull -q grafana/k6:2.4.0 >/dev/null
            # Compose creates a network only for a service it starts, and here none of them is in k6's
            docker network inspect ltp-k6 >/dev/null 2>&1 || docker network create ltp-k6 >/dev/null
            docker compose $FX up -d --no-build --no-deps --wait --wait-timeout 180 socket-proxy worker"
    done

    write_site "$platform" "$target_private" "$target_host"
    cat <<EOF

Connected. Site file: testing/experiments/site.toml
Next: python testing/experiments/kpi.py kpi3 --site testing/experiments/site.toml
Afterwards: bash deploy/gcp/experiment-vms.sh delete
EOF
}

# A TOML array of the ssh command line plus further words
toml_ssh() {
    local host="$1" word out=""
    shift
    for word in "${SSH[@]}" "$DEPLOY_USER@$host" "$@"; do out+="\"$word\", "; done
    echo "[${out%, }]"
}

write_site() {
    local platform="$1" target_private="$2" target_host="$3" vm domain
    domain="$(on "$platform" "sed -n 's/^LTP_DOMAIN=//p' ltp/deploy/.env" | tail -1)"
    {
        echo "# Written by deploy/gcp/experiment-vms.sh connect; not committed. Holds addresses, no secret"
        echo "name = \"Google Cloud $GCP_ZONE: Demo Target $TARGET_MACHINE_TYPE, $WORKERS workers $WORKER_MACHINE_TYPE, each on its own VM\""
        echo "base_url = \"https://$domain\""
        echo "verify_tls = true"
        echo "password_command = $(toml_ssh "$platform" "cat ltp/deploy/secrets/admin_password")"
        echo
        echo "[target]"
        echo "url = \"http://$target_private:8090\""
        echo "docker = $(toml_ssh "$target_host" docker)"
        echo "container = \"ltp-demo-target-1\""
        for vm in $(worker_vms); do
            echo
            echo "[[workers]] # $vm"
            echo "docker = $(toml_ssh "$(public_ip "$vm")" docker)"
        done
    } > "$SITE"
}

status() {
    "${G[@]}" compute instances list --filter "labels.purpose=$TAG OR name=$GCP_VM_NAME" \
        --format 'table(name, machineType.basename(), status, networkInterfaces[0].networkIP, networkInterfaces[0].accessConfigs[0].natIP, creationTimestamp)'
}

delete() {
    local vms platform rule image
    vms="$(experiment_vms)"
    echo "== VMs: ${vms:-none}" | tr '\n' ' '
    echo
    # shellcheck disable=SC2086 # one word per VM
    [ -z "$vms" ] || "${G[@]}" compute instances delete $vms --zone "$GCP_ZONE"
    for rule in "$GCP_NETWORK-allow-experiment" "$GCP_NETWORK-allow-experiment-ssh"; do
        if exists compute firewall-rules describe "$rule"; then
            echo "== Firewall rule $rule"
            "${G[@]}" compute firewall-rules delete "$rule"
        fi
    done
    rm -f "$SITE" "$KNOWN_HOSTS"

    echo "== Platform: back to its own workers and Demo Target, port 8080 closed"
    platform="$(public_ip "$GCP_VM_NAME")"
    [ -n "$platform" ] || fail "$GCP_VM_NAME is not running: start it and run delete again"
    image="$(on "$platform" "docker inspect --format '{{.Config.Image}}' ltp-control-1")"
    on "$platform" "set -e; cd ltp; export LTP_VERSION=${image##*:}
        docker compose $F up -d --no-build --wait --wait-timeout 300"
    echo
    echo "Done. Now, if you changed them: the platform VM's machine type (README.md, Operating it) and LTP_DEPLOY_ENABLED=true."
}

"$COMMAND"
