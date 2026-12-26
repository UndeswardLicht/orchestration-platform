"""KPI-3: does the platform scale with its workers, and does a run survive the loss of one? (NFR-04)

    scale  the highest request rate that 1, 2 and 4 workers hold; its first search with 1 worker is the
           single-generator ceiling (T-10)
    kill   a worker's container is killed in the middle of a run; how fast is it noticed and replaced?

"Holds a rate" was fixed before the measurements: at least 98 % of the requested rate is reached, under 1 % of
the requests fail, and p95 is at most 1.5 times the p95 at light load. The last part matters because an
overloaded k6 often still reaches the rate, but measures response times that are its own.

A rate that was not held is measured a second time and counts as missed only if it is not held again: in the dry run a
single stall of about a second was enough to miss 98 % in the 28 measured seconds, and one such run ended a whole search.
"""

from __future__ import annotations

import random
import statistics
import time
from dataclasses import dataclass
from typing import Callable

from stage import ENDED, NL, Api, DemoTarget, Site, instant, run, scenario, wait_end, wait_free, write_csv

MIN_REACHED = 0.98
MAX_ERROR_RATE = 0.01
MAX_P95_FACTOR = 1.5
MAX_RATE = 100_000  # the platform's own bound of the rate limit setting
PRECISION = 0.05
SCRIPT = NL.join(["import http from 'k6/http';", "export default function () {", "  http.get(__ENV.BASE_URL + '/products');", "}", ""])

# ---- the search ---------------------------------------------------------------------------------------------


def why_not_held(rate: int, status: str, rps: float | None, error_rate: float | None, p95: float | None, light_p95: float) -> str:
    """Empty if the rate was held, else the first criterion it missed."""
    if status != "COMPLETED" or rps is None or p95 is None:
        return f"run {status}"
    if rps < MIN_REACHED * rate:
        return f"reached {rps / rate:.1%} of the rate"
    if (error_rate or 0) >= MAX_ERROR_RATE:
        return f"{error_rate:.2%} of the requests failed"
    if p95 > MAX_P95_FACTOR * light_p95:
        return f"p95 is {p95 / light_p95:.2f} times the p95 at light load"
    return ""


def search(holds: Callable[[int], bool], start: int, ceiling: int = MAX_RATE, grow: float = 1.5, lowest: int = 10) -> int:
    """The highest rate that `holds`, to PRECISION: in steps of `grow` until one rate holds and a higher one does
    not, then halving the gap between them. 0 if not even `lowest` holds."""
    held, missed, rate = 0, 0, min(start, ceiling)
    while True:
        if holds(rate):
            held = rate
        else:
            missed = rate
        if held >= ceiling or (missed and missed <= lowest):
            return held
        if held and missed:
            if missed - held <= max(1, PRECISION * missed):
                return held
            rate = (held + missed) // 2
        elif held:
            rate = min(ceiling, int(held * grow))
        else:
            rate = max(lowest, int(missed / grow))


def twice(measure: Callable[[int], bool]) -> Callable[[int], bool]:
    """Holds if one of at most two measurements does."""
    return lambda rate: measure(rate) or measure(rate)


# ---- scale --------------------------------------------------------------------------------------------------


@dataclass
class Load:
    api: Api
    site: Site
    scenario_id: int
    duration: int

    def start(self, workers: int, rate: int) -> int:
        vus = max(workers, rate // 8)  # 125 ms per request at the start; k6 adds more up to 4 times that
        return self.api.expect(202, "POST", "/api/v1/runs", {
            "scenarioId": self.scenario_id, "targetUrl": self.site.target_url, "durationSec": self.duration, "workers": workers,
            "profile": {"type": "constant-arrival-rate", "rate": rate, "preAllocatedVus": vus, "maxVus": 4 * vus}})["runId"]

    def measure(self, workers: int, rate: int) -> dict:
        """One run at this rate. A run that did not complete is tried a second time before it counts."""
        for attempt in (1, 2):
            wait_free(self.api, workers, 180)  # a worker that lost its heartbeat under load has to come back first
            run_id = self.start(workers, rate)
            details = wait_end(self.api, run_id, self.duration + 180)
            if details["run"]["status"] == "COMPLETED" or attempt == 2:
                break
            print(f"  run {run_id} {details['run']['status']}: {details['run'].get('failureReason')}; once more", flush=True)
        summary = details["summary"] or {}
        return {"runId": run_id, "status": details["run"]["status"], "failureReason": details["run"].get("failureReason") or "",
                **{k: summary.get(k) for k in ("rps", "errorRate", "p95", "p99", "requests")}}


def scale(api: Api, site: Site, reps: int, seed: int, workers: list[int], duration: int, light_rate: int, first_rate: int, max_rate: int,
          k6_cpus: float | None = None) -> None:
    limits = api.get("/api/v1/settings/limits")
    before = {k: limits[k] for k in ("maxRps", "maxDurationSec", "k6Cpus", "k6MemoryMb", "warmupSec")}
    if duration < before["warmupSec"] + 10:
        raise SystemExit(f"--duration must leave at least 10 s after the warm-up of {before['warmupSec']} s")
    warn_about_raw_archive(site)
    load = Load(api, site, scenario(api, "KPI-3 scale", SCRIPT), duration)
    probes: list[dict] = []
    results: list[dict] = []
    try:
        # A run may ask for more than the platform's own rate limit allows; put back below, whatever happens
        api.expect(200, "PUT", "/api/v1/settings/limits", before | {"maxRps": MAX_RATE} | ({"k6Cpus": k6_cpus} if k6_cpus else {}))
        load.measure(1, light_rate)  # warms the Demo Target up
        light = load.measure(1, light_rate)
        if light["status"] != "COMPLETED":
            raise RuntimeError(f"the light-load run {light['runId']} ended {light['status']}: {light['failureReason']}")
        light_p95 = light["p95"]
        print(f"KPI-3 light load: {light_rate} requests/s on 1 worker, p95 {light_p95:.1f} ms → limit {MAX_P95_FACTOR * light_p95:.1f} ms", flush=True)
        last: dict[int, int] = {}
        for rep in range(1, reps + 1):
            order = list(workers)
            if rep > 1:  # the first round goes up, because each count's search starts from the one before
                random.Random(seed + rep).shuffle(order)
            for n in order:
                known = last.get(n) or next((last[m] * n // m for m in sorted(last, reverse=True) if last[m]), 0)

                def measured(rate: int) -> bool:
                    result = load.measure(n, rate)
                    reason = why_not_held(rate, result["status"], result["rps"], result["errorRate"], result["p95"], light_p95)
                    probes.append({"rep": rep, "workers": n, "rate": rate, "held": not reason, "reason": reason, "lightP95": light_p95} | result)
                    write_csv("kpi3-probes.csv", probes)
                    shown = f"p95 {result['p95']:.1f} ms" if result["p95"] is not None else "no results"
                    print(f"KPI-3 round {rep}, {n} worker(s): {rate} requests/s, {shown} → {'held' if not reason else 'not held: ' + reason}", flush=True)
                    return not reason

                best = search(twice(measured), int(known * 0.85) or first_rate * n, max_rate)
                last[n] = best
                results.append({"rep": rep, "workers": n, "maxRps": best, "atCeiling": best >= max_rate,
                                "probes": sum(p["rep"] == rep and p["workers"] == n for p in probes)})
                write_csv("kpi3-scale.csv", results)
                print(f"KPI-3 round {rep}: {n} worker(s) hold {best} requests/s", flush=True)
    finally:
        api.expect(200, "PUT", "/api/v1/settings/limits", before)
    print_scale(results)


def print_scale(results: list[dict]) -> None:
    medians = {n: statistics.median(int(r["maxRps"]) for r in results if int(r["workers"]) == n) for n in sorted({int(r["workers"]) for r in results})}
    print("KPI-3 scale (median of the rounds; efficiency = RPS(N) / (N × RPS(1)), target ≥ 0.8 with 4 workers)")
    for n, rps in medians.items():
        share = f", efficiency {rps / (n * medians[1]):.2f}" if medians.get(1) else ""
        print(f"  {n} worker(s): {rps:.0f} requests/s{share}")


def warn_about_raw_archive(site: Site) -> None:
    """Keeping k6's raw output costs the workers CPU, so it lowers the ceiling that is measured here."""
    for docker in site.worker_dockers:
        try:
            names = run([*docker, "ps", "--filter", "label=com.docker.compose.service=worker", "--format", "{{.Names}}"]).splitlines()
            env = [line for name in names for line in run([*docker, "exec", name, "env"]).splitlines()]
        except RuntimeError as unreachable:  # only a warning is lost: scale needs the platform, not the machines
            print(f"KPI-3: could not check a worker's machine for LTP_RAW_ARCHIVE_DIR: {unreachable}", flush=True)
            continue
        if any(line.partition("=")[0] == "LTP_RAW_ARCHIVE_DIR" and line.partition("=")[2] for line in env):
            print("KPI-3 WARNING: the workers keep k6's raw output (LTP_RAW_ARCHIVE_DIR), which lowers what they can do; "
                  "on the QA stack: LTP_QA_RAW_ARCHIVE_DIR= sh testing/qa-env.sh up", flush=True)
            return


# ---- kill ---------------------------------------------------------------------------------------------------


def docker_of(site: Site, container: str) -> list[str]:
    """The docker command line of the machine a worker runs on. A worker's name is its container's short id."""
    for docker in site.worker_dockers:
        try:
            run([*docker, "inspect", "--format", "{{.State.Running}}", container])
            return docker
        except RuntimeError:
            continue
    raise RuntimeError(f"no machine of the site has a container {container}")


def poll(what: Callable[[], object], timeout: float, step: float = 0.2) -> object:
    """The first value of `what` that is not None, or None after timeout."""
    until = time.time() + timeout
    while time.time() < until:
        value = what()
        if value is not None:
            return value
        time.sleep(step)
    return None


def kill(api: Api, site: Site, reps: int, seed: int, duration: int, rate: int, workers: int = 2) -> None:
    load = Load(api, site, scenario(api, "KPI-3 kill", SCRIPT), duration)
    pick = random.Random(seed)
    rows: list[dict] = []
    for rep in range(1, reps + 1):
        wait_free(api, workers + 1, 180)  # one more than the run needs: the one that takes over
        run_id = load.start(workers, rate)
        segments = poll(lambda: started(api, run_id), 60)
        if segments is None:
            raise RuntimeError(f"run {run_id} did not start on every worker within 60 s")
        time.sleep(pick.uniform(15, 25))
        started(api, run_id)  # stops here if the run failed meanwhile: a kill would measure nothing
        victim = pick.choice(segments)
        docker = docker_of(site, victim["workerName"])
        before = time.time()
        run([*docker, "kill", victim["workerName"]])
        after = time.time()
        try:
            rows.append(observe(api, run_id, victim, docker, (before + after) / 2, after - before, duration) | {"rep": rep})
        finally:
            run([*docker, "start", victim["workerName"]])
        rows[-1] = {"rep": rows[-1].pop("rep")} | rows[-1]
        write_csv("kpi3-kill.csv", rows)
        r = rows[-1]
        print(f"KPI-3 kill {rep}/{reps}: run {run_id} segment {r['segment']}: LOST after {r['detectSec']} s, reissued after {r['reissueSec']} s, "
              f"load again after {r['loadAgainSec']} s → {r['status']}", flush=True)
    print_kill(rows)


def started(api: Api, run_id: int) -> list[dict] | None:
    """The run's segments once k6 runs on every worker. A run that ended before that never gets there."""
    details = api.get(f"/api/v1/runs/{run_id}")
    if details["run"]["status"] in ENDED:
        raise RuntimeError(f"run {run_id} ended {details['run']['status']} before a worker was killed: {details['run'].get('failureReason')}")
    segments = details["segments"]
    return segments if segments and all(s["status"] == "RUNNING" for s in segments) else None


def observe(api: Api, run_id: int, victim: dict, docker: list[str], killed: float, uncertainty: float, duration: int) -> dict:
    """What happens after the kill. LOST is seen by asking every 0.2 s, on this machine's clock; the times of the
    reissue come from the platform and the time of the kill from the worker's Docker engine, so those clocks must agree
    (one machine, or VMs that keep their clocks with NTP)."""

    def lost() -> tuple[float, str] | None:
        worker = next(w for w in api.get("/api/v1/workers") if w["id"] == victim["workerId"])
        return (time.time(), worker["lastHeartbeatAt"]) if worker["status"] == "LOST" else None

    def reissued() -> dict | None:
        segment = next(s for s in api.get(f"/api/v1/runs/{run_id}")["segments"] if s["index"] == victim["index"])
        return segment if segment["attempt"] > victim["attempt"] and segment["startedAt"] else None

    seen = poll(lost, 60)
    segment = poll(reissued, 60)
    died = run([*docker, "inspect", "--format", "{{.State.FinishedAt}}", victim["workerName"]])
    details = wait_end(api, run_id, duration + 180)
    summary = details["summary"] or {}

    def since(moment: str | None, start: str = died) -> float | None:
        return round((instant(moment) - instant(start)).total_seconds(), 2) if moment else None

    return {
        "runId": run_id, "segment": victim["index"], "killedAt": died, "killUncertaintySec": round(uncertainty, 2),
        "lastHeartbeatAt": seen[1] if seen else "", "detectSec": round(seen[0] - killed, 2) if seen else None,
        "reissuedAt": segment["assignedAt"] if segment else "", "reissueSec": since(segment["assignedAt"]) if segment else None,
        "heartbeatToReissueSec": since(segment["assignedAt"], seen[1]) if segment and seen else None,
        "loadAgainSec": since(segment["startedAt"]) if segment else None,
        "status": details["run"]["status"], "reassigned": details["run"]["reassigned"], "failureReason": details["run"].get("failureReason") or "",
        "gapSeconds": summary.get("gapSeconds"), "requests": summary.get("requests"), "p95": summary.get("p95"),
    }


def print_kill(rows: list[dict]) -> None:
    completed = sum(r["status"] == "COMPLETED" and r["reassigned"] for r in rows)
    print(f"KPI-3 kill: {completed} of {len(rows)} runs completed on another worker")
    for key, text, limit in (("detectSec", "kill → LOST", 15), ("reissueSec", "kill → reissued", 30)):
        values = [r[key] for r in rows if r[key] is not None]
        if values:
            print(f"  {text}: median {statistics.median(values):.1f} s, slowest {max(values):.1f} s; {sum(v <= limit for v in values)} of {len(rows)} within {limit} s (NFR-04)")
