"""T-10: how long does a person need for what the platform's verdict does, and how often is the person right?

The manual way of today: run k6 twice, read two end-of-test summaries, apply the rules by hand. The platform's side is
KPI-4 (time from the last report to the stored verdict). Design: README.md#t-10--comparison-by-hand.

    python testing/experiments/manual.py prepare     # k6 makes the pairs: about 6 minutes, needs the QA stack
    python testing/experiments/manual.py compare     # the person compares them, timed; stop with Ctrl+C, go on later
    python testing/experiments/manual.py report      # median time and number of right answers

Nothing in the files says which pairs are slower. The right answers are worked out in the report, from the same printed
numbers the person saw, so a pair that came out differently than planned does no harm.
"""

from __future__ import annotations

import argparse
import random
import re
import statistics
import subprocess
import sys
import time
from datetime import datetime, timezone
from pathlib import Path

import stage
from stage import NL, DemoTarget, Site, read_csv, write_csv, write_json

K6 = "grafana/k6:2.4.0"
NETWORK = "ltp-qa_targets"
TARGET = "http://demo-target:8090"
RATE, DURATION, VUS = 50, 15, 30
P95_PCT, ERROR_PP = 10.0, 1.0  # the rules: p95 at most +10 %, error rate at most +1 percentage point
PRACTICE = 0
# (latency factor, error rate) of the newer run; the older one always runs at 1.0 and without errors
CONDITIONS = [(1.0, 0.0)] * 5 + [(1.3, 0.0), (1.4, 0.0), (1.6, 0.0), (1.0, 0.03), (1.3, 0.04)]
SCRIPT = NL.join([
    "import http from 'k6/http';",
    f"export const options = {{ scenarios: {{ load: {{ executor: 'constant-arrival-rate', rate: {RATE}, timeUnit: '1s', "
    f"duration: '{DURATION}s', preAllocatedVUs: {VUS}, maxVUs: {VUS} }} }} }};",
    f"export default function () {{ http.get('{TARGET}/products'); }}", ""])


def folder() -> Path:
    return stage.RESULTS / "manual-pairs"


def summary_file(pair: int, run: str) -> Path:
    return folder() / f"pair-{pair:02}-{run}.txt"


def plan(seed: int) -> list[tuple[float, float]]:
    conditions = list(CONDITIONS)
    random.Random(seed).shuffle(conditions)
    return [(1.5, 0.0), *conditions]  # pair 0 is for practice


# ---- the numbers a person reads -----------------------------------------------------------------------------

UNIT_MS = {"µs": 0.001, "us": 0.001, "ms": 1.0, "s": 1000.0, "m": 60_000.0}


def milliseconds(text: str) -> float:
    """k6 writes 812.5µs, 47.13ms, 1.2s or 1m2s."""
    parts = re.findall(r"([\d.]+)(µs|us|ms|m|s)", text)
    if not parts:
        raise ValueError(f"not a duration: {text}")
    return sum(float(number) * UNIT_MS[unit] for number, unit in parts)


def numbers(summary: str) -> dict:
    p95 = re.search(r"http_req_duration\.*:.*?p\(95\)=(\S+)", summary)
    failed = re.search(r"http_req_failed\.*:\s*([\d.]+)%", summary)
    if not p95 or not failed:
        raise ValueError("this is not an end-of-test summary of k6")
    return {"p95Ms": round(milliseconds(p95[1]), 3), "errorPct": float(failed[1])}


def right_answer(older: dict, newer: dict) -> str:
    slower = newer["p95Ms"] > older["p95Ms"] * (1 + P95_PCT / 100)
    more_errors = newer["errorPct"] > older["errorPct"] + ERROR_PP
    return "fail" if slower or more_errors else "pass"


# ---- prepare ------------------------------------------------------------------------------------------------


def k6_summary() -> str:
    done = subprocess.run(["docker", "run", "--rm", "-i", "--network", NETWORK, K6, "run", "--no-color", "--quiet", "-"],
                          input=SCRIPT, capture_output=True, text=True, encoding="utf-8", timeout=DURATION + 90)
    if done.returncode:
        raise RuntimeError(f"k6 ended with {done.returncode}: {done.stderr[-400:]}")
    return done.stdout


def prepare(seed: int) -> None:
    if read_csv("manual.csv"):
        raise SystemExit("There are answers already (manual.csv): new pairs would not fit them. Use --out for a try.")
    folder().mkdir(parents=True, exist_ok=True)
    demo = DemoTarget(Site())
    pairs = plan(seed)
    try:
        demo.latency(1.0)
        k6_summary()  # a JVM that has just started answers slower: not a fair first run
        for pair, (factor, errors) in enumerate(pairs):
            for run, now, failing in (("older", 1.0, 0.0), ("newer", factor, errors)):
                demo.latency(now)
                demo.admin("POST", f"errors?rate={failing}")
                text = k6_summary()
                numbers(text)
                summary_file(pair, run).write_text(text, encoding="utf-8", newline=NL)
            print(f"  pair {pair} of {len(pairs) - 1} is ready", flush=True)
    finally:
        demo.reset()
    write_json("manual-setup.json", {
        "preparedAt": datetime.now(timezone.utc).isoformat(timespec="seconds"), "seed": seed, "pairs": len(pairs) - 1, "k6": K6,
        "rate": RATE, "durationSec": DURATION, "rules": {"p95MaxPct": P95_PCT, "errorRateMaxPp": ERROR_PP}})


# ---- compare ------------------------------------------------------------------------------------------------


def ask(prompt: str, allowed: dict[str, str]) -> str:
    while True:
        given = input(prompt).strip().lower()
        if given in allowed:
            return allowed[given]
        print("  Please type p or f.")


def compare() -> None:
    rows = read_csv("manual.csv")
    done = {int(row["pair"]) for row in rows}
    count = len(list(folder().glob("pair-*-newer.txt")))
    if not count:
        raise SystemExit("No pairs yet: run 'prepare' first.")
    print(f"""
You see two k6 summaries, the older run first. Does the newer run PASS?
  Rule 1: p95 of http_req_duration is at most {P95_PCT:g} % higher than in the older run
  Rule 2: the share in http_req_failed is at most {ERROR_PP:g} percentage point higher
Both rules hold: type p (pass). One is broken: type f (fail). A calculator is fine. Work at your normal speed.
The clock runs from Enter to your answer. Pair 0 is practice and does not count. Ctrl+C stops between pairs; nothing is lost.
""")
    for pair in range(count):
        if pair in done:
            continue
        input(f"{'Practice' if pair == PRACTICE else f'Pair {pair} of {count - 1}'}: press Enter to see it ")
        started = time.monotonic()
        for run in ("older", "newer"):
            print(f"{NL}======== pair {pair}, {run} run ========{NL}{summary_file(pair, run).read_text(encoding='utf-8')}")
        answer = ask("Does the newer run pass? p = pass, f = fail: ", {"p": "pass", "f": "fail"})
        rows.append({"pair": pair, "answer": answer, "seconds": round(time.monotonic() - started, 1)})
        write_csv("manual.csv", rows)
    print(f"{NL}All pairs are done. Thank you.")
    report()


# ---- report -------------------------------------------------------------------------------------------------


def report() -> dict:
    judged = []
    for row in read_csv("manual.csv"):
        pair = int(row["pair"])
        if pair == PRACTICE:
            continue
        older, newer = (numbers(summary_file(pair, run).read_text(encoding="utf-8")) for run in ("older", "newer"))
        expected = right_answer(older, newer)
        judged.append({
            "pair": pair, "answer": row["answer"], "expected": expected, "right": row["answer"] == expected, "seconds": float(row["seconds"]),
            "p95OlderMs": older["p95Ms"], "p95NewerMs": newer["p95Ms"], "errorOlderPct": older["errorPct"], "errorNewerPct": newer["errorPct"]})
    if not judged:
        raise SystemExit("No answers yet: run 'compare' first.")
    times = [row["seconds"] for row in judged]
    result = {
        "pairs": len(judged), "medianSec": round(statistics.median(times), 1), "minSec": min(times), "maxSec": max(times),
        "right": sum(row["right"] for row in judged),
        "missed": sum(row["expected"] == "fail" and not row["right"] for row in judged),
        "falseAlarms": sum(row["expected"] == "pass" and not row["right"] for row in judged)}
    write_csv("manual-judged.csv", judged)
    write_json("manual.json", result)
    print(f"T-10 by hand: median {result['medianSec']} s per pair ({result['minSec']} to {result['maxSec']} s), {result['right']} of "
          f"{result['pairs']} right, {result['missed']} slower runs missed, {result['falseAlarms']} false alarms")
    return result


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("what", choices=["prepare", "compare", "report"])
    parser.add_argument("--seed", type=int, default=10)
    parser.add_argument("--out", type=Path, help="another folder for the pairs and answers, for a try")
    args = parser.parse_args()
    if hasattr(sys.stdout, "reconfigure"):
        sys.stdout.reconfigure(encoding="utf-8", errors="replace")  # k6 prints µ, which an old Windows console cannot
    if args.out:
        stage.use_results(args.out)
    if args.what == "prepare":
        prepare(args.seed)
    elif args.what == "compare":
        try:
            compare()
        except (KeyboardInterrupt, EOFError):
            print(f"{NL}Stopped. The same command goes on with the next pair.")
    else:
        report()


if __name__ == "__main__":
    main()
