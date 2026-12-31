"""NFR-02, capacity: does the Control Service handle 8 workers that report every second with less than 60 % of 2 CPUs?

    LTP_WORKER_REPLICAS=8 LTP_QA_RAW_ARCHIVE_DIR= sh testing/qa-env.sh up
    docker restart ltp-qa-control-1                        so that the warm-up also shows the first minutes after a start
    python testing/experiments/nfr02.py                    a run of 10 minutes on 8 workers → results/nfr02.csv, nfr02.json

A run of 800 requests/s (100 per worker, so every report carries a full t-digest) while 5 clients watch it live, as open
run pages do. CPU time comes from the container's own cgroup counter, which misses nothing between two looks: every 5 s
the script reads how much CPU time the container has used, and divides by the time that passed inside the container.
100 % = both CPUs of its limit busy.

The rule was fixed before the measurement: p95 of the 5-s values, from the moment all 8 workers run until the load ends, is
under 60 %. The result counts only if the run COMPLETED and all 8 workers reported in at least 99 % of the seconds between the
first and the last second that has all of them; that span must be at least 95 % of the run (the workers do not start and stop
in the same second). Two trials of a minute came first and led to this wording and to the warm-up: Java still compiles its
code in the first minutes after a start, a server that runs for weeks does not. The 2-minute warm-up run is in the CSV, but does not count.
"""

from __future__ import annotations

import argparse
import statistics
import sys
import threading
import time
from pathlib import Path

import numpy as np

import stage
from stage import ENDED, NL, Api, Site, connect, environment, remote, scenario, start_run, wait_end, wait_free, write_csv, write_json

LIMIT_PCT = 60
CPUS = 2
SCRIPT = NL.join(["import http from 'k6/http';", "export default function () {", "  http.get(__ENV.BASE_URL + '/products');", "}", ""])
CGROUP = "/sys/fs/cgroup"


def look(docker: list[str], container: str) -> dict:
    """The container's counters and its own clock, all in one call."""
    text = remote([*docker, "exec", container, "cat", f"{CGROUP}/cpu.max", "/proc/uptime", f"{CGROUP}/memory.current", f"{CGROUP}/cpu.stat"])
    lines = text.splitlines()
    quota, period = lines[0].split()
    stat = dict(line.split() for line in lines[3:])
    return {"cpus": None if quota == "max" else int(quota) / int(period), "clock": float(lines[1].split()[0]), "memory": int(lines[2]),
            "usedSec": int(stat["usage_usec"]) / 1e6, "throttledSec": int(stat.get("throttled_usec", 0)) / 1e6}


def between(before: dict, after: dict) -> dict:
    passed = after["clock"] - before["clock"]
    return {"seconds": round(passed, 2), "cpuPct": round(100 * (after["usedSec"] - before["usedSec"]) / (passed * CPUS), 2),
            "throttledSec": round(after["throttledSec"] - before["throttledSec"], 3), "memoryMb": round(after["memory"] / 2**20)}


def summary(rows: list[dict], workers_per_second: list[int], workers: int, duration: int, status: str) -> dict:
    load, idle, warm_up = ([r["cpuPct"] for r in rows if r["phase"] == phase] for phase in ("run", "idle", "warm-up"))
    full = [i for i, n in enumerate(workers_per_second) if n == workers]
    span = workers_per_second[full[0]:full[-1] + 1] if full else []
    complete = len(full) / max(1, len(span))
    p95 = float(np.percentile(load, 95))
    return {
        "status": status, "workers": workers, "seconds": len(workers_per_second), "secondsBetween": len(span), "secondsWithAllWorkersPct": round(100 * complete, 2),
        "cpuPctMean": round(statistics.mean(load), 1), "cpuPctP95": round(p95, 1), "cpuPctMax": max(load),
        "cpuPctIdle": round(statistics.mean(idle), 1), "cpuPctWarmUpMax": max(warm_up, default=None), "throttledSec": round(sum(r["throttledSec"] for r in rows if r["phase"] == "run"), 2),
        "memoryMbMax": max(r["memoryMb"] for r in rows), "limitPct": LIMIT_PCT,
        "valid": status == "COMPLETED" and complete >= 0.99 and len(span) >= 0.95 * duration, "met": p95 < LIMIT_PCT,
    }


def watch(api: Api, run_id: int, counts: list[int], client: int) -> None:
    """Reads the run's live stream like an open run page, and counts the seconds that were pushed."""
    try:
        with api.opener.open(f"{api.base}/api/v1/runs/{run_id}/stream", timeout=60) as stream:
            for line in stream:
                counts[client] += line.strip() == b"event:second" or line.strip() == b"event: second"
    except OSError as error:
        print(f"  client {client} stopped watching: {error}", flush=True)


def measure(api: Api, site: Site, docker: list[str], container: str, workers: int, rate: int, duration: int, warm_up: int, clients: int, step: float) -> dict:
    first = look(docker, container)
    if first["cpus"] != CPUS:
        raise SystemExit(f"{container} may use {first['cpus']} CPUs; NFR-02 is about {CPUS}")
    wait_free(api, workers)
    rows, last = [], look(docker, container)

    def sample(phase: str) -> None:
        nonlocal last
        time.sleep(step)
        now = look(docker, container)
        rows.append({"phase": phase, "atSec": round(now["clock"] - first["clock"], 1)} | between(last, now))
        last = now

    for _ in range(6):
        sample("idle")
    vus, scenario_id = rate // 8, scenario(api, "NFR-02", SCRIPT)

    def load(phase: str, seconds: int) -> tuple[dict, list[int]]:
        nonlocal last
        run_id = start_run(api, {"scenarioId": scenario_id, "targetUrl": site.target_url, "durationSec": seconds, "workers": workers,
                                 "profile": {"type": "constant-arrival-rate", "rate": rate, "preAllocatedVus": vus, "maxVus": 4 * vus}})
        counts = [0] * clients
        for client in range(clients):
            threading.Thread(target=watch, args=(api, run_id, counts, client), daemon=True).start()
        run = api.get(f"/api/v1/runs/{run_id}")["run"]
        while run["status"] not in ("RUNNING", *ENDED):
            time.sleep(0.5)
            run = api.get(f"/api/v1/runs/{run_id}")["run"]
        print(f"NFR-02 {phase}: run {run_id} {run['status']}, {rate} requests/s on {workers} workers for {seconds} s", flush=True)
        last = look(docker, container)
        end = time.time() + seconds - 2 * step  # the last value must not reach into the time after the load
        while time.time() < end:
            sample(phase)
            if len(rows) % 12 == 0:
                print(f"  {rows[-1]['atSec']:.0f} s: {rows[-1]['cpuPct']} % CPU, {rows[-1]['memoryMb']} MB", flush=True)
        return wait_end(api, run_id, 120), counts

    if warm_up:
        load("warm-up", warm_up)
        wait_free(api, workers)
    details, counts = load("run", duration)
    run = details["run"]
    seconds = [s["workers"] for s in api.get(f"/api/v1/runs/{run['id']}/metrics")]
    write_csv("nfr02.csv", rows)
    return {"runId": run["id"], "rate": rate, "durationSec": duration, "warmUpSec": warm_up, "liveClients": clients, "secondsPushedPerClient": counts} \
        | summary(rows, seconds, workers, duration, run["status"]) \
        | {"rps": (details["summary"] or {}).get("rps"), "errorRate": (details["summary"] or {}).get("errorRate")}


def main() -> None:
    for stream in (sys.stdout, sys.stderr):
        stream.reconfigure(encoding="utf-8")
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("--workers", type=int, default=8)
    parser.add_argument("--rate", type=int, default=800, help="requests per second of all workers together")
    parser.add_argument("--duration", type=int, default=600)
    parser.add_argument("--warm-up", type=int, default=120, help="seconds of the run before, which does not count; 0 = none")
    parser.add_argument("--clients", type=int, default=5, help="clients that watch the run live")
    parser.add_argument("--container", default="ltp-qa-control-1")
    parser.add_argument("--out", type=Path, default=stage.RESULTS)
    args = parser.parse_args()
    stage.use_results(args.out.resolve())
    site = Site()
    api = connect(site)
    result = measure(api, site, ["docker"], args.container, args.workers, args.rate, args.duration, args.warm_up, args.clients, step=5)
    write_json("nfr02.json", result | {"environment": environment(api, site)})
    print(f"NFR-02: CPU mean {result['cpuPctMean']} %, p95 {result['cpuPctP95']} %, highest {result['cpuPctMax']} % of {CPUS} CPUs "
          f"(limit {LIMIT_PCT} %); idle {result['cpuPctIdle']} %; {result['secondsWithAllWorkersPct']} % of the seconds in between with all {args.workers} workers; "
          f"run {result['status']}" + ("" if result["valid"] else "  → DOES NOT COUNT"))


if __name__ == "__main__":
    main()
