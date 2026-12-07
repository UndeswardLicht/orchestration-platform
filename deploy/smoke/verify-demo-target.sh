#!/bin/sh
# Makes the Demo Target a verified target (US-21) through the real flow, as the owner of any host would:
#   1. add the host "demo-target" on the platform (or find it if it was added before) and read its token,
#   2. publish the token on the Demo Target (its admin API, like uploading the file to a web server),
#   3. ask the platform to check it: it fetches http://demo-target/.well-known/ltp-verification/<token>.
# Idempotent: a verified Demo Target stays as it is. Exit code 0 = verified.
#
# Runs in the "smoke" container of docker-compose.test.yml (networks frontend + targets, secrets
# LTP_ADMIN_PASSWORD and DEMO_ADMIN_TOKEN): smoke.sh calls it, testing/qa-env.sh too. On a running stack:
#   docker compose -p <project> -f deploy/docker-compose.yml -f deploy/docker-compose.test.yml --profile demo \
#     run --rm --no-deps --entrypoint sh smoke /smoke/verify-demo-target.sh
set -eu

ADMIN_LOGIN="${LTP_ADMIN_LOGIN:-admin}"
ADMIN_PASSWORD="$(cat /run/secrets/LTP_ADMIN_PASSWORD)"
DEMO_ADMIN_TOKEN="$(cat /run/secrets/DEMO_ADMIN_TOKEN)"
DEMO_TARGET_ADMIN="${DEMO_TARGET_ADMIN_URL:-http://demo-target:8090}"
HOST=demo-target
JAR=/tmp/verify-cookies
CURL="curl -sS -k --max-time 30 --connect-to localhost:443:caddy:443 -b $JAR -c $JAR"
BASE=https://localhost

xsrf() { [ -f $JAR ] && awk '$6 == "XSRF-TOKEN" { print $7 }' $JAR | tail -1 || true; }
api() { $CURL -H "Content-Type: application/json" -H "X-XSRF-TOKEN: $(xsrf)" "$@"; }
field() { grep -o "\"$1\":\"[^\"]*\"" | head -1 | cut -d'"' -f4; }
fail() { echo "FAIL  $1"; exit 1; }

$CURL -o /dev/null "$BASE/api/v1/auth/csrf"
[ "$(api -o /dev/null -w '%{http_code}' -d "{\"login\":\"$ADMIN_LOGIN\",\"password\":\"$ADMIN_PASSWORD\"}" "$BASE/api/v1/auth/login")" = 200 ] \
    || fail "admin cannot sign in"
$CURL -o /dev/null "$BASE/api/v1/auth/csrf"

# 1. Add the host, or find the live target that has it (409 names it)
answer=$(api -d "{\"host\":\"$HOST\"}" "$BASE/api/v1/targets")
id=$(echo "$answer" | grep -o '"id":[0-9]*' | head -1 | cut -d: -f2)
if [ -z "$id" ]; then
    id=$(echo "$answer" | grep -o '(target [0-9]*)' | tr -dc '0-9')
    [ -n "$id" ] || fail "cannot add $HOST: $answer"
    answer=$(api "$BASE/api/v1/targets/$id")
fi
if [ "$(echo "$answer" | field status)" = VERIFIED ]; then
    echo "PASS  $HOST is a verified target ($id)"
    exit 0
fi
token=$(echo "$answer" | field token)
[ -n "$token" ] || fail "no token for target $id: $answer"

# 2. Publish the token on the Demo Target
code=$(curl -sS --max-time 10 -o /dev/null -w '%{http_code}' -X POST -H "X-Admin-Token: $DEMO_ADMIN_TOKEN" \
    "$DEMO_TARGET_ADMIN/admin/verification-tokens?token=$token")
[ "$code" = 200 ] || fail "the Demo Target did not take the token (HTTP $code; is DEMO_ADMIN_TOKEN set?)"

# 3. Let the platform check it
answer=$(api -X POST "$BASE/api/v1/targets/$id/verify")
[ "$(echo "$answer" | field status)" = VERIFIED ] || fail "$HOST not verified: $(echo "$answer" | field lastError)"
echo "PASS  $HOST is a verified target ($id, by its file on port 80)"
