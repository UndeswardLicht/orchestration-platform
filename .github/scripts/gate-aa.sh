#!/bin/sh
# T-17: the quality gate (US-16) in our own pipeline, against the test stack of stage 5 after Newman. An A/A
# check (decision D-3 of 11 Dec): the same load twice on the Demo Target at its normal speed must PASS.
#   1. sign in as the admin and create an API token for this job (session + CSRF, as the web app does),
#   2. check that the Demo Target is a verified target (the smoke test verified it) and create a scenario,
#   3. run 1 through scripts/ltp-gate.sh: no baseline yet, so NO_BASELINE (passed with --on-no-baseline pass),
#   4. make run 1 the baseline: the scenario gets the default rules (p95 <= +10 %, error rate <= +1 pp, D-1),
#   5. run 2 through scripts/ltp-gate.sh: must be PASS; anything else fails the job.
# The FAIL path (Demo Target slowed down by 30 %) is a manual demo, not part of every push.
#
# Environment: LTP_URL (the stack through Caddy), LTP_ADMIN_PASSWORD (from deploy/.env, masked by the job).
# Load: 50 requests/s for 60 s on 2 workers per run (about 2 500 requests after the warm-up), enough for a
# stable p95: with a few hundred requests, two identical runs differ by more than 10 % too often.
set -eu

URL=${LTP_URL:?set LTP_URL, e.g. https://localhost:18443}
ADMIN_PASSWORD=${LTP_ADMIN_PASSWORD:?set LTP_ADMIN_PASSWORD}
ADMIN_LOGIN=${LTP_ADMIN_LOGIN:-admin}
TARGET_URL=http://demo-target:8090
LOAD="--rate 50 --duration 60 --workers 2"
GATE="sh $(dirname "$0")/../../scripts/ltp-gate.sh"

work=$(mktemp -d)
trap 'rm -rf "$work"' EXIT
jar=$work/cookies
web() { curl -sS --insecure --max-time 30 -b "$jar" -c "$jar" "$@"; }
xsrf() { awk '$6 == "XSRF-TOKEN" { print $7 }' "$jar" | tail -1; }
step() { printf '\n== %s\n' "$*"; }
fail() { printf '::error title=Quality gate (T-17)::%s\n' "$*"; exit 1; }

step "1. API token for this job"
web -o /dev/null "$URL/api/v1/auth/csrf"
jq -n --arg l "$ADMIN_LOGIN" --arg p "$ADMIN_PASSWORD" '{login: $l, password: $p}' > "$work/login.json"
code=$(web -o /dev/null -w '%{http_code}' -H "Content-Type: application/json" -H "X-XSRF-TOKEN: $(xsrf)" \
    --data "@$work/login.json" "$URL/api/v1/auth/login")
[ "$code" = 200 ] || fail "the admin cannot sign in (HTTP $code)"
code=$(web -o "$work/token.json" -w '%{http_code}' -H "Content-Type: application/json" -H "X-XSRF-TOKEN: $(xsrf)" \
    --data '{"name": "pipeline quality gate (T-17)"}' "$URL/api/v1/tokens")
[ "$code" = 201 ] || fail "creating the API token failed (HTTP $code)"
LTP_TOKEN=$(jq -r .value "$work/token.json")
echo "::add-mask::$LTP_TOKEN"
export LTP_URL="$URL" LTP_TOKEN LTP_INSECURE=1
echo "token $(jq -r .token.prefix "$work/token.json")… of $ADMIN_LOGIN"

printf 'Authorization: Bearer %s\n' "$LTP_TOKEN" > "$work/auth"
api() { curl -sS --insecure --max-time 30 -H "@$work/auth" -H "Content-Type: application/json" "$@"; }

step "2. Verified target and a new scenario"
api "$URL/api/v1/targets" | jq -e '.[] | select(.host == "demo-target" and .status == "VERIFIED")' > /dev/null \
    || fail "demo-target is not a verified target (the smoke test verifies it)"
# shellcheck disable=SC2016 # ${__ENV.BASE_URL} is for k6, not for the shell
script='import http from "k6/http"; import { check } from "k6";
export default function () { check(http.get(`${__ENV.BASE_URL}/products`), { "status is 200": (r) => r.status === 200 }); }'
scenario=$(api --data "$(jq -n --arg s "$script" --arg n "Pipeline gate A/A $(date -u +%Y-%m-%dT%H:%M:%SZ)" \
    '{name: $n, description: "Created by .github/scripts/gate-aa.sh (T-17)", script: $s}')" "$URL/api/v1/scenarios" | jq -r .id)
case $scenario in '' | null | *[!0-9]*) fail "creating the scenario failed" ;; esac
echo "scenario $scenario"

step "3. Run 1: the future baseline (no baseline yet)"
# shellcheck disable=SC2086 # LOAD holds several arguments
$GATE --scenario "$scenario" --target "$TARGET_URL" $LOAD --on-no-baseline pass > "$work/gate1.json" \
    || fail "run 1 did not end as expected: $(jq -c . "$work/gate1.json" 2> /dev/null)"
[ "$(jq -r .gate "$work/gate1.json")" = NO_BASELINE ] || fail "run 1: expected NO_BASELINE, got $(jq -c . "$work/gate1.json")"
baseline_run=$(jq -r .runId "$work/gate1.json")

step "4. Run $baseline_run becomes the baseline"
api -X POST "$URL/api/v1/runs/$baseline_run/baseline" | jq -e '.active == true' > /dev/null \
    || fail "setting run $baseline_run as the baseline failed"
api "$URL/api/v1/scenarios/$scenario/rules" | jq -r '"rules: " + ([.[].condition] | join("; "))'

step "5. Run 2: same load, must PASS"
# shellcheck disable=SC2086
$GATE --scenario "$scenario" --target "$TARGET_URL" $LOAD > "$work/gate2.json" \
    || fail "run 2 did not pass the gate: $(jq -c . "$work/gate2.json" 2> /dev/null)"
gate=$(jq -r .gate "$work/gate2.json")
[ "$gate" = PASS ] || fail "run 2: expected PASS (A/A), got $gate: $(jq -r .reason "$work/gate2.json")"
jq -c '{runId, gate, reason, baselineRunId, runUrl}' "$work/gate2.json"
echo "A/A gate PASS"
