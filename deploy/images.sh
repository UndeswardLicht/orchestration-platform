#!/usr/bin/env sh
# Build pipeline for the LTP images: build (with timing), list, prune old versions, scan for CVEs.
# Runs on Linux, macOS and Git Bash on Windows; needs Docker Compose 5.6 or newer.
#
#   deploy/images.sh build [--no-cache]   build java-base + all service images, print the time of each
#   deploy/images.sh list                 LTP images with tag, size and age
#   deploy/images.sh prune [KEEP]         delete old LTP image versions, keep the KEEP newest of each
#                                         repository (default 3); images used by a container are kept
#   deploy/images.sh scan                 Trivy scan (HIGH, CRITICAL) of the current images
#
# Images are tagged LTP_VERSION (default "dev", or from deploy/.env). For a versioned build:
#   LTP_VERSION=1.2.0 deploy/images.sh build
set -eu

ROOT=$(cd "$(dirname "$0")/.." && pwd)
COMPOSE="docker compose -f $ROOT/deploy/docker-compose.yml --profile demo --profile build-only"
[ -f "$ROOT/deploy/.env" ] || COMPOSE="$COMPOSE --env-file $ROOT/deploy/.env.example"
# Every image built from this repository carries this label (Dockerfiles and CD); prune touches no other
SOURCE_LABEL="org.opencontainers.image.source=https://github.com/UndeswardLicht/orchestration-platform"
TRIVY_IMAGE="aquasec/trivy:0.76.2"

now() { date +%s; }

cmd_build() {
    no_cache=""
    [ "${1:-}" = "--no-cache" ] && no_cache="--no-cache"
    echo "Building LTP images (tag ${LTP_VERSION:-dev}) ${no_cache}"
    total_start=$(now)
    # java-base first, so its time is not mixed into the first service; the services then reuse it
    for service in java-base control worker demo-target caddy; do
        start=$(now)
        log=$(mktemp)
        # shellcheck disable=SC2086
        if ! $COMPOSE build $no_cache "$service" >"$log" 2>&1; then
            cat "$log" >&2
            rm -f "$log"
            echo "FAILED: $service" >&2
            exit 1
        fi
        rm -f "$log"
        printf '  %-12s %4ss\n' "$service" "$(( $(now) - start ))"
    done
    printf '  %-12s %4ss\n' "total" "$(( $(now) - total_start ))"
    cmd_list
}

cmd_list() {
    docker image ls --filter "label=$SOURCE_LABEL" \
        --format 'table {{.Repository}}\t{{.Tag}}\t{{.Size}}\t{{.CreatedSince}}'
}

cmd_prune() {
    keep="${1:-3}"
    echo "Keeping the $keep newest versions of each LTP image"
    # Newest first; one line per image: repository, tag, id
    docker image ls --filter "label=$SOURCE_LABEL" --format '{{.CreatedAt}}|{{.Repository}}|{{.Tag}}|{{.ID}}' \
        | sort -r \
        | awk -F'|' -v keep="$keep" '$3 != "<none>" { n[$2]++; if (n[$2] > keep) print $2 ":" $3 }' \
        | while read -r ref; do
            if docker image rm "$ref" >/dev/null 2>&1; then
                echo "  removed $ref"
            else
                echo "  kept    $ref (used by a container)"
            fi
        done
    # Untagged leftovers of earlier builds of our images
    docker image prune -f --filter "label=$SOURCE_LABEL" >/dev/null
    cmd_list
}

cmd_scan() {
    for image in $(docker image ls --filter "label=$SOURCE_LABEL" --filter "dangling=false" \
            --format '{{.Repository}}:{{.Tag}}' | sort -u); do
        echo "== $image"
        MSYS_NO_PATHCONV=1 docker run --rm -v //var/run/docker.sock:/var/run/docker.sock \
            -v ltp-trivy-cache:/root/.cache/ "$TRIVY_IMAGE" image --quiet --scanners vuln \
            --severity HIGH,CRITICAL "$image"
    done
}

case "${1:-}" in
    build) shift; cmd_build "$@" ;;
    list) cmd_list ;;
    prune) shift; cmd_prune "$@" ;;
    scan) cmd_scan ;;
    *) sed -n '2,13p' "$0" | sed 's/^# \{0,1\}//'; exit 2 ;;
esac
