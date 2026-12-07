#!/bin/sh
# QA environment for manual, API and experiment testing (testing/README.md#environment).
#   sh testing/qa-env.sh up         build the images from this checkout and start the stack (4 workers),
#                                   UI and API on https://localhost:18543 (self-signed certificate);
#                                   the Demo Target is made a verified target (US-21)
#   sh testing/qa-env.sh verify     verify the Demo Target again (after "down"/"up" of the Demo Target alone)
#   sh testing/qa-env.sh password   print the admin password (login "admin")
#   sh testing/qa-env.sh raw DIR    copy the kept k6 outputs (*.json.gz) of all runs to DIR
#   sh testing/qa-env.sh down       stop it and delete its data (the database is in memory anyway)
# Secrets are random, created once in testing/.qa.env (gitignored) from deploy/.env.example.
set -eu
cd "$(dirname "$0")/.."
ENV_FILE=testing/.qa.env
COMPOSE="docker compose --env-file $ENV_FILE -f deploy/docker-compose.yml -f deploy/docker-compose.test.yml -f testing/docker-compose.qa.yml --profile demo"

new_env() {
    umask 077
    new() { openssl rand -hex 24; }
    sed -e "s/^POSTGRES_PASSWORD=.*/POSTGRES_PASSWORD=$(new)/" \
        -e "s/^LTP_DB_MIGRATOR_PASSWORD=.*/LTP_DB_MIGRATOR_PASSWORD=$(new)/" \
        -e "s/^LTP_DB_APP_PASSWORD=.*/LTP_DB_APP_PASSWORD=$(new)/" \
        -e "s/^LTP_DB_READONLY_PASSWORD=.*/LTP_DB_READONLY_PASSWORD=$(new)/" \
        -e "s/^LTP_WORKER_REGISTRATION_TOKEN=.*/LTP_WORKER_REGISTRATION_TOKEN=$(new)/" \
        -e "s/^LTP_ADMIN_PASSWORD=.*/LTP_ADMIN_PASSWORD=$(new)/" \
        -e "s/^DEMO_ADMIN_TOKEN=.*/DEMO_ADMIN_TOKEN=$(new)/" \
        deploy/.env.example > "$ENV_FILE"
    printf 'LTP_VERSION=qa\nLTP_WORKER_REPLICAS=4\n' >> "$ENV_FILE"
}

value() { sed -n "s/^$1=//p" "$ENV_FILE" | tail -1; }

# Runs may load only verified targets (US-21): the smoke container verifies the Demo Target through the real
# flow (deploy/smoke/verify-demo-target.sh). MSYS_NO_PATHCONV: Git Bash must not rewrite the container path.
verify_demo_target() {
    MSYS_NO_PATHCONV=1 $COMPOSE run --rm --no-deps --entrypoint sh smoke /smoke/verify-demo-target.sh
}

case "${1:-}" in
    up)
        [ -f "$ENV_FILE" ] || new_env
        $COMPOSE up -d --build --wait --wait-timeout 300
        verify_demo_target
        echo "QA environment: https://localhost:18543  (admin / $(value LTP_ADMIN_PASSWORD))"
        ;;
    verify) verify_demo_target ;;
    password) value LTP_ADMIN_PASSWORD ;;
    demo-token) value DEMO_ADMIN_TOKEN ;;
    raw)
        mkdir -p "${2:?target folder}"
        # Git Bash on Windows: give Docker a Windows path and keep /k6-io and /out unconverted
        out=$(cd "$2" && { pwd -W 2>/dev/null || pwd; })
        MSYS_NO_PATHCONV=1 docker run --rm -v ltp-qa-k6-io:/k6-io:ro -v "$out:/out" alpine:3.24 \
            sh -c 'cp /k6-io/raw/*.json.gz /out/ && echo "$(ls /out | wc -l) files in the target folder"'
        ;;
    down) $COMPOSE down -v --remove-orphans ;;
    compose) shift; $COMPOSE "$@" ;;
    *) sed -n '2,10p' "$0"; exit 2 ;;
esac
