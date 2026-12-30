"""KPI-1 (does the verdict find real regressions and ignore noise?) and KPI-4 (how fast is the verdict?).

Design (testing/experiments/README.md#kpi-1--regression-detection): one baseline run at the Demo Target's normal
speed, then trials. A trial is a PAIR of runs in a row with the same injected slowdown, because the rule
asks for 2 broken runs in a row (US-14) and shuffling single runs would hardly ever put two alike next to each
other. One pair answers both questions:
  - without confirmation: was the rule broken on the pair's first run? (a rule that needs 1 run fails exactly then)
  - with confirmation:    did the platform FAIL the pair's second run? It does only if both runs broke the rule,
                          whatever the pair before did, because the rule needs just 2 runs.
The four conditions are shuffled within blocks of four, so a slow drift of the machine meets all of them alike.
"""

from __future__ import annotations

import json
import random
import statistics
import time
from dataclasses import dataclass

import stage
from stage import NL, Api, Deadline, DemoTarget, Site, instant, read_csv, scenario, start_run, wait_end, wait_free, write_csv, write_json

CONDITIONS = {"A/A": 1.0, "+10 %": 1.1, "+20 %": 1.2, "+50 %": 1.5}
CONFIRM_RUNS = 2
COMPARED = ("PASS", "WARN", "FAIL")
VERDICT_LIMIT_SEC = 5
STATE = "kpi1-state.json"

SCRIPT = NL.join(["import http from 'k6/http';", "export default function () {", "  http.get(__ENV.BASE_URL + '/products');", "}", ""])


@dataclass(frozen=True)
class Trial:
    number: int
    condition: str
    factor: float


def plan(reps: int, seed: int) -> list[Trial]:
    """`reps` blocks, each with every condition once in random order."""
    order = random.Random(seed)
    conditions = []
    for _ in range(reps):
        block = list(CONDITIONS)
        order.shuffle(block)
        conditions += block
    return [Trial(i, c, CONDITIONS[c]) for i, c in enumerate(conditions, 1)]


def body(state: dict) -> dict:
    vus = max(state["workers"], state["rate"] // 4)  # 250 ms per request; the slowest condition needs about 75 ms on average
    return {"scenarioId": state["scenarioId"], "targetUrl": state["target"], "durationSec": state["duration"], "workers": state["workers"],
            "profile": {"type": "constant-arrival-rate", "rate": state["rate"], "preAllocatedVus": vus, "maxVus": 4 * vus}}


def one_run(api: Api, state: dict) -> dict:
    """Starts a run and waits until it has ended and its verdict is stored."""
    wait_free(api, state["workers"], 120)
    run_id = start_run(api, body(state))
    details = wait_end(api, run_id, state["duration"] + 180)
    deadline = Deadline(30)
    while details["verdict"] is None and not deadline.passed():
        time.sleep(0.5)
        details = api.get(f"/api/v1/runs/{run_id}")
    if details["verdict"] is None:
        raise RuntimeError(f"run {run_id} ({details['run']['status']}) has no verdict after 30 s")
    return details


def set_up(api: Api, site: Site, demo: DemoTarget, reps: int, seed: int, rate: int, duration: int, workers: int, tolerance: float) -> dict:
    """Scenario, one run to warm the Demo Target up, the baseline run, and the one rule of the experiment."""
    state = {"reps": reps, "seed": seed, "rate": rate, "duration": duration, "workers": workers, "tolerancePct": tolerance,
             "confirmRuns": CONFIRM_RUNS, "target": site.target_url, "scenarioId": scenario(api, "KPI-1", SCRIPT)}
    demo.latency(1.0)
    warm_up = one_run(api, state)["run"]  # a JVM that has just started answers slower: not a fair baseline
    print(f"KPI-1 warm-up: run {warm_up['id']} {warm_up['status']}", flush=True)
    baseline = one_run(api, state)
    run_id = baseline["run"]["id"]
    if baseline["run"]["status"] != "COMPLETED":
        raise RuntimeError(f"the baseline run {run_id} ended {baseline['run']['status']}: {baseline['run'].get('failureReason')}")
    api.expect(200, "POST", f"/api/v1/runs/{run_id}/baseline")
    # The baseline brings the default rules; only the p95 rule stays, so the run's verdict is this rule's result
    rules = f"/api/v1/scenarios/{state['scenarioId']}/rules"
    for rule in api.get(rules):
        if rule["metric"] == "P95":
            api.expect(200, "PUT", f"{rules}/{rule['id']}", {"metric": "P95", "operator": "LTE", "toleranceType": "PERCENT",
                                                             "tolerance": tolerance, "confirmRuns": CONFIRM_RUNS})
        else:
            api.expect(204, "DELETE", f"{rules}/{rule['id']}")
    left = [r["condition"] for r in api.get(rules)]
    if len(left) != 1:
        raise RuntimeError(f"expected one rule, the scenario has {left}")
    state |= {"baselineRunId": run_id, "baselineP95": baseline["summary"]["p95"], "rule": left[0]}
    print(f"KPI-1 baseline: run {run_id}, p95 {state['baselineP95']:.1f} ms; rule {left[0]}, fails on {CONFIRM_RUNS} runs in a row", flush=True)
    return state


def row(trial: Trial, position: int, details: dict, gate: str) -> dict:
    run, summary, verdict = details["run"], details["summary"] or {}, details["verdict"]
    rule = verdict["rules"][0] if verdict["rules"] else {}
    latency = None
    if verdict["lastReportAt"]:
        latency = round((instant(verdict["computedAt"]) - instant(verdict["lastReportAt"])).total_seconds() * 1000)
    return {
        "trial": trial.number, "run": position, "condition": trial.condition, "factor": trial.factor, "runId": run["id"],
        "status": run["status"], "compared": verdict["verdict"] in COMPARED, "verdict": verdict["verdict"], "gate": gate,
        "ruleStatus": rule.get("status", ""), "broken": bool(rule) and rule["status"] != "PASS", "inARow": rule.get("inARow", ""),
        "baselineP95": rule.get("baseline", ""), "p95": rule.get("actual", ""), "limitP95": rule.get("limit", ""), "diffPct": rule.get("diffPct", ""),
        "requests": summary.get("requests", ""), "rps": summary.get("rps", ""), "errorRate": summary.get("errorRate", ""),
        "lastReportAt": verdict["lastReportAt"] or "", "computedAt": verdict["computedAt"], "verdictLatencyMs": "" if latency is None else latency,
    }


def complete_trials(rows: list[dict]) -> set[int]:
    """Trials with both runs compared. A trial the experiment was stopped in is run again as a whole."""
    compared = [int(r["trial"]) for r in rows if str(r["compared"]) == "True"]
    return {t for t in compared if compared.count(t) == 2}


def kpi1(api: Api, site: Site, demo: DemoTarget, state: dict, rows: list[dict]) -> None:
    """Runs every trial that `rows` does not hold yet; kpi1.csv is written after each run (--resume goes on from it)."""
    trials = plan(state["reps"], state["seed"])
    done = complete_trials(rows)
    rows = [r for r in rows if int(r["trial"]) in done]
    started = time.time()
    todo = [t for t in trials if t.number not in done]
    try:
        for n, trial in enumerate(todo):
            demo.latency(trial.factor)
            for position in (1, 2):
                for attempt in range(1, 4):
                    details = one_run(api, state)
                    gate = api.get(f"/api/v1/runs/{details['run']['id']}/gate")["gate"]
                    result = row(trial, position, details, gate)
                    rows.append(result)
                    write_csv("kpi1.csv", rows)
                    if result["compared"]:
                        break
                    # not compared: it neither counts nor ends the rule's streak, so only this run is repeated
                    print(f"  run {result['runId']} {result['status']}, verdict {result['verdict']}: repeated ({attempt} of 3)", flush=True)
                else:
                    raise RuntimeError(f"trial {trial.number}: 3 runs in a row could not be compared")
                left = (time.time() - started) / (2 * n + position) * (2 * len(todo) - 2 * n - position) / 60
                print(f"KPI-1 {trial.number}/{len(trials)} {trial.condition} run {position}: run {result['runId']} p95 {result['p95']:.1f} ms "
                      f"({result['diffPct']:+.1f} %) → {result['verdict']}; about {left:.0f} min left", flush=True)
    finally:
        demo.reset()
    print_summary(rows)


def outcomes(rows: list[dict]) -> dict[str, dict]:
    """Per condition: trials, broken first runs (without confirmation), FAILed second runs (with it)."""
    result = {}
    for condition in CONDITIONS:
        pairs: dict[int, dict[int, dict]] = {}
        for r in rows:
            if r["condition"] == condition and str(r["compared"]) == "True":
                pairs.setdefault(int(r["trial"]), {})[int(r["run"])] = r
        full = [p for p in pairs.values() if len(p) == 2]
        runs = [r for p in full for r in p.values()]
        result[condition] = {
            "trials": len(full),
            "failsWithout": sum(str(p[1]["broken"]) == "True" for p in full),
            "failsWith": sum(p[2]["verdict"] == "FAIL" for p in full),
            "runs": len(runs),
            "brokenRuns": sum(str(r["broken"]) == "True" for r in runs),
        }
    return result


def print_summary(rows: list[dict]) -> None:
    print("KPI-1: share of trials that FAIL (A/A: false alarms, target ≤ 5 %; +20 % and +50 %: found, target ≥ 90 %)")
    for condition, o in outcomes(rows).items():
        if o["trials"]:
            print(f"  {condition:>6}: without confirmation {o['failsWithout']} of {o['trials']}, with confirmation {o['failsWith']} of {o['trials']} "
                  f"(all runs: {o['brokenRuns']} of {o['runs']} broke the rule)")


def start(api: Api, site: Site, demo: DemoTarget, resume: bool, **settings) -> None:
    if resume:
        path = stage.RESULTS / STATE
        if not path.exists():
            raise SystemExit(f"nothing to resume: {path} does not exist")
        state = json.loads(path.read_text(encoding="utf-8"))
        rows = read_csv("kpi1.csv")
        print(f"KPI-1 goes on with the settings it was started with: {len(complete_trials(rows))} of {len(CONDITIONS) * state['reps']} trials done")
    else:
        state, rows = set_up(api, site, demo, **settings), []
        stage.set_aside("kpi1.csv")
        write_json(STATE, state)
    kpi1(api, site, demo, state, rows)


def kpi4() -> None:
    """Time from the last worker report to the stored verdict, for every run of kpi1.csv (both times from the API)."""
    rows = [{"runId": r["runId"], "condition": r["condition"], "verdict": r["verdict"], "lastReportAt": r["lastReportAt"],
             "computedAt": r["computedAt"], "verdictLatencyMs": int(r["verdictLatencyMs"]),
             "within5s": int(r["verdictLatencyMs"]) <= VERDICT_LIMIT_SEC * 1000}
            for r in read_csv("kpi1.csv") if r["verdictLatencyMs"] != ""]
    if not rows:
        raise SystemExit("KPI-4 uses the runs of KPI-1: run kpi1 first")
    write_csv("kpi4.csv", rows)
    values = sorted(r["verdictLatencyMs"] for r in rows)
    print(f"KPI-4: {sum(r['within5s'] for r in rows)} of {len(rows)} verdicts within {VERDICT_LIMIT_SEC} s of the last worker report "
          f"(target 95 %); median {statistics.median(values):.0f} ms, slowest {values[-1]} ms")
