#!/bin/sh
# The integration tutorial (guides/tutorial-first-load-test.md) as one script: sign in, create a
# scenario, start a run on the verified Demo Target, follow it to its end and print the results.
# Needs curl and jq. Settings come from the environment; nothing secret has a default:
#   LTP_URL         base URL of the stack            (default https://localhost)
#   LTP_LOGIN       a DEVELOPER or ADMIN login        (default admin)
#   LTP_PASSWORD    its password                      (required)
#   LTP_TARGET_URL  a URL on a verified target        (default http://demo-target:8090, the Demo Target)
#   LTP_WORKERS     workers that share the load       (default 1)
#   LTP_INSECURE=1  accept a self-signed certificate  (local and QA stacks)
# Example:  LTP_PASSWORD=... LTP_INSECURE=1 sh api-docs/examples/first-load-test.sh
set -eu
# Each answer is stored in a variable before jq reads it, so a failed call stops the script (set -e).

URL=${LTP_URL:-https://localhost}
LOGIN=${LTP_LOGIN:-admin}
PASSWORD=${LTP_PASSWORD:?set LTP_PASSWORD to the password of $LOGIN}
TARGET_URL=${LTP_TARGET_URL:-http://demo-target:8090}
WORKERS=${LTP_WORKERS:-1}

work=$(mktemp -d)
trap 'rm -rf "$work"' EXIT
jar="$work/cookies"
CORRELATION="tutorial-$(date +%s)"

# One call: prints the body; stops with the problem's detail and correlationId on an error status.
# Changes send the CSRF token: the value of the XSRF-TOKEN cookie in the X-XSRF-TOKEN header.
call() {
    method=$1 path=$2 body=${3:-}
    csrf=$(awk '$6 == "XSRF-TOKEN" { print $7 }' "$jar" 2>/dev/null | tail -1 || true)
    set -- -sS ${LTP_INSECURE:+--insecure} -b "$jar" -c "$jar" -X "$method" \
        -H "Accept: application/json" -H "X-Correlation-Id: $CORRELATION" \
        -o "$work/body" -w '%{http_code}'
    [ -n "$csrf" ] && set -- "$@" -H "X-XSRF-TOKEN: $csrf"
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

echo "1. Get a CSRF token and sign in as $LOGIN"
call GET /api/v1/auth/csrf > /dev/null
me=$(call POST /api/v1/auth/login "$(jq -n --arg l "$LOGIN" --arg p "$PASSWORD" '{login: $l, password: $p}')")
printf '%s' "$me" | jq -r '"   signed in: \(.login) (\(.role))"'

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
printf '%s' "$details" | jq -r '
    if .summary == null then "   no metrics: \(.run.failureReason // "the run produced no data")"
    else .summary | "   requests \(.requests), failed \(.failed), \(.rps * 10 | round / 10) req/s, p95 \(.p95 | round) ms, p99 \(.p99 | round) ms" end'
metrics=$(call GET "/api/v1/runs/$run_id/metrics")
seconds=$(printf '%s' "$metrics" | jq length)
echo "   $seconds cluster seconds in GET /api/v1/runs/$run_id/metrics"

call POST /api/v1/auth/logout > /dev/null
echo "Signed out. Correlation ID of every call: $CORRELATION"
[ "$run_status" = COMPLETED ]
