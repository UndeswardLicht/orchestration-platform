#!/bin/sh
# The integration tutorial (guides/tutorial-first-load-test.md) as one script: check the API token,
# create a scenario, start a run on the verified Demo Target, follow it to its end, print the results and
# the run's quality gate (NO_BASELINE for the new scenario: set a baseline, run again, and it is PASS or FAIL).
# Needs curl and jq. Settings come from the environment; nothing secret has a default:
#   LTP_URL         base URL of the stack            (default https://localhost)
#   LTP_TOKEN       an API token (ltp_...) of a DEVELOPER or ADMIN, from the API tokens page (required)
#   LTP_TARGET_URL  a URL on a verified target        (default http://demo-target:8090, the Demo Target)
#   LTP_WORKERS     workers that share the load       (default 1)
#   LTP_INSECURE=1  accept a self-signed certificate  (local and QA stacks)
# Example:  read -rs LTP_TOKEN && LTP_TOKEN=$LTP_TOKEN LTP_INSECURE=1 sh api-docs/examples/first-load-test.sh
set -eu
# Each answer is stored in a variable before jq reads it, so a failed call stops the script (set -e).

URL=${LTP_URL:-https://localhost}
TOKEN=${LTP_TOKEN:?set LTP_TOKEN to an API token: create one on the API tokens page}
TARGET_URL=${LTP_TARGET_URL:-http://demo-target:8090}
WORKERS=${LTP_WORKERS:-1}

work=$(mktemp -d)
trap 'rm -rf "$work"' EXIT
CORRELATION="tutorial-$(date +%s)"

# One call: prints the body; stops with the problem's detail and correlationId on an error status.
# The token goes with every call; no cookie and no CSRF header. curl reads the header from a file, so
# the token never shows up in the process list.
printf 'Authorization: Bearer %s\n' "$TOKEN" > "$work/auth"
call() {
    method=$1 path=$2 body=${3:-}
    set -- -sS ${LTP_INSECURE:+--insecure} -X "$method" -H "@$work/auth" \
        -H "Accept: application/json" -H "X-Correlation-Id: $CORRELATION" \
        -o "$work/body" -w '%{http_code}'
    [ -n "$body" ] && set -- "$@" -H "Content-Type: application/json" --data "$body"
    http_status=$(curl "$@" "$URL$path")
    case $http_status in
        2??) cat "$work/body" ;;
        *)
            echo "$method $path -> HTTP $http_status" >&2
            jq -r '"  \(.detail)\(if .errors then "\n  " + ([.errors[] | "\(.field): \(.message)"] | join("\n  ")) else "" end)\n  correlationId: \(.correlationId)"' \
                "$work/body" >&2 2>/dev/null || cat "$work/body" >&2
            exit 1
            ;;
    esac
}

echo "1. Check the API token"
me=$(call GET /api/v1/auth/me)
printf '%s' "$me" | jq -r '"   token of \(.login), rights: \(.role)"'

echo "2. Check that the target is verified"
host=$(printf '%s' "$TARGET_URL" | sed -E 's#^[a-z]+://([^/:]+).*#\1#')
targets=$(call GET /api/v1/targets)
printf '%s' "$targets" | jq -e --arg h "$host" '.[] | select(.host == $h and .status == "VERIFIED")' > /dev/null \
    || { echo "   $host is not a verified target: add and verify it first (guides/tutorial-first-load-test.md#step-3)" >&2; exit 1; }
echo "   $host is VERIFIED"

echo "3. Create a scenario"
script=$(cat <<'K6'
import http from 'k6/http';
import { check } from 'k6';

export default function () {
  const res = http.get(`${__ENV.BASE_URL}/products`);
  check(res, { 'status is 200': (r) => r.status === 200 });
}
K6
)
scenario=$(call POST /api/v1/scenarios \
    "$(jq -n --arg n "Tutorial $(date +%Y-%m-%dT%H:%M:%S)" --arg s "$script" \
        '{name: $n, description: "Created by api-docs/examples/first-load-test.sh", script: $s}')")
scenario_id=$(printf '%s' "$scenario" | jq -r .id)
echo "   scenario $scenario_id, version $(printf '%s' "$scenario" | jq -r .latestVersion)"

echo "4. Check for free workers"
workers=$(call GET /api/v1/workers)
free=$(printf '%s' "$workers" | jq '[.[] | select(.status == "ONLINE")] | length')
echo "   $free free, $WORKERS needed"
[ "$free" -ge "$WORKERS" ] || { echo "   not enough free workers: start more or wait for a run to end" >&2; exit 1; }

echo "5. Start a run: 20 requests/s for 30 s"
started=$(call POST /api/v1/runs "$(jq -n --argjson s "$scenario_id" --arg t "$TARGET_URL" --argjson w "$WORKERS" \
    '{scenarioId: $s, targetUrl: $t, workers: $w, durationSec: 30,
      profile: {type: "constant-arrival-rate", rate: 20, preAllocatedVus: 5, maxVus: 10}}')")
run_id=$(printf '%s' "$started" | jq -r .runId)
echo "   run $run_id is QUEUED"

echo "6. Follow the run until it ends"
while :; do
    details=$(call GET "/api/v1/runs/$run_id")
    run_status=$(printf '%s' "$details" | jq -r .run.status)
    printf '   %s  %s\n' "$(date +%H:%M:%S)" "$run_status"
    case $run_status in COMPLETED | FAILED | CANCELLED) break ;; esac
    sleep 5
done

echo "7. Results"
printf '%s' "$details" | jq -r '"   started by \(.run.startedBy), source \(.run.source) (API: with a token)"'
printf '%s' "$details" | jq -r '
    if .summary == null then "   no metrics: \(.run.failureReason // "the run produced no data")"
    else .summary | "   requests \(.requests), failed \(.failed), \(.rps * 10 | round / 10) req/s, p95 \(.p95 | round) ms, p99 \(.p99 | round) ms" end'
metrics=$(call GET "/api/v1/runs/$run_id/metrics")
seconds=$(printf '%s' "$metrics" | jq length)
echo "   $seconds cluster seconds in GET /api/v1/runs/$run_id/metrics"

echo "8. Quality gate (what a CI pipeline asks; scripts/ltp-gate.sh turns it into an exit code)"
tries=0
while :; do
    gate=$(call GET "/api/v1/runs/$run_id/gate")
    [ "$(printf '%s' "$gate" | jq -r .gate)" != PENDING ] || [ "$tries" -ge 15 ] && break
    tries=$((tries + 1))
    sleep 2
done
printf '%s' "$gate" | jq -r '"   \(.gate): \(.reason)", (.violatedRules[] | "   broken: \(.condition), actual \(.actual)"), "   \(.runUrl)"'

echo "Done. Correlation ID of every call: $CORRELATION"
[ "$run_status" = COMPLETED ]
