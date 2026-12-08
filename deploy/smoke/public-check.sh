#!/bin/sh
# Checks that a deployed LTP stack is reachable from outside, as a user's browser reaches it: valid TLS
# certificate, HTTP → HTTPS, the UI, health, the API docs, and the API's security answers. Changes
# nothing and needs no password, so it can run from anywhere: the production job of the pipeline runs it
# from a GitHub runner after every deploy (pipeline.yml), and anyone can run it against the public address.
#
#   sh deploy/smoke/public-check.sh https://ltp-demo-42.westeurope.cloudapp.azure.com
#
# PUBLIC_CHECK_INSECURE=1 accepts a self-signed certificate (a local stack on https://localhost).
# Exit code 0 = every check passed; the first failing check stops with 1.
set -eu

BASE="${1:?Usage: public-check.sh https://<host>}"
BASE="${BASE%/}"
HOST="${BASE#https://}"
TLS=""
CERT="a trusted certificate"
if [ "${PUBLIC_CHECK_INSECURE:-0}" = 1 ]; then TLS="-k"; CERT="any certificate (insecure mode)"; fi
CURL="curl -sS --max-time 15 $TLS"

pass() { echo "PASS  $1"; }
fail() { echo "FAIL  $1"; exit 1; }
expect() { [ "$2" = "$3" ] && pass "$1 ($3)" || fail "$1: expected $2, got $3"; }
status() { $CURL -o /dev/null -w '%{http_code}' "$1" || true; }

echo "== $BASE"
# A new server gets its certificate on the first start: give it up to 2 minutes
code=000
for _ in $(seq 1 24); do
    code=$(status "$BASE/")
    [ "$code" = 200 ] && break
    sleep 5
done
expect "UI over HTTPS with $CERT" 200 "$code"
$CURL "$BASE/" | grep -q '<div id="root">' && pass "UI page is the React app" || fail "UI page is not the React app"
case "$HOST" in
    # A local stack on another HTTPS port publishes no HTTP port (docker-compose.test.yml)
    *:*) echo "SKIP  HTTP redirect (the address has its own port)" ;;
    *) expect "HTTP redirects to HTTPS" 308 "$(status "http://$HOST/")" ;;
esac

health=$($CURL "$BASE/actuator/health" || true)
echo "$health" | grep -q '"status":"UP"' && pass "Health through the proxy is UP" || fail "Health: $health"
expect "OpenAPI document" 200 "$(status "$BASE/v3/api-docs")"
expect "Swagger UI" 200 "$(status "$BASE/swagger-ui/index.html")"

headers=$($CURL -D - -o /dev/null "$BASE/api/v1/scenarios" || true)
echo "$headers" | head -1 | grep -q ' 401' && pass "API refuses anonymous calls (401)" || fail "API without sign-in: $(echo "$headers" | head -1)"
echo "$headers" | grep -qi '^x-correlation-id: ' && pass "Answers name their request (X-Correlation-Id)" \
    || fail "No X-Correlation-Id header"
expect "Worker protocol hidden from outside" 404 "$(status "$BASE/internal/v1/workers")"

echo "All public checks passed"
