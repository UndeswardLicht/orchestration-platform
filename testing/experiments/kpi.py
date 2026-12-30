"""KPI experiments: KPI-1 to KPI-6 of the evaluation plan (docs: testing/experiments/README.md).

    python testing/experiments/kpi.py kpi1 [--reps 30]     regression detection: A/A, +10 %, +20 %, +50 %; then kpi4
    python testing/experiments/kpi.py kpi2 [--reps 5]      percentile accuracy on 1, 2 and 4 workers
    python testing/experiments/kpi.py kpi3 [--part scale|kill]  scaling with 1, 2, 4 workers; loss of a worker
    python testing/experiments/kpi.py kpi4                 verdict latency of the kpi1 runs (no new runs)
    python testing/experiments/kpi.py kpi5                 completeness of every run in the history
    python testing/experiments/kpi.py kpi6                 misuse matrix (20 never added, 5 not verified, 20 verified, limits,
                                                           2 scripts that call another host: T-06)
    python testing/experiments/kpi.py all                  the short ones: kpi2, kpi6, kpi5

Needs the QA environment (sh testing/qa-env.sh up, 4 workers) or, for kpi1, kpi3 and kpi5, another stack
(--site FILE), and Python 3.11+ with numpy. Results go to testing/experiments/results/ (--out) as CSV and JSON;
testing/metrics/collect.py and experiments/notebooks/ draw them. Only the Demo Target is loaded.
"""

from __future__ import annotations

import argparse
import gzip
import hashlib
import json
import random
import subprocess
import sys
import tempfile
from datetime import datetime
from pathlib import Path

import numpy as np

import kpi1
import kpi3
import stage
from stage import NL, ROOT, Api, DemoTarget, Site, connect, ensure_target, environment, scenario, wait_end, wait_free, write_csv, write_json

TARGET = Site().target_url  # KPI-2 and KPI-6 run on the QA stack only


def qa(*args: str) -> str:
    return subprocess.run(["sh", str(ROOT / "testing" / "qa-env.sh"), *args], check=True, capture_output=True, text=True).stdout.strip()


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
    write_json("kpi2-runs.json", runs)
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
    if not rows:
        raise SystemExit("KPI-2: no k6 output found. Do the workers keep it? It is off after LTP_QA_RAW_ARCHIVE_DIR= (KPI-3): sh testing/qa-env.sh up")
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


REPS = {"kpi1": 30, "kpi2": 5, "all": 5, "scale": 5, "kill": 10}


def main() -> None:
    # Windows writes pipes and log files in cp1252, which has no "\u2192": an experiment of hours would stop at a print
    for stream in (sys.stdout, sys.stderr):
        stream.reconfigure(encoding="utf-8")
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("kpi", choices=["kpi1", "kpi2", "kpi3", "kpi4", "kpi5", "kpi6", "all", "analyse-kpi2"])
    parser.add_argument("--reps", type=int, help="repetitions per condition; default: 30 (kpi1), 5 (kpi2, kpi3 scale), 10 (kpi3 kill)")
    parser.add_argument("--duration", type=int, help="seconds of load per run; default: 60 (kpi1), 30 (kpi2), 40 (kpi3 scale), 90 (kpi3 kill)")
    parser.add_argument("--seed", type=int, default=2026, help="of the random order")
    parser.add_argument("--site", type=Path, help="TOML file of another stack than the QA one (site.example.toml); kpi1, kpi3 and kpi5")
    parser.add_argument("--out", type=Path, default=stage.RESULTS, help="folder of the results")
    parser.add_argument("--vus-per-worker", type=int, default=4, help="kpi2")
    parser.add_argument("--resume", action="store_true", help="kpi1, kpi3: go on with the experiment that was stopped")
    parser.add_argument("--rate", type=int, default=100, help="kpi1, kpi3 kill: requests per second")
    parser.add_argument("--workers", type=int, default=2, help="kpi1: workers per run")
    parser.add_argument("--tolerance", type=float, default=10, help="kpi1: the rule allows p95 of the baseline + this many percent")
    parser.add_argument("--part", choices=["scale", "kill", "both"], default="both", help="kpi3")
    parser.add_argument("--worker-counts", type=lambda text: [int(n) for n in text.split(",")], default=[1, 2, 4], help="kpi3 scale, e.g. 1,2,4")
    parser.add_argument("--first-rate", type=int, default=400, help="kpi3 scale: requests/s per worker the search starts with")
    parser.add_argument("--k6-cpus", type=float, help="kpi3 scale: CPUs of each k6 container during the experiment; default: the platform's setting")
    parser.add_argument("--max-rate", type=int, default=20_000, help="kpi3 scale: the search goes no higher")
    args = parser.parse_args()
    if args.resume and args.kpi not in ("kpi1", "kpi3"):
        parser.error("--resume works with kpi1 and kpi3")
    stage.use_results(args.out.resolve())
    if args.kpi == "kpi4":
        return kpi1.kpi4()
    if args.site and args.kpi not in ("kpi1", "kpi3", "kpi5"):
        parser.error("--site works with kpi1, kpi3 and kpi5; the others need the QA stack")

    site = Site.load(args.site)
    api = connect(site)
    demo = DemoTarget(site)
    parameters = {k: v for k, v in vars(args).items() if k not in ("site", "out", "kpi")} if args.kpi in ("kpi1", "kpi3") else {}
    if not args.resume:
        part = f"-{args.part}" if args.kpi == "kpi3" and args.part != "both" else ""  # the parts are often run on their own
        write_json(f"environment-{args.kpi}{part}.json", environment(api, site, **parameters))
    if args.kpi in ("kpi1", "kpi3"):
        ensure_target(api, site, demo)
    if args.kpi == "kpi1":
        kpi1.start(api, site, demo, args.resume, reps=args.reps or REPS["kpi1"], seed=args.seed, rate=args.rate,
                   duration=args.duration or 60, workers=args.workers, tolerance=args.tolerance)
        kpi1.kpi4()
    if args.kpi == "kpi3":
        demo.reset()
        if args.part == "both" and not args.resume:
            stage.set_aside(kpi3.KILL_STATE)  # so --resume knows whether this start got as far as the second part
        if args.part in ("scale", "both"):
            kpi3.scale(api, site, args.resume, reps=args.reps or REPS["scale"], seed=args.seed, workers=args.worker_counts, duration=args.duration or 40,
                       lightRate=50, firstRate=args.first_rate, maxRate=args.max_rate, k6Cpus=args.k6_cpus)
        if args.part in ("kill", "both"):
            # both parts, stopped in the first: the second one has not begun yet
            resume = args.resume and (args.part == "kill" or kpi3.saved(kpi3.KILL_STATE) is not None)
            kpi3.kill(api, site, resume, reps=args.reps or REPS["kill"], seed=args.seed, rate=args.rate, workers=2,
                      duration=args.duration if args.part == "kill" and args.duration else 90)
    if args.kpi == "analyse-kpi2":
        analyse_kpi2(json.loads((stage.RESULTS / "kpi2-runs.json").read_text(encoding="utf-8")))
    if args.kpi in ("kpi2", "all"):
        kpi2(api, args.reps or REPS["kpi2"], args.duration or 30, args.vus_per_worker)
    if args.kpi in ("kpi6", "all"):
        kpi6(api)
    if args.kpi in ("kpi5", "all"):
        kpi5(api)


if __name__ == "__main__":
    sys.exit(main())
