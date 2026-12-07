#!/bin/sh
# Smoke test of a running LTP stack, from inside its Compose project (docker-compose.test.yml runs it in
# the "smoke" container). Exit code 0 = every check passed; the first failing check stops with 1.
#
# It goes through Caddy exactly like a browser (HTTPS, https://localhost), then signs in as the admin
# (password from the Docker secret), waits for the workers, makes the Demo Target a verified target (US-21,
# verify-demo-target.sh), and runs a 10-second load test against it until it is COMPLETED.
#   SMOKE_WORKERS  workers that must be ONLINE (default 2); 0 skips the worker and run checks
set -eu

EXPECTED_WORKERS="${SMOKE_WORKERS:-2}"
ADMIN_LOGIN="${LTP_ADMIN_LOGIN:-admin}"
ADMIN_PASSWORD="$(cat /run/secrets/LTP_ADMIN_PASSWORD)"
JAR=/tmp/cookies
# The stack's certificate is for "localhost": connect to the caddy container but keep that name (TLS, Host)
CURL="curl -sS -k --max-time 10 --connect-to localhost:443:caddy:443 --connect-to localhost:80:caddy:80 -b $JAR -c $JAR"
BASE=https://localhost

pass() { echo "PASS  $1"; }
fail() { echo "FAIL  $1"; exit 1; }
# status <method> <path> → HTTP status code
status() { $CURL -o /dev/null -w '%{http_code}' -X "$1" -H "X-XSRF-TOKEN: $(xsrf)" "$BASE$2"; }
xsrf() { [ -f $JAR ] && awk '$6 == "XSRF-TOKEN" { print $7 }' $JAR | tail -1 || true; }
expect() { [ "$2" = "$3" ] && pass "$1 ($3)" || fail "$1: expected $2, got $3"; }
json() { $CURL -H "Content-Type: application/json" -H "X-XSRF-TOKEN: $(xsrf)" "$@"; }

echo "== Public entry point (Caddy)"
expect "HTTP redirects to HTTPS" 308 "$($CURL -o /dev/null -w '%{http_code}' http://localhost/)"
expect "UI over HTTPS" 200 "$(status GET /)"
$CURL "$BASE/" | grep -q '<div id="root">' && pass "UI page is the React app" || fail "UI page is not the React app"
expect "Health through the proxy" 200 "$(status GET /actuator/health)"
expect "OpenAPI document" 200 "$(status GET /v3/api-docs)"
expect "API refuses anonymous calls" 401 "$(status GET /api/v1/scenarios)"
expect "Worker protocol hidden from outside" 404 "$(status GET /internal/v1/workers)"

echo "== Sign-in"
status GET /api/v1/auth/csrf >/dev/null
expect "Admin signs in" 200 "$($CURL -o /dev/null -w '%{http_code}' -H 'Content-Type: application/json' \
    -H "X-XSRF-TOKEN: $(xsrf)" -d "{\"login\":\"$ADMIN_LOGIN\",\"password\":\"$ADMIN_PASSWORD\"}" "$BASE/api/v1/auth/login")"
status GET /api/v1/auth/csrf >/dev/null
expect "Signed-in API call" 200 "$(status GET /api/v1/scenarios)"

if [ "$EXPECTED_WORKERS" -gt 0 ]; then
    echo "== Workers"
    online=0
    for _ in $(seq 1 30); do
        online=$(json "$BASE/api/v1/workers" | grep -o '"status":"ONLINE"' | wc -l | tr -d ' ')
        [ "$online" -ge "$EXPECTED_WORKERS" ] && break
        sleep 2
    done
    [ "$online" -ge "$EXPECTED_WORKERS" ] && pass "$online workers ONLINE" || fail "only $online of $EXPECTED_WORKERS workers ONLINE"

    echo "== Target ownership (US-21)"
    sh "$(dirname "$0")/verify-demo-target.sh"

    echo "== Load test (10 s, $EXPECTED_WORKERS workers, Demo Target)"
    scenario=$(json -d "{\"name\":\"Smoke $(date +%s)\",\"script\":\"import http from 'k6/http';\\nexport default function () {\\n  http.get(__ENV.BASE_URL + '/products');\\n}\\n\"}" \
        "$BASE/api/v1/scenarios" | grep -o '"id":[0-9]*' | head -1 | cut -d: -f2)
    [ -n "$scenario" ] && pass "Scenario $scenario created" || fail "Scenario not created"
    expect "Run against a host that is not a verified target refused" 400 "$(json -o /dev/null -w '%{http_code}' \
        -d "{\"scenarioId\":$scenario,\"targetUrl\":\"http://not-verified.example.test\",\"profile\":{\"type\":\"constant-vus\",\"vus\":1},\"durationSec\":10,\"workers\":1}" \
        "$BASE/api/v1/runs")"
    run=$(json -d "{\"scenarioId\":$scenario,\"targetUrl\":\"http://demo-target:8090\",\"profile\":{\"type\":\"constant-vus\",\"vus\":4},\"durationSec\":10,\"workers\":$EXPECTED_WORKERS}" \
        "$BASE/api/v1/runs" | grep -o '"runId":[0-9]*' | cut -d: -f2)
    [ -n "$run" ] && pass "Run $run started" || fail "Run not started"
    state=""
    for _ in $(seq 1 45); do
        state=$(json "$BASE/api/v1/runs/$run" | grep -o '"status":"[A-Z]*"' | head -1 | cut -d'"' -f4)
        case "$state" in COMPLETED|FAILED|CANCELLED) break ;; esac
        sleep 2
    done
    expect "Run finished" COMPLETED "$state"
fi

echo "All smoke checks passed"
