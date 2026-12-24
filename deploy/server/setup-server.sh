#!/usr/bin/env bash
# Prepares the LTP production server once (deploy/server/README.md, step 2). Run it on the VM, in the
# repository clone cloud-init made (~/ltp), on any cloud:
#
#   cd ~/ltp && LTP_DOMAIN=<host name> LTP_IMAGE_PREFIX=ghcr.io/<owner>/ltp bash deploy/server/setup-server.sh
#
# It never overwrites: existing secret files and an existing deploy/.env are kept, so running it again is
# safe. What it creates:
#   - deploy/secrets/<name>: one random value per secret (openssl). The folder is open only to this user; the
#     files in it are read-only for everyone, because Compose mounts each file into its containers with the
#     host's permissions and the containers run as other users (ltp = uid 10001, postgres = uid 70).
#     (deploy/secrets/README.md). They never leave the server; the admin password is read from its file.
#   - deploy/.env: only settings, no secrets (docker-compose.prod.yml reads the secrets from the files)
#
# With LTP_VERSION set (e.g. sha-1a2b3c4 or v1.0.0, an image tag CD pushed to GHCR) it also pulls and starts
# that version and checks the public address. Without it, the first push to main after switching CD on
# (README step 4) starts the stack.
#
# Settings (environment variables):
#   LTP_DOMAIN         required; public host name: <ip-with-dashes>.sslip.io on Google Cloud, the VM's DNS
#                      name on Azure, or your own domain
#   LTP_IMAGE_PREFIX   required; ghcr.io/<GitHub owner in lower case>/ltp
#   LTP_VERSION        optional; image tag to start now
#   COMPOSE_PROFILES   default demo: workers and the Demo Target run next to the platform. "worker" for
#                      workers only; empty for the platform alone
#   LTP_WORKER_REPLICAS default 2
set -euo pipefail

: "${LTP_DOMAIN:?Set LTP_DOMAIN to the public host name, e.g. 203-0-113-10.sslip.io}"
: "${LTP_IMAGE_PREFIX:?Set LTP_IMAGE_PREFIX, e.g. ghcr.io/undeswardlicht/ltp}"
COMPOSE_PROFILES="${COMPOSE_PROFILES-demo}"
LTP_WORKER_REPLICAS="${LTP_WORKER_REPLICAS:-2}"

ROOT="$(cd "$(dirname "$0")/../.." && pwd)"
cd "$ROOT"

if ! docker info >/dev/null 2>&1; then
    echo "Docker is not usable by $(id -un). Wait for cloud-init (cloud-init status --wait), then sign in again" >&2
    echo "so the docker group membership applies." >&2
    exit 1
fi

echo "== Secret files in deploy/secrets/"
SECRETS="postgres_password db_migrator_password db_app_password db_readonly_password
         worker_registration_token admin_password demo_admin_token"
# Only this user may open the folder, so nobody else on the server reaches the files in it
chmod 700 deploy/secrets
(
    umask 077
    for name in $SECRETS; do
        file="deploy/secrets/$name"
        if [ -s "$file" ]; then
            echo "   kept     $name"
        else
            rm -f "$file" # an empty file from an earlier run is read-only (below)
            openssl rand -base64 32 | tr -d '\n/+=' > "$file"
            echo "   created  $name"
        fi
        # Readable inside the containers: Compose bind-mounts the file with these permissions, and the
        # services run as their own users (a 0600 file of this user gives them "Permission denied").
        # Applied to kept files too, so running the script again repairs an older server.
        chmod 444 "$file"
    done
)

echo "== Settings in deploy/.env"
if [ -f deploy/.env ]; then
    echo "   kept: deploy/.env exists (edit it by hand; deploy/.env.example lists every setting)"
else
    (
        umask 077
        cat > deploy/.env <<EOF
# Production settings (deploy/server/setup-server.sh). No secrets here: docker-compose.prod.yml reads them
# from deploy/secrets/. Every setting is described in deploy/.env.example.
LTP_DOMAIN=$LTP_DOMAIN
LTP_IMAGE_PREFIX=$LTP_IMAGE_PREFIX
# CD sets the version it deploys (sha-<commit> or v1.2.3); this value is used only by commands typed here
LTP_VERSION=${LTP_VERSION:-}
LTP_ENVIRONMENT=production
COMPOSE_PROFILES=$COMPOSE_PROFILES
LTP_WORKER_REPLICAS=$LTP_WORKER_REPLICAS
LTP_ADMIN_LOGIN=admin
LTP_SECURE_COOKIES=true
POSTGRES_DB=ltp
POSTGRES_USER=ltp
EOF
    )
    echo "   created deploy/.env"
fi

if [ -z "${LTP_VERSION:-}" ]; then
    cat <<EOF

Prepared. The stack starts with the first deployment by CD (README step 4), or by hand:
  LTP_VERSION=sha-<commit> bash deploy/server/setup-server.sh
Admin sign-in: login "admin", password: cat ~/ltp/deploy/secrets/admin_password
EOF
    exit 0
fi

echo "== Start $LTP_IMAGE_PREFIX/*:$LTP_VERSION"
export LTP_VERSION
F="-f deploy/docker-compose.yml -f deploy/docker-compose.prod.yml"
# shellcheck disable=SC2086
docker compose $F pull
# shellcheck disable=SC2086
docker compose $F up -d --no-build --wait --wait-timeout 300

echo "== Check the public address"
sh deploy/smoke/public-check.sh "https://$LTP_DOMAIN"
echo "Admin sign-in: login \"admin\", password: cat ~/ltp/deploy/secrets/admin_password"
