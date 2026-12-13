#!/bin/sh
# LTP quality gate for CI pipelines (US-16, T-07): start a load test with an API token, wait for the run's
# gate and exit with the build's result. Needs curl and jq; POSIX sh, so it runs on any CI runner.
#
#   PASS -> 0 · WARN -> 0 with a warning · FAIL, ERROR -> 1 · NO_BASELINE -> --on-no-baseline (default fail)
#   no gate within the run's duration + 5 min -> 1 · wrong arguments, or the API refused a call -> 2
#
# Settings from the environment; nothing secret has a default:
#   LTP_URL         base URL of the stack, e.g. https://ltp.example.com           (required)
#   LTP_TOKEN       an API token (ltp_...) of a DEVELOPER or ADMIN                 (required)
#   LTP_INSECURE=1  accept a self-signed certificate (local and test stacks)
#
# The final gate answer (JSON, GET /api/v1/runs/{id}/gate) goes to stdout, the progress to stderr. On GitHub
# Actions the result is also an annotation and a table in the job summary.
#
# Examples:
#   LTP_URL=https://ltp.example.com LTP_TOKEN=$TOKEN scripts/ltp-gate.sh \
#       --scenario 12 --target https://shop.example.com --vus 50 --duration 120 --workers 2
#   scripts/ltp-gate.sh --run 481 --on-no-baseline pass      # only wait for a run that was started already
set -eu

usage() {
    cat <<'USAGE'
Usage: ltp-gate.sh --scenario ID --target URL [options]
       ltp-gate.sh --run ID [options]

Start a run (or take a started one), wait for its quality gate and exit with the result.

  --scenario ID             scenario to run
  --version N               its version (default: the latest)
  --target URL              URL on a verified target, passed to the script as BASE_URL
  --vus N                   constant number of virtual users (default 10)
  --rate N                  constant arrival rate in requests/s instead of --vus
  --duration SEC            seconds of load (default 60)
  --workers N               workers that share the load (default 1)
  --run ID                  do not start a run: wait for the gate of this one
  --on-no-baseline pass|fail   result when the scenario has no baseline (default fail)
  --poll SEC                seconds between two gate calls (default 5)
  --timeout SEC             give up after this long (default: duration + 300)
  -h, --help                this text

Exit code: 0 PASS or WARN · 1 FAIL, ERROR, no baseline (with fail) or timeout · 2 usage or API error.
Environment: LTP_URL, LTP_TOKEN (required), LTP_INSECURE=1 for a self-signed certificate.
USAGE
}

say() { printf '%s\n' "$*" >&2; }
die() { say "ltp-gate: $*"; exit 2; }
# A GitHub Actions annotation (::warning:: / ::error::) on a runner, plain text elsewhere
annotate() {
    if [ "${GITHUB_ACTIONS:-}" = true ]; then
        printf '::%s title=LTP quality gate::%s\n' "$1" "$2" >&2
    else
        say "$1: $2"
    fi
}
number() {
    case $2 in '' | *[!0-9]*) die "$1 must be a whole number, got '$2'" ;; esac
}

scenario='' version='' target='' vus=10 rate='' duration=60 workers=1 run_id='' on_no_baseline=fail poll=5 timeout=''
while [ $# -gt 0 ]; do
    case $1 in
        -h | --help) usage; exit 0 ;;
        --scenario | --version | --target | --vus | --rate | --duration | --workers | --run | --on-no-baseline | --poll | --timeout)
            [ $# -ge 2 ] || die "$1 needs a value"
            case $1 in
                --scenario) scenario=$2 ;;
                --version) version=$2 ;;
                --target) target=$2 ;;
                --vus) vus=$2 ;;
                --rate) rate=$2 ;;
                --duration) duration=$2 ;;
                --workers) workers=$2 ;;
                --run) run_id=$2 ;;
                --on-no-baseline) on_no_baseline=$2 ;;
                --poll) poll=$2 ;;
                --timeout) timeout=$2 ;;
            esac
            shift 2
            ;;
        *) usage >&2; die "unknown argument: $1" ;;
    esac
done

URL=${LTP_URL:?set LTP_URL to the stack, e.g. https://ltp.example.com}
URL=${URL%/}
TOKEN=${LTP_TOKEN:?set LTP_TOKEN to an API token: create one on the API tokens page}
case $on_no_baseline in pass | fail) ;; *) die "--on-no-baseline must be pass or fail" ;; esac
for pair in "--vus:$vus" "--duration:$duration" "--workers:$workers" "--poll:$poll"; do
    number "${pair%%:*}" "${pair#*:}"
done
[ -z "$rate" ] || number --rate "$rate"
[ -z "$version" ] || number --version "$version"
[ -z "$timeout" ] || number --timeout "$timeout"
if [ -n "$run_id" ]; then
    number --run "$run_id"
else
    [ -n "$scenario" ] || die "--scenario is needed (or --run to wait for a started run)"
    [ -n "$target" ] || die "--target is needed (or --run to wait for a started run)"
    number --scenario "$scenario"
fi
command -v curl > /dev/null || die "curl is not installed"
command -v jq > /dev/null || die "jq is not installed"

work=$(mktemp -d)
trap 'rm -rf "$work"' EXIT
# curl reads the token from a file, so it never shows up in the process list
printf 'Authorization: Bearer %s\n' "$TOKEN" > "$work/auth"
CORRELATION="ltp-gate-$(date +%s)"

# One call; the body goes to $work/body, the HTTP status to stdout ("000" if the server was not reached)
call() {
    method=$1 path=$2 body=${3:-}
    : > "$work/body"
    : > "$work/curl-error"
    set -- -sS ${LTP_INSECURE:+--insecure} -X "$method" -H "@$work/auth" \
        -H "Accept: application/json" -H "X-Correlation-Id: $CORRELATION" \
        -o "$work/body" -w '%{http_code}' --max-time 30
    [ -n "$body" ] && set -- "$@" -H "Content-Type: application/json" --data "$body"
    code=$(curl "$@" "$URL$path" 2> "$work/curl-error") || true
    printf '%s' "${code:-000}"
}
problem() {
    if jq -e .status "$work/body" > /dev/null 2>&1; then
        jq -r '"\(.detail // .title) (correlationId \(.correlationId // "-"))"' "$work/body"
    elif [ -s "$work/curl-error" ]; then
        head -c 300 "$work/curl-error"
    else
        head -c 300 "$work/body"
    fi
}

if [ -z "$run_id" ]; then
    if [ -n "$rate" ]; then
        profile=$(jq -n --argjson r "$rate" \
            '{type: "constant-arrival-rate", rate: $r, preAllocatedVus: ([($r / 4 | floor), 1] | max), maxVus: ([$r, 2] | max)}')
    else
        profile=$(jq -n --argjson v "$vus" '{type: "constant-vus", vus: $v}')
    fi
    request=$(jq -n --argjson s "$scenario" --arg v "$version" --arg t "$target" --argjson p "$profile" \
        --argjson d "$duration" --argjson w "$workers" \
        '{scenarioId: $s, targetUrl: $t, profile: $p, durationSec: $d, workers: $w}
         + (if $v == "" then {} else {scenarioVersion: ($v | tonumber)} end)')
    status=$(call POST /api/v1/runs "$request")
    [ "$status" = 202 ] || die "starting the run failed: HTTP $status: $(problem)"
    run_id=$(jq -r .runId "$work/body")
    say "Run $run_id started: scenario $scenario, $duration s on $workers worker(s), $URL/runs/$run_id"
elif [ -z "$timeout" ]; then
    # Waiting for a run started elsewhere: its own duration sets the timeout
    status=$(call GET "/api/v1/runs/$run_id")
    [ "$status" = 200 ] || die "reading run $run_id failed: HTTP $status: $(problem)"
    duration=$(jq -r .run.durationSec "$work/body")
    say "Waiting for the gate of run $run_id ($duration s of load), $URL/runs/$run_id"
fi

timeout=${timeout:-$((duration + 300))}
deadline=$(( $(date +%s) + timeout ))
failures=0
while :; do
    status=$(call GET "/api/v1/runs/$run_id/gate")
    case $status in
        200) failures=0 ;;
        401 | 403 | 404) die "reading the gate of run $run_id failed: HTTP $status: $(problem)" ;;
        *)
            # A restart of the stack or a proxy hiccup: try again, but not forever
            failures=$((failures + 1))
            [ "$failures" -lt 5 ] || die "reading the gate of run $run_id failed 5 times: HTTP $status: $(problem)"
            say "  gate call answered HTTP $status, trying again"
            ;;
    esac
    if [ "$status" = 200 ]; then
        gate=$(jq -r .gate "$work/body")
        [ "$gate" = PENDING ] || break
        say "  $(date +%H:%M:%S)  PENDING  ($(jq -r .runStatus "$work/body"))"
    fi
    if [ "$(date +%s)" -ge "$deadline" ]; then
        annotate error "Run $run_id: no gate after $timeout s; the build fails"
        exit 1
    fi
    sleep "$poll"
done

cat "$work/body"
echo
# Without its final full stop: the messages below go on after it
reason=$(jq -r '.reason | rtrimstr(".")' "$work/body")
run_url=$(jq -r .runUrl "$work/body")
jq -r '.violatedRules[] | "  broken: \(.condition): baseline \(.baseline), actual \(.actual), limit \(.limit)"
    + (if .diffPct == null then "" else " (\(.diffPct * 100 | round / 100) %)" end)
    + (if (.confirmRuns // 1) > 1 then ", \(.inARow) of \(.confirmRuns) runs in a row" else "" end)' "$work/body" >&2

if [ -n "${GITHUB_STEP_SUMMARY:-}" ]; then
    {
        echo "### LTP quality gate: $gate"
        echo
        echo "Run [$run_id]($run_url): $reason"
        jq -r 'if (.violatedRules | length) > 0 then
                 "\n| Rule | Baseline | Actual | Limit | Diff | Runs in a row |\n|---|---|---|---|---|---|",
                 (.violatedRules[] | "| \(.condition) | \(.baseline) | \(.actual) | \(.limit) | \(.diffPct // "–") % | \(.inARow // 1) of \(.confirmRuns // 1) |")
               else empty end' "$work/body"
    } >> "$GITHUB_STEP_SUMMARY"
fi

case $gate in
    PASS) say "Gate PASS: $reason. $run_url"; exit 0 ;;
    # The reason starts "Not confirmed yet" and names the count of each rule (US-14)
    WARN) annotate warning "Run $run_id: $reason. $run_url"; exit 0 ;;
    NO_BASELINE)
        if [ "$on_no_baseline" = pass ]; then
            annotate warning "Run $run_id has no baseline to compare with; passing (--on-no-baseline pass). $run_url"
            exit 0
        fi
        annotate error "Run $run_id has no baseline to compare with; the build fails (--on-no-baseline fail). $run_url"
        exit 1
        ;;
    FAIL | ERROR) annotate error "Gate $gate for run $run_id: $reason. $run_url"; exit 1 ;;
    *) die "unknown gate '$gate' for run $run_id" ;;
esac
