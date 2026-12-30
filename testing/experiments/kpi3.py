"""KPI-3: does the platform scale with its workers, and does a run survive the loss of one? (NFR-04)

    scale  the highest request rate that 1, 2 and 4 workers hold; its first search with 1 worker is the
           single-generator ceiling (T-10)
    kill   a worker's container is killed in the middle of a run; how fast is it noticed and replaced?

"Holds a rate" was fixed before the measurements: at least 98 % of the requested rate is reached, under 1 % of
the requests fail, and p95 is at most 1.5 times the p95 at light load. The last part matters because an
overloaded k6 often still reaches the rate, but measures response times that are its own.

A rate that was not held is measured a second time and counts as missed only if it is not held again: in the dry run a
single stall of about a second was enough to miss 98 % in the 28 measured seconds, and one such run ended a whole search.

A lost connection between this machine and the platform is waited out (stage.py). The load does not pass through this
machine, so `scale` is not affected. `kill` watches the loss of the worker from here: a repetition in which it could not
look for more than MAX_BLIND_SEC is repeated, whatever it measured. Both parts can be continued with --resume.
"""

from __future__ import annotations

import json
import random
import statistics
import time
from dataclasses import dataclass
from typing import Callable

import stage
from stage import ENDED, NL, Api, Deadline, LostConnection, Site, instant, read_csv, remote, run, scenario, start_run, wait_end, wait_free, write_csv, write_json

MIN_REACHED = 0.98
MAX_ERROR_RATE = 0.01
MAX_P95_FACTOR = 1.5
MAX_RATE = 100_000  # the platform's own bound of the rate limit setting
PRECISION = 0.05
MAX_BLIND_SEC = 3
SCALE_STATE, KILL_STATE = "kpi3-scale-state.json", "kpi3-kill-state.json"
SCRIPT = NL.join(["import http from 'k6/http';", "export default function () {", "  http.get(__ENV.BASE_URL + '/products');", "}", ""])


def saved(name: str) -> dict | None:
    path = stage.RESULTS / name
    return json.loads(path.read_text(encoding="utf-8")) if path.exists() else None


def state_to_resume(name: str, site: Site) -> dict:
    state = saved(name)
    if state is None:
        raise SystemExit(f"nothing to resume: {stage.RESULTS / name} does not exist")
    if state["target"] != site.target_url:
        raise SystemExit(f"{name} belongs to another stack ({state['target']}): resume with its --site")
    return state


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
        return start_run(self.api, {
            "scenarioId": self.scenario_id, "targetUrl": self.site.target_url, "durationSec": self.duration, "workers": workers,
            "profile": {"type": "constant-arrival-rate", "rate": rate, "preAllocatedVus": vus, "maxVus": 4 * vus}})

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


LIMITS = "/api/v1/settings/limits"


def limits_to_restore(api: Api, site: Site) -> dict:
    """The platform's limits before this experiment, also if one before it was cut off before it could put them back."""
    limits = api.get(LIMITS)
    earlier = saved(SCALE_STATE)
    if earlier and earlier["raised"] and earlier["target"] == site.target_url:
        print("KPI-3: an earlier experiment ended without putting the platform's limits back; its saved ones are used", flush=True)
        return earlier["limitsBefore"]
    if limits["maxRps"] >= MAX_RATE:
        raise SystemExit(f"the platform's rate limit is {limits['maxRps']}, the value KPI-3 sets while it runs: an experiment was cut off. "
                         "Continue it with --resume (and its --out), or set the limits back under Settings")
    return {k: limits[k] for k in ("maxRps", "maxDurationSec", "k6Cpus", "k6MemoryMb", "warmupSec")}


def scale(api: Api, site: Site, resume: bool = False, **settings) -> None:
    """Settings: reps, seed, workers, duration, lightRate, firstRate, maxRate, k6Cpus. With `resume` those of the start count."""
    if resume:
        state, probes, results = state_to_resume(SCALE_STATE, site), read_csv("kpi3-probes.csv"), read_csv("kpi3-scale.csv")
        print(f"KPI-3 scale goes on with the settings it was started with: {len(results)} of {state['reps'] * len(state['workers'])} searches done", flush=True)
        if len(results) == state["reps"] * len(state["workers"]) and not state["raised"]:
            return print_scale(results)
    else:
        before = limits_to_restore(api, site)
        if settings["duration"] < before["warmupSec"] + 10:
            raise SystemExit(f"--duration must leave at least 10 s after the warm-up of {before['warmupSec']} s")
        state = settings | {"target": site.target_url, "limitsBefore": before, "raised": False, "lightP95": None,
                            "scenarioId": scenario(api, "KPI-3 scale", SCRIPT)}
        probes, results = [], []
        stage.set_aside("kpi3-probes.csv", "kpi3-scale.csv")
    warn_about_raw_archive(site)
    try:
        # A run may ask for more than the platform's own rate limit allows; put back below, or by --resume if this machine goes off
        state["raised"] = True
        write_json(SCALE_STATE, state)
        api.expect(200, "PUT", LIMITS, state["limitsBefore"] | {"maxRps": MAX_RATE} | ({"k6Cpus": state["k6Cpus"]} if state["k6Cpus"] else {}))
        rounds(Load(api, site, state["scenarioId"], state["duration"]), state, probes, results)
    finally:
        api.expect(200, "PUT", LIMITS, state["limitsBefore"])
        state["raised"] = False
        write_json(SCALE_STATE, state)
    print_scale(results)


def rounds(load: Load, state: dict, probes: list[dict], results: list[dict]) -> None:
    """Every search that `results` does not hold yet. A search that was cut off first takes the answers of `probes`, so it
    goes on at the rate it had reached: the same answers lead to the same next rate."""
    light_rate = state["lightRate"]
    if state["lightP95"] is None:
        load.measure(1, light_rate)  # warms the Demo Target up
        light = load.measure(1, light_rate)
        if light["status"] != "COMPLETED":
            raise RuntimeError(f"the light-load run {light['runId']} ended {light['status']}: {light['failureReason']}")
        state["lightP95"] = light["p95"]
        write_json(SCALE_STATE, state)
    light_p95 = state["lightP95"]
    done = {(int(r["rep"]), int(r["workers"])): int(r["maxRps"]) for r in results}
    print(f"KPI-3 light load: {light_rate} requests/s on 1 worker, p95 {light_p95:.1f} ms → limit {MAX_P95_FACTOR * light_p95:.1f} ms", flush=True)
    last: dict[int, int] = {}
    for rep in range(1, state["reps"] + 1):
        order = list(state["workers"])
        if rep > 1:  # the first round goes up, because each count's search starts from the one before
            random.Random(state["seed"] + rep).shuffle(order)
        for n in order:
            if (rep, n) in done:
                last[n] = done[rep, n]
                continue
            answers = [p for p in probes if (int(p["rep"]), int(p["workers"])) == (rep, n)]
            known = last.get(n) or next((last[m] * n // m for m in sorted(last, reverse=True) if last[m]), 0)

            def measured(rate: int) -> bool:
                if answers:
                    answer = answers.pop(0)
                    if int(answer["rate"]) != rate:
                        raise RuntimeError(f"kpi3-probes.csv does not fit: {answer['rate']} instead of {rate} requests/s")
                    return str(answer["held"]) == "True"
                result = load.measure(n, rate)
                reason = why_not_held(rate, result["status"], result["rps"], result["errorRate"], result["p95"], light_p95)
                probes.append({"rep": rep, "workers": n, "rate": rate, "held": not reason, "reason": reason, "lightP95": light_p95} | result)
                write_csv("kpi3-probes.csv", probes)
                shown = f"p95 {result['p95']:.1f} ms" if result["p95"] is not None else "no results"
                print(f"KPI-3 round {rep}, {n} worker(s): {rate} requests/s, {shown} → {'held' if not reason else 'not held: ' + reason}", flush=True)
                return not reason

            best = search(twice(measured), int(known * 0.85) or state["firstRate"] * n, state["maxRate"])
            last[n] = best
            results.append({"rep": rep, "workers": n, "maxRps": best, "atCeiling": best >= state["maxRate"],
                            "probes": sum((int(p["rep"]), int(p["workers"])) == (rep, n) for p in probes)})
            write_csv("kpi3-scale.csv", results)
            print(f"KPI-3 round {rep}: {n} worker(s) hold {best} requests/s", flush=True)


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
            ids = run([*docker, "ps", "--quiet", "--filter", "label=com.docker.compose.service=worker"]).splitlines()
            env = [line for id in ids for line in run([*docker, "exec", id, "env"]).splitlines()]
        except RuntimeError as unreachable:  # only a warning is lost: scale needs the platform, not the machines
            print(f"KPI-3: could not check a worker's machine for LTP_RAW_ARCHIVE_DIR: {unreachable}", flush=True)
            continue
        if any(line.partition("=")[0] == "LTP_RAW_ARCHIVE_DIR" and line.partition("=")[2] for line in env):
            print("KPI-3 WARNING: the workers keep k6's raw output (LTP_RAW_ARCHIVE_DIR), which lowers what they can do; "
                  "on the QA stack: LTP_QA_RAW_ARCHIVE_DIR= sh testing/qa-env.sh up", flush=True)
            return


# ---- kill ---------------------------------------------------------------------------------------------------


class Blind(Exception):
    """The repetition says nothing about the platform, because this machine could not watch it."""


def machine_of(site: Site, container: str) -> int:
    """The position in site.worker_dockers of the machine a worker runs on. A worker's name is its container's short id."""
    for ask in (run, remote):  # first without waiting for a machine that is away: it may not be the one
        lost = False
        for position, docker in enumerate(site.worker_dockers):
            try:
                ask([*docker, "inspect", container])
                return position
            except LostConnection:
                lost = True
            except RuntimeError:
                continue
        if not lost:
            break
    raise RuntimeError(f"no machine of the site has a container {container}")


def finished_at(docker: list[str], container: str) -> str:
    """When the container last stopped, by its Docker engine's clock. Read from the whole answer instead of with a
    --format template: Git Bash's ssh takes the braces of {{…}} away, so Docker would answer with the template's text."""
    return json.loads(remote([*docker, "inspect", container]))[0]["State"]["FinishedAt"]


def kill_time(died: str, before: float, after: float) -> float:
    """The kill on this machine's clock. Over ssh the command takes 2 s and more, nearly all of it to sign in, so its middle
    would be a second too early. Docker's own time is exact; if the clocks disagree, the command's start and end bound it."""
    return min(max(instant(died).timestamp(), before), after)


def poll(what: Callable[[], object], timeout: float, step: float = 0.2) -> object:
    """The first value of `what` that is not None, or None after timeout."""
    deadline = Deadline(timeout)
    while not deadline.passed():
        value = what()
        if value is not None:
            return value
        time.sleep(step)
    return None


def kill(api: Api, site: Site, resume: bool = False, **settings) -> None:
    """Settings: reps, seed, duration, rate, workers. With `resume` those of the start count."""
    if resume:
        state, rows = state_to_resume(KILL_STATE, site), read_csv("kpi3-kill.csv")
        print(f"KPI-3 kill goes on with the settings it was started with: {len(rows)} of {state['reps']} repetitions done", flush=True)
        start_victim(site, state)
    else:
        earlier = saved(KILL_STATE)
        if earlier and earlier["target"] == site.target_url:
            start_victim(site, earlier)  # an experiment that was cut off may have left a worker stopped
        state, rows = settings | {"target": site.target_url, "scenarioId": scenario(api, "KPI-3 kill", SCRIPT), "victim": None}, []
        stage.set_aside("kpi3-kill.csv")
        write_json(KILL_STATE, state)
    load = Load(api, site, state["scenarioId"], state["duration"])
    for rep in range(len(rows) + 1, state["reps"] + 1):
        pick = random.Random(f"{state['seed']}-{rep}")
        for attempt in range(1, 11):
            try:
                r = one_kill(load, site, state, pick)
                break
            except Blind as blind:
                print(f"KPI-3 kill {rep}/{state['reps']}: {blind}; repeated ({attempt} of 10)", flush=True)
        else:
            raise RuntimeError(f"repetition {rep}: the connection was lost 10 times; continue with --resume when it is stable")
        rows.append({"rep": rep} | r | {"repeats": attempt - 1})
        write_csv("kpi3-kill.csv", rows)
        print(f"KPI-3 kill {rep}/{state['reps']}: run {r['runId']} segment {r['segment']}: LOST after {r['detectSec']} s, reissued after {r['reissueSec']} s, "
              f"load again after {r['loadAgainSec']} s → {r['status']}", flush=True)
    print_kill(rows)


def one_kill(load: Load, site: Site, state: dict, pick: random.Random) -> dict:
    api, workers = load.api, state["workers"]
    wait_free(api, workers + 1, 180)  # one more than the run needs: the one that takes over
    run_id = load.start(workers, state["rate"])
    segments = poll(lambda: started(api, run_id), 60)
    if segments is None:
        raise RuntimeError(f"run {run_id} did not start on every worker within 60 s")
    running, pause = time.time(), pick.uniform(15, 25)
    time.sleep(pause)
    victim = pick.choice(segments)
    position = machine_of(site, victim["workerName"])
    if api.get(f"/api/v1/runs/{run_id}")["run"]["status"] == "COMPLETED" or time.time() - running > pause + 20:
        raise Blind(f"run {run_id}: too late to kill a worker, too little of the run is left")
    started(api, run_id)  # stops here if the run failed meanwhile: a kill would measure nothing
    docker = site.worker_dockers[position]
    # Saved before the kill: whatever happens to this machine, --resume starts the worker again
    state["victim"] = {"machine": position, "container": victim["workerName"]}
    write_json(KILL_STATE, state)
    try:
        before = time.time()
        try:
            run([*docker, "kill", victim["workerName"]])
        except LostConnection as lost:
            raise Blind(f"run {run_id}: {lost} during the kill") from lost
        after = time.time()
        return observe(api, run_id, victim, docker, before, after, state["duration"])
    finally:
        start_victim(site, state)
        wait_end(api, run_id, state["duration"] + 180)


def start_victim(site: Site, state: dict) -> None:
    if state["victim"]:
        remote([*site.worker_dockers[state["victim"]["machine"]], "start", state["victim"]["container"]])
        state["victim"] = None
        write_json(KILL_STATE, state)


def started(api: Api, run_id: int) -> list[dict] | None:
    """The run's segments once k6 runs on every worker. A run that ended before that never gets there."""
    details = api.get(f"/api/v1/runs/{run_id}")
    if details["run"]["status"] in ENDED:
        raise RuntimeError(f"run {run_id} ended {details['run']['status']} before a worker was killed: {details['run'].get('failureReason')}")
    segments = details["segments"]
    return segments if segments and all(s["status"] == "RUNNING" for s in segments) else None


def observe(api: Api, run_id: int, victim: dict, docker: list[str], before: float, after: float, duration: int) -> dict:
    """What happens after the kill, whose command ran from `before` to `after`. LOST is seen by asking every 0.2 s, on this
    machine's clock; the times of the reissue come from the platform and the time of the kill from the worker's Docker
    engine, so those clocks must agree (one machine, or machines that keep their clocks with NTP)."""
    alive = time.time()  # the last time this machine saw that the worker was not LOST yet

    def lost() -> tuple[float, str] | None:
        nonlocal alive
        asked = time.time()
        worker = next(w for w in api.get("/api/v1/workers") if w["id"] == victim["workerId"])
        if worker["status"] == "LOST":
            return time.time(), worker["lastHeartbeatAt"]
        alive = asked
        return None

    def reissued() -> dict | None:
        segment = next(s for s in api.get(f"/api/v1/runs/{run_id}")["segments"] if s["index"] == victim["index"])
        return segment if segment["attempt"] > victim["attempt"] and segment["startedAt"] else None

    seen = poll(lost, 60)
    if seen and seen[0] - alive > MAX_BLIND_SEC:
        raise Blind(f"run {run_id}: no look at the worker for {seen[0] - alive:.0f} s around its loss")
    segment = poll(reissued, 60)
    died = finished_at(docker, victim["workerName"])
    killed = kill_time(died, before, after)
    details = wait_end(api, run_id, duration + 180)
    summary = details["summary"] or {}

    def since(moment: str | None, start: str = died) -> float | None:
        return round((instant(moment) - instant(start)).total_seconds(), 2) if moment else None

    return {
        "runId": run_id, "segment": victim["index"], "killedAt": died, "killUncertaintySec": round(after - before, 2),
        "lastHeartbeatAt": seen[1] if seen else "", "detectSec": round(seen[0] - killed, 2) if seen else None,
        "detectUncertaintySec": round(seen[0] - alive, 2) if seen else None,
        "reissuedAt": segment["assignedAt"] if segment else "", "reissueSec": since(segment["assignedAt"]) if segment else None,
        "heartbeatToReissueSec": since(segment["assignedAt"], seen[1]) if segment and seen else None,
        "loadAgainSec": since(segment["startedAt"]) if segment else None,
        "status": details["run"]["status"], "reassigned": details["run"]["reassigned"], "failureReason": details["run"].get("failureReason") or "",
        "gapSeconds": summary.get("gapSeconds"), "requests": summary.get("requests"), "p95": summary.get("p95"),
    }


def print_kill(rows: list[dict]) -> None:
    completed = sum(r["status"] == "COMPLETED" and str(r["reassigned"]) == "True" for r in rows)
    print(f"KPI-3 kill: {completed} of {len(rows)} runs completed on another worker")
    for key, text, limit in (("detectSec", "kill → LOST", 15), ("reissueSec", "kill → reissued", 30)):
        values = [float(r[key]) for r in rows if r[key] not in (None, "")]
        if values:
            print(f"  {text}: median {statistics.median(values):.1f} s, slowest {max(values):.1f} s; {sum(v <= limit for v in values)} of {len(rows)} within {limit} s (NFR-04)")
