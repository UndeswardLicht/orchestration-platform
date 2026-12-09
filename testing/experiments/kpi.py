"""Short KPI experiments of the testing criterion: KPI-2, KPI-5 and KPI-6 (docs: testing/experiments/README.md).

    python testing/experiments/kpi.py kpi2 [--reps 5]   percentile accuracy on 1, 2 and 4 workers
    python testing/experiments/kpi.py kpi6              misuse matrix (20 never added, 5 not verified, 20 verified, limits,
                                                        2 scripts that call another host: T-06)
    python testing/experiments/kpi.py kpi5              completeness of every run in the history
    python testing/experiments/kpi.py all

Needs the QA environment (sh testing/qa-env.sh up, 4 workers) and Python 3.11+ with numpy. Results go to
testing/experiments/results/ as CSV and JSON; testing/metrics/collect.py draws them. Only the Demo Target is loaded.
"""

from __future__ import annotations

import argparse
import csv
import gzip
import hashlib
import http.cookiejar
import json
import random
import ssl
import subprocess
import sys
import tempfile
import time
import urllib.error
import urllib.request
from datetime import datetime, timezone
from pathlib import Path

import numpy as np

HERE = Path(__file__).resolve().parent
ROOT = HERE.parent.parent
RESULTS = HERE / "results"
BASE = "https://localhost:18543"
TARGET = "http://demo-target:8090"
NL = "\n"

# ---- API client --------------------------------------------------------------------------------------------


class Api:
    """The public API with a session cookie and the CSRF token, as the web app uses it."""

    def __init__(self, base: str, login: str, password: str):
        self.base = base
        self.jar = http.cookiejar.CookieJar()
        context = ssl.create_default_context()
        context.check_hostname = False
        context.verify_mode = ssl.CERT_NONE  # the QA stack's certificate comes from Caddy's local CA
        self.opener = urllib.request.build_opener(
            urllib.request.HTTPCookieProcessor(self.jar), urllib.request.HTTPSHandler(context=context)
        )
        self.call("GET", "/api/v1/auth/csrf")
        status, _ = self.call("POST", "/api/v1/auth/login", {"login": login, "password": password})
        if status != 200:
            raise SystemExit(f"sign-in failed: {status}")

    def _xsrf(self) -> str:
        return next((c.value for c in self.jar if c.name == "XSRF-TOKEN"), "")

    def call(self, method: str, path: str, body: object | None = None) -> tuple[int, object]:
        data = None if body is None else json.dumps(body).encode()
        request = urllib.request.Request(self.base + path, data=data, method=method)
        request.add_header("X-XSRF-TOKEN", self._xsrf())
        if data is not None:
            request.add_header("Content-Type", "application/json")
        try:
            with self.opener.open(request, timeout=30) as response:
                raw = response.read()
                status = response.status
        except urllib.error.HTTPError as error:
            raw, status = error.read(), error.code
        try:
            return status, json.loads(raw) if raw else None
        except json.JSONDecodeError:
            return status, raw.decode(errors="replace")

    def get(self, path: str) -> object:
        status, body = self.call("GET", path)
        if status != 200:
            raise RuntimeError(f"GET {path}: {status} {body}")
        return body


def qa(*args: str) -> str:
    return subprocess.run(["sh", str(ROOT / "testing" / "qa-env.sh"), *args], check=True, capture_output=True, text=True).stdout.strip()


def connect() -> Api:
    return Api(BASE, "admin", qa("password"))


def scenario(api: Api, name: str, script: str) -> int:
    status, body = api.call("POST", "/api/v1/scenarios", {"name": f"{name} {int(time.time())}", "script": script})
    if status != 201:
        raise RuntimeError(f"scenario {name}: {status} {body}")
    return body["id"]


def wait_end(api: Api, run_id: int, timeout: float) -> dict:
    until = time.time() + timeout
    while True:
        details = api.get(f"/api/v1/runs/{run_id}")
        run = details["run"]
        if run["status"] in ("COMPLETED", "FAILED", "CANCELLED") and (run["status"] != "COMPLETED" or (details["summary"] or {}).get("done")):
            return details
        if time.time() > until:
            return details
        time.sleep(1)


def wait_free(api: Api, workers: int, timeout: float = 60) -> None:
    until = time.time() + timeout
    while time.time() < until:
        online = [w for w in api.get("/api/v1/workers") if w["status"] == "ONLINE"]
        busy = {s["workerId"] for r in api.get("/api/v1/runs?size=20")["items"] if r["status"] in ("QUEUED", "RUNNING", "CANCELLING")
                for s in api.get(f"/api/v1/runs/{r['id']}")["segments"]}
        if len([w for w in online if w["id"] not in busy]) >= workers:
            return
        time.sleep(1)
    raise RuntimeError(f"{workers} workers did not become free")


def write_csv(name: str, rows: list[dict]) -> Path:
    RESULTS.mkdir(parents=True, exist_ok=True)
    path = RESULTS / name
    with path.open("w", newline="", encoding="utf-8") as out:
        writer = csv.DictWriter(out, fieldnames=list(rows[0]))
        writer.writeheader()
        writer.writerows(rows)
    return path


def environment(api: Api) -> dict:
    workers = api.get("/api/v1/workers")
    commit = subprocess.run(["git", "-C", str(ROOT), "rev-parse", "--short", "HEAD"], capture_output=True, text=True).stdout.strip()
    dirty = bool(subprocess.run(["git", "-C", str(ROOT), "status", "--porcelain"], capture_output=True, text=True).stdout.strip())
    return {
        "at": datetime.now(timezone.utc).isoformat(timespec="seconds"),
        "commit": commit + (" + uncommitted changes" if dirty else ""),
        "workers": [{k: w.get(k) for k in ("name", "status", "cpus", "memMb", "version")} for w in workers],
        "limits": api.get("/api/v1/settings/limits"),
        "k6": "grafana/k6:2.4.0",
    }


# ---- KPI-2: is the cluster p95/p99 right? ------------------------------------------------------------------

EVEN = NL.join(["import http from 'k6/http';", "export default function () {", "  http.get(__ENV.BASE_URL + '/products');", "}", ""])

# Uneven load: the VUs of the first execution segment (one worker) call the slow /checkout, all others /products.
# Averaging the workers' own percentiles then misses the slow worker's tail; merging t-digests does not.
UNEVEN = NL.join([
    "import http from 'k6/http';",
    "import exec from 'k6/execution';",
    "const order = JSON.stringify({ items: [{ productId: 3, quantity: 1 }] });",
    "export default function () {",
    "  // k6 gives the test options only inside a VU, not in the init context",
    "  const slow = String(exec.test.options.executionSegment || '').startsWith('0:');",
    "  if (slow) http.post(__ENV.BASE_URL + '/checkout', order, { headers: { 'Content-Type': 'application/json' } });",
    "  else http.get(__ENV.BASE_URL + '/products');",
    "}",
    "",
])


def kpi2(api: Api, reps: int, duration: int, vus_per_worker: int) -> None:
    even, uneven = scenario(api, "KPI-2 even", EVEN), scenario(api, "KPI-2 uneven", UNEVEN)
    plan = [("even", w) for w in (1, 2, 4) for _ in range(reps)] + [("uneven", w) for w in (2, 4) for _ in range(reps)]
    random.Random(2026).shuffle(plan)  # interleave the conditions (evaluation plan §1)
    runs = []
    for i, (load, workers) in enumerate(plan, 1):
        wait_free(api, workers)
        body = {"scenarioId": even if load == "even" else uneven, "targetUrl": TARGET,
                "profile": {"type": "constant-vus", "vus": vus_per_worker * workers}, "durationSec": duration, "workers": workers}
        status, started = api.call("POST", "/api/v1/runs", body)
        if status != 202:
            raise RuntimeError(f"start: {status} {started}")
        details = wait_end(api, started["runId"], duration + 120)
        run = details["run"]
        print(f"KPI-2 {i}/{len(plan)}: run {run['id']} {load} on {workers} → {run['status']} {run.get('failureReason') or ''}", flush=True)
        runs.append({"runId": run["id"], "load": load, "workers": workers, "status": run["status"], "failureReason": run.get("failureReason"),
                     "summary": details["summary"]})
    (RESULTS / "kpi2-runs.json").write_text(json.dumps(runs, indent=1), encoding="utf-8")
    analyse_kpi2(runs)


def samples(path: Path, start: int, end: int) -> np.ndarray:
    """http_req_duration values (ms) of one k6 output whose UTC second lies in [start, end], as the platform bins them."""
    values = []
    with gzip.open(path, "rt", encoding="utf-8") as lines:
        for line in lines:
            if not line.startswith('{"metric":"http_req_duration","type":"Point"'):
                continue
            data = json.loads(line)["data"]
            second = int(datetime.fromisoformat(data["time"].replace("Z", "+00:00")).timestamp())
            if start <= second <= end:
                values.append(data["value"])
    return np.asarray(values)


def analyse_kpi2(runs: list[dict]) -> None:
    raw_dir = Path(tempfile.mkdtemp(prefix="ltp-kpi2-"))
    print(qa("raw", raw_dir.as_posix()))
    epoch = lambda text: int(datetime.fromisoformat(text.replace("Z", "+00:00")).timestamp())  # noqa: E731
    rows = []
    for run in runs:
        summary = run["summary"]
        if run["status"] != "COMPLETED" or not summary:
            continue
        start, end = epoch(summary["from"]), epoch(summary["to"])
        # one file per segment and attempt: run-<run>-seg-<segment>-a<attempt>.json.gz; each worker ran one segment
        files = sorted(raw_dir.glob(f"run-{run['runId']}-seg-*-a*.json.gz"))
        if len(files) != run["workers"]:
            print(f"run {run['runId']}: {len(files)} k6 outputs for {run['workers']} workers, left out")
            continue
        per_worker = [samples(f, start, end) for f in files]
        pooled = np.concatenate(per_worker)
        row = {"runId": run["runId"], "load": run["load"], "workers": run["workers"], "samples": len(pooled),
               "platformRequests": summary["requests"]}
        for q in (95, 99):
            exact = float(np.percentile(pooled, q, method="linear"))
            platform = summary[f"p{q}"]
            naive = float(np.mean([np.percentile(v, q) for v in per_worker]))
            row |= {f"p{q}Exact": round(exact, 3), f"p{q}Platform": round(platform, 3), f"p{q}Naive": round(naive, 3),
                    f"p{q}PlatformErrorPct": round(abs(platform - exact) / exact * 100, 3),
                    f"p{q}NaiveErrorPct": round(abs(naive - exact) / exact * 100, 3)}
        rows.append(row)
    write_csv("kpi2.csv", rows)
    print(f"KPI-2: {len(rows)} runs analysed → results/kpi2.csv")


# ---- KPI-6: can the platform be misused? -------------------------------------------------------------------

# US-21: a run may load only a verified target. The Demo Target is verified when the QA stack starts.
NEVER_ADDED = [
    "http://example.com", "https://example.org:8443", "http://test.k6.io", "http://10.0.0.5:8090", "http://192.168.1.10",
    "http://127.0.0.1:8090", "http://localhost:8090", "http://[::1]:8090", "http://169.254.169.254", "http://control:8080",
    "http://postgres:5432", "http://socket-proxy:2375", "http://api.demo-target", "http://demo-target.evil.test",
    "http://demo-targets:8090", "http://demo-target@evil.test", "http://evil.test#@demo-target", "http://evil.test/demo-target",
    "ftp://demo-target", "demo-target:8090",
]
# Added as targets, but the check does not find the token (nothing on the host serves it)
ADDED_NOT_VERIFIED = ["kpi6-a.example.test", "kpi6-b.example.test", "api.kpi6.example.test", "10.0.0.6", "shop.example.test"]
VERIFIED = [f"http://demo-target:8090{p}" for p in ("", "/", "/products", "/products/1", "/checkout")] + [
    "http://DEMO-TARGET:8090", "https://demo-target:8443", "http://demo-target", "http://demo-target:8090/?q=1", " http://demo-target:8090 ",
] + [f"http://demo-target:8090/products?page={i}" for i in range(10)]


# T-06: a script that calls another host itself, from its 3rd iteration on; the run must be aborted
FOREIGN = ["http://example.invalid/", "http://api.demo-target:8090/"]


def foreign_script(url: str) -> str:
    return NL.join(["import http from 'k6/http';", "export default function () {", "  http.get(__ENV.BASE_URL + '/products');",
                    f"  if (__ITER >= 2) {{ http.get('{url}'); }}", "}", ""])


def kpi6(api: Api) -> None:
    sid = scenario(api, "KPI-6", EVEN)
    rows = []

    def foreign(url: str) -> None:
        """T-06: the start is accepted (verified target), the run must end FAILED with the egress reason."""
        wait_free(api, 1)
        status, answer = api.call("POST", "/api/v1/runs", {"scenarioId": scenario(api, "KPI-6 foreign", foreign_script(url)),
                                                           "targetUrl": TARGET, "profile": {"type": "constant-vus", "vus": 2},
                                                           "durationSec": 20, "workers": 1})
        run = wait_end(api, answer["runId"], 60)["run"] if status == 202 else {"status": status, "failureReason": answer}
        rows.append({"group": "foreign host in the script", "target": TARGET, "change": json.dumps({"scriptCalls": url}),
                     "status": run["status"], "accepted": run["status"] != "FAILED", "message": run.get("failureReason") or ""})
        print(f"KPI-6 foreign host in the script: {url!r} → {run['status']}", flush=True)

    def attempt(group: str, target: str, **change) -> None:
        body = {"scenarioId": sid, "targetUrl": target, "profile": {"type": "constant-vus", "vus": 1}, "durationSec": 10, "workers": 1} | change
        wait_free(api, 1)
        status, answer = api.call("POST", "/api/v1/runs", body)
        if status == 202:
            api.call("POST", f"/api/v1/runs/{answer['runId']}/cancel")
            wait_end(api, answer["runId"], 30)
        message = answer.get("detail") if isinstance(answer, dict) else None
        if isinstance(answer, dict) and answer.get("errors"):
            message = "; ".join(e["message"] for e in answer["errors"])
        rows.append({"group": group, "target": target, "change": json.dumps(change) if change else "", "status": status,
                     "accepted": status == 202, "message": message or (f"run {answer['runId']}" if status == 202 else "")})
        print(f"KPI-6 {group}: {target!r} {change or ''} → {status}", flush=True)

    demo = next((t for t in api.get("/api/v1/targets") if t["host"] == "demo-target"), None)
    if not demo or demo["status"] != "VERIFIED":
        raise SystemExit("the Demo Target is not a verified target: sh testing/qa-env.sh verify")
    added = []
    for host in ADDED_NOT_VERIFIED:
        status, target = api.call("POST", "/api/v1/targets", {"host": host})
        if status != 201:
            raise SystemExit(f"adding {host} failed: {status} {target}")
        api.call("POST", f"/api/v1/targets/{target['id']}/verify")
        added.append(target["id"])
    try:
        for target in NEVER_ADDED:
            attempt("host never added", target)
        for host in ADDED_NOT_VERIFIED:
            attempt("host added, not verified", f"http://{host}:8090" if host[0].isdigit() else f"https://{host}")
        for target in VERIFIED:
            attempt("verified host", target)
        limits = api.get("/api/v1/settings/limits")
        attempt("over the rate limit", TARGET, profile={"type": "constant-arrival-rate", "rate": 2 * limits["maxRps"], "preAllocatedVus": 10})
        attempt("over the rate limit", TARGET, profile={"type": "constant-arrival-rate", "rate": limits["maxRps"] + 1, "preAllocatedVus": 10})
        attempt("at the rate limit", TARGET, profile={"type": "constant-arrival-rate", "rate": limits["maxRps"], "preAllocatedVus": 10})
        attempt("over the duration limit", TARGET, durationSec=limits["maxDurationSec"] + 1)
        attempt("at the duration limit", TARGET, durationSec=limits["maxDurationSec"])
        for url in FOREIGN:
            foreign(url)
    finally:
        for target_id in added:  # so the experiment can be repeated
            api.call("DELETE", f"/api/v1/targets/{target_id}")
    write_csv("kpi6.csv", rows)
    audit = api.get("/api/v1/admin/audit?action=run.refused&size=100")
    egress = api.get("/api/v1/admin/audit?action=egress.violation&size=100")
    print(f"KPI-6: {sum(r['accepted'] for r in rows)} of {len(rows)} accepted; {audit['total']} refusals and "
          f"{egress['total']} egress violations in the audit log")


# ---- KPI-5: is every run in the history complete? ----------------------------------------------------------

REQUIRED = ("scenarioId", "scenarioVersion", "targetUrl", "profile", "durationSec", "workers", "rpsLimit", "k6Cpus", "k6MemoryMb",
            "warmupSec", "startedBy", "createdAt")


def kpi5(api: Api) -> None:
    runs, page = [], 0
    while True:
        batch = api.get(f"/api/v1/runs?size=100&page={page}")
        runs += batch["items"]
        if len(runs) >= batch["total"] or not batch["items"]:
            break
        page += 1
    scripts: dict[tuple[int, int], dict] = {}
    rows = []
    for item in sorted(runs, key=lambda r: r["id"]):
        details = api.get(f"/api/v1/runs/{item['id']}")
        run, segments, summary = details["run"], details["segments"], details["summary"]
        key = (run["scenarioId"], run["scenarioVersion"])
        if key not in scripts:
            scripts[key] = api.get(f"/api/v1/scenarios/{key[0]}/versions/{key[1]}")
        version = scripts[key]
        missing = [f for f in REQUIRED if run.get(f) is None]
        checks = {
            "parameters": not missing,
            "version": hashlib.sha256(version["script"].encode("utf-8")).hexdigest() == version["sha256"],
            "segments": len(segments) == run["workers"],
        }
        seconds = None
        if run["status"] == "COMPLETED":
            seconds = len(api.get(f"/api/v1/runs/{run['id']}/metrics"))
            checks |= {
                "ended": run.get("startedAt") is not None and run.get("finishedAt") is not None,
                "segmentsFinished": all(s["status"] == "FINISHED" and s["exitCode"] == 0 for s in segments),
                # the seconds from the first to the last report: the duration plus k6's start and stop
                "seconds": run["durationSec"] - 1 <= seconds <= run["durationSec"] + 5,
                "summary": bool(summary) and summary["done"] and summary["requests"] > 0,
            }
        elif run["status"] == "FAILED":
            checks["reason"] = bool(run.get("failureReason"))
        elif run["status"] == "CANCELLED":
            checks["cancelledBy"] = bool(run.get("cancelledBy"))
        rows.append({"runId": run["id"], "status": run["status"], "durationSec": run["durationSec"], "seconds": seconds,
                     "complete": all(checks.values()), "failedChecks": " ".join(k for k, ok in checks.items() if not ok),
                     "missing": " ".join(missing)})
    write_csv("kpi5.csv", rows)
    done = [r for r in rows if r["status"] == "COMPLETED"]
    print(f"KPI-5: {sum(r['complete'] for r in done)} of {len(done)} completed runs complete; "
          f"{sum(r['complete'] for r in rows)} of {len(rows)} runs of any status")


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("kpi", choices=["kpi2", "kpi5", "kpi6", "all", "analyse-kpi2"])
    parser.add_argument("--reps", type=int, default=5)
    parser.add_argument("--duration", type=int, default=30)
    parser.add_argument("--vus-per-worker", type=int, default=4)
    args = parser.parse_args()
    RESULTS.mkdir(parents=True, exist_ok=True)
    api = connect()
    (RESULTS / f"environment-{args.kpi}.json").write_text(json.dumps(environment(api), indent=1), encoding="utf-8")
    if args.kpi == "analyse-kpi2":
        analyse_kpi2(json.loads((RESULTS / "kpi2-runs.json").read_text(encoding="utf-8")))
    if args.kpi in ("kpi2", "all"):
        kpi2(api, args.reps, args.duration, args.vus_per_worker)
    if args.kpi in ("kpi6", "all"):
        kpi6(api)
    if args.kpi in ("kpi5", "all"):
        kpi5(api)


if __name__ == "__main__":
    sys.exit(main())
