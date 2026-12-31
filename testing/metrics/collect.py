"""Collects the test metrics of every cycle, draws the charts and writes the dashboard (testing/metrics/README.md).

    python testing/metrics/collect.py                     reports from their usual places in the checkout
    python testing/metrics/collect.py --reports DIR       automated test reports from DIR (the CI job), searched recursively
    python testing/metrics/collect.py --out DIR           write metrics.json, charts/ and dashboard.md to DIR

Inputs (all in the repository, except the automated reports, which the build produces):
  testing/execution/cycle-*-results.csv            verdicts of the manual cases per cycle
  testing/manual/evidence/cycle-*/observations.json execution time of each manual case
  testing/execution/cycle-*/newman-junit.xml       API tests (Postman/Newman) per cycle
  testing/execution/defects.csv                    defects with severity, technique, status
  testing/traceability.csv                         requirement items → tests
  testing/experiments/results/kpi{2,5,6}.csv       KPI experiments
  TEST-*.xml, unit-junit.xml, e2e-junit.xml        JUnit reports of backend, web unit, e2e
  newman-junit.xml (only with --reports)           API tests of this pipeline run
  jacoco.csv                                       backend line coverage per module
Needs Python 3.11+ with matplotlib and numpy (pip install -r testing/metrics/requirements.txt).
"""

from __future__ import annotations

import argparse
import csv
import json
import re
import xml.etree.ElementTree as ET
from collections import Counter
from datetime import datetime, timezone
from pathlib import Path

import matplotlib

matplotlib.use("Agg")
import matplotlib.pyplot as plt  # noqa: E402

HERE = Path(__file__).resolve().parent
TESTING = HERE.parent
ROOT = TESTING.parent
PRIORITY_ORDER = ["P1", "P2", "P3", "P4"]

# Reference palette of the data-viz method (categorical slots 1–3; text inks; recessive grid)
BLUE, ORANGE, AQUA = "#257de0", "#f47230", "#00b894"
INK, INK_2, GRID = "#191919", "#666666", "#e6e6e6"


def read_csv(path: Path) -> list[dict]:
    if not path.exists():
        return []
    with path.open(encoding="utf-8") as f:
        return list(csv.DictReader(f))


def pct(part: float, whole: float) -> float | None:
    return round(100 * part / whole, 1) if whole else None


# ---- JUnit and JaCoCo ---------------------------------------------------------------------------------------


def junit(files: list[Path]) -> dict | None:
    """Totals of JUnit XML files (testsuite or testsuites roots)."""
    if not files:
        return None
    total = Counter()
    for f in files:
        root = ET.parse(f).getroot()
        suites = [root] if root.tag == "testsuite" else root.findall("testsuite")
        for s in suites:
            for key in ("tests", "failures", "errors", "skipped"):
                total[key] += int(float(s.get(key, 0) or 0))
            total["time"] += float(s.get("time", 0) or 0)
    total["passed"] = total["tests"] - total["failures"] - total["errors"] - total["skipped"]
    return {k: (round(v, 1) if k == "time" else int(v)) for k, v in total.items()} | {"files": len(files)}


def automated(reports: Path | None) -> dict:
    def find(pattern: str, *defaults: str) -> list[Path]:
        if reports:
            return sorted(reports.rglob(pattern))
        return sorted(p for d in defaults for p in ROOT.glob(d))

    backend = [p for p in find("TEST-*.xml", "*/target/surefire-reports/TEST-*.xml", "*/target/failsafe-reports/TEST-*.xml")]
    suites = {
        "Backend unit + integration (JUnit)": junit(backend),
        "Web unit + component (Vitest)": junit(find("unit-junit.xml", "web/reports/unit-junit.xml")),
        "Web e2e at 3 widths (Playwright)": junit(find("e2e-junit.xml", "web/reports/e2e-junit.xml")),
        # only with --reports (CI): locally the API tests are counted per cycle, from testing/execution/cycle-*/
        "API tests on the deployed stack (Newman)": junit(find("newman-junit.xml")),
    }
    coverage = {}
    for f in find("jacoco.csv", "*/target/site/jacoco/jacoco.csv"):
        rows = read_csv(f)
        if not rows:
            continue
        missed = sum(int(r["LINE_MISSED"]) for r in rows)
        covered = sum(int(r["LINE_COVERED"]) for r in rows)
        coverage[rows[0]["GROUP"]] = {"lines": missed + covered, "covered": covered, "pct": pct(covered, missed + covered)}
    return {"suites": {k: v for k, v in suites.items() if v}, "coverage": coverage}


# ---- cycles -------------------------------------------------------------------------------------------------


def found_position(defect: dict, cycles: list[str]) -> float:
    """When a defect was found, on the scale of the cycles: "cycle-2" is 1, "after cycle-2" (by a review or a
    session before the next cycle) is 1.5. An unknown value stops the script: the defect would be missing in the
    counts of open defects without anyone noticing."""
    found = defect["found_cycle"]
    name = found.removeprefix("after ")
    if name not in cycles:
        raise SystemExit(f"defects.csv: found_cycle of {defect['id']} is '{found}'; "
                         f"expected one of {', '.join(cycles)}, or 'after' and one of them")
    return cycles.index(name) + (0.5 if found != name else 0)


def cycle_metrics(name: str, cycles: list[str], defects: list[dict]) -> dict:
    results = read_csv(TESTING / "execution" / f"{name}-results.csv")
    index = cycles.index(name)
    earlier = {r["id"] for c in cycles[:index] for r in read_csv(TESTING / "execution" / f"{c}-results.csv")}
    obs_file = TESTING / "manual" / "evidence" / name / "observations.json"
    observations = json.loads(obs_file.read_text(encoding="utf-8")) if obs_file.exists() else {}
    manual = {}
    if results:
        n = len(results)
        by_priority = {}
        for p in PRIORITY_ORDER:
            rows = [r for r in results if r["priority"] == p]
            if rows:
                by_priority[p] = {"cases": len(rows), "passed": sum(r["verdict"] == "PASS" for r in rows),
                                  "passRate": pct(sum(r["verdict"] == "PASS" for r in rows), len(rows))}
        known = [r for r in results if r["id"] in earlier]
        manual = {
            "cases": n,
            "newCases": n - len(known),
            # The regression part: the only pass rate that compares two cycles case by case
            "knownPassRate": pct(sum(r["verdict"] == "PASS" for r in known), len(known)),
            "executed": sum(r["verdict"] in ("PASS", "FAIL") for r in results),
            "passed": sum(r["verdict"] == "PASS" for r in results),
            "passRate": pct(sum(r["verdict"] == "PASS" for r in results), n),
            "firstAttemptPassRate": pct(sum(r["first_attempt"] == "PASS" for r in results), n),
            "byPriority": by_priority,
            "helperMinutes": round(sum(o.get("durationMs", 0) for o in observations.values()) / 60000, 1),
        }
    newman = junit([TESTING / "execution" / name / "newman-junit.xml"] if (TESTING / "execution" / name / "newman-junit.xml").exists() else [])
    if newman:
        root = ET.parse(TESTING / "execution" / name / "newman-junit.xml").getroot()
        newman["requests"] = sum(1 for _ in root.iter("testsuite"))
    found = [d for d in defects if d["found_cycle"] == name]
    before = [d for d in defects if found_position(d, cycles) == index - 0.5]
    retested = [d for d in defects if d["retest_cycle"] == name and d["retest_result"]]
    return {
        "manual": manual,
        "api": newman,
        "defectsFound": len(found),
        "defectsFoundBySeverity": dict(Counter(d["severity"] for d in found)),
        "defectsFoundBefore": len(before),
        "defectsFoundBeforeBySeverity": dict(Counter(d["severity"] for d in before)),
        "retested": len(retested),
        "retestPassed": sum(d["retest_result"] == "PASS" for d in retested),
    }


def open_after(cycle_index: int, cycles: list[str], defects: list[dict]) -> dict:
    """Defects open at the end of a cycle: found up to it and not retested as passed up to it."""
    upto = set(cycles[: cycle_index + 1])
    still = [d for d in defects if found_position(d, cycles) <= cycle_index and not (d["retest_cycle"] in upto and d["retest_result"] == "PASS")]
    return {"all": len(still), "highOrCritical": sum(d["severity"] in ("High", "Critical") for d in still),
            "deferred": sum(d["status"] == "Deferred" for d in still)}


def risk_effect(cycle: str, defects: list[dict]) -> dict | None:
    """How fast defects come out if the cases run P1 first, compared with running them in ID order."""
    results = read_csv(TESTING / "execution" / f"{cycle}-results.csv")
    obs_file = TESTING / "manual" / "evidence" / cycle / "observations.json"
    if not results or not obs_file.exists():
        return None
    observations = json.loads(obs_file.read_text(encoding="utf-8"))
    case_defects = {d["id"] for d in defects if d["source"] == "manual case"}

    def curve(rows: list[dict]) -> list[tuple[float, int]]:
        seen, minutes, points = set(), 0.0, [(0.0, 0)]
        for r in rows:
            minutes += observations.get(r["id"], {}).get("durationMs", 0) / 60000
            seen |= {x for x in r["defects"].split(";") if x in case_defects}
            points.append((round(minutes, 2), len(seen)))
        return points

    by_id = sorted(results, key=lambda r: r["id"])
    by_priority = sorted(results, key=lambda r: (r["priority"], r["id"]))
    p1 = [r for r in results if r["priority"] == "P1"]
    all_minutes = sum(observations.get(r["id"], {}).get("durationMs", 0) for r in results) / 60000
    p1_minutes = sum(observations.get(r["id"], {}).get("durationMs", 0) for r in p1) / 60000
    found_by_p1 = {x for r in p1 for x in r["defects"].split(";") if x in case_defects}
    found_all = {x for r in results for x in r["defects"].split(";") if x in case_defects}
    return {
        "p1Cases": len(p1), "cases": len(results), "p1CaseShare": pct(len(p1), len(results)),
        "p1TimeShare": pct(p1_minutes, all_minutes),
        "defectsFoundByCases": len(found_all), "foundByP1": len(found_by_p1), "foundByP1Share": pct(len(found_by_p1), len(found_all)),
        "curvePriorityOrder": curve(by_priority), "curveIdOrder": curve(by_id),
    }


# ---- KPIs and traceability ----------------------------------------------------------------------------------


def kpis() -> dict:
    out = {}
    rows = read_csv(TESTING / "experiments" / "results" / "kpi2.csv")
    if rows:
        groups = {}
        for r in rows:
            key = f"{r['load']} · {r['workers']} worker" + ("s" if r["workers"] != "1" else "")
            g = groups.setdefault(key, {"runs": 0, "p95Platform": [], "p95Naive": [], "p99Platform": [], "p99Naive": []})
            g["runs"] += 1
            for q in ("p95", "p99"):
                g[f"{q}Platform"].append(float(r[f"{q}PlatformErrorPct"]))
                g[f"{q}Naive"].append(float(r[f"{q}NaiveErrorPct"]))
        summary = {k: {"runs": g["runs"]} | {f"{m}Max": round(max(v), 2) for m, v in g.items() if m != "runs"}
                   | {f"{m}Mean": round(sum(v) / len(v), 2) for m, v in g.items() if m != "runs"} for k, g in groups.items()}
        worst = max(max(g["p95Platform"] + g["p99Platform"]) for g in groups.values())
        out["kpi2"] = {"conditions": summary, "runs": len(rows), "worstPlatformErrorPct": round(worst, 2), "target": 5.0,
                       "met": worst <= 5.0}
    rows = read_csv(TESTING / "experiments" / "results" / "kpi5.csv")
    if rows:
        done = [r for r in rows if r["status"] == "COMPLETED"]
        out["kpi5"] = {"runs": len(rows), "completed": len(done), "completeCompleted": sum(r["complete"] == "True" for r in done),
                       "completeAll": sum(r["complete"] == "True" for r in rows),
                       "sharePct": pct(sum(r["complete"] == "True" for r in rows), len(rows)),
                       "incomplete": [f"{r['runId']}: {r['failedChecks']}" for r in rows if r["complete"] != "True"]}
        out["kpi5"]["met"] = out["kpi5"]["sharePct"] == 100.0
    rows = read_csv(TESTING / "experiments" / "results" / "kpi6.csv")
    if rows:
        groups = {}
        for r in rows:
            g = groups.setdefault(r["group"], {"attempts": 0, "accepted": 0})
            g["attempts"] += 1
            g["accepted"] += r["accepted"] == "True"
        # US-21: hosts that are not verified targets (never added, or added but not verified) are refused
        refused = [g for k, g in groups.items() if k.startswith("host ")]
        ok = groups.get("verified host", {})
        # T-06: such a script is accepted at the start; "accepted" is False when the run was stopped
        met = bool(refused) and all(g["accepted"] == 0 for g in refused) and ok.get("accepted") == ok.get("attempts") and \
            all(g["accepted"] == 0 for k, g in groups.items() if k.startswith(("over", "foreign"))) and \
            all(g["accepted"] == g["attempts"] for k, g in groups.items() if k.startswith("at the"))
        out["kpi6"] = {"groups": groups, "met": met}
    return out


def traceability() -> dict:
    rows = read_csv(TESTING / "traceability.csv")
    auto = lambda r: any(r[c] for c in ("backend_tests", "web_tests", "e2e_tests", "postman"))  # noqa: E731
    by_priority = {p: {"items": sum(r["priority"] == p for r in rows), "automated": sum(r["priority"] == p and auto(r) for r in rows)}
                   for p in PRIORITY_ORDER if any(r["priority"] == p for r in rows)}
    return {"items": len(rows), "automated": sum(auto(r) for r in rows), "manual": sum(bool(r["manual"]) for r in rows),
            "experiment": sum(bool(r["experiment"]) for r in rows), "partly": [r["req_id"] for r in rows if r["status"] != "covered"],
            "automatedPct": pct(sum(auto(r) for r in rows), len(rows)), "byPriority": by_priority}


# ---- charts -------------------------------------------------------------------------------------------------


def style(ax, title: str, ylabel: str | None = None) -> None:
    ax.set_title(title, loc="left", fontsize=11, color=INK, pad=10)
    if ylabel:
        ax.set_ylabel(ylabel, color=INK_2, fontsize=9)
    ax.spines[["top", "right", "left"]].set_visible(False)
    ax.spines["bottom"].set_color(GRID)
    ax.tick_params(colors=INK_2, labelsize=9, length=0)
    ax.grid(axis="y", color=GRID, linewidth=0.8)
    ax.set_axisbelow(True)


def save(fig, path: Path) -> str:
    fig.tight_layout()
    fig.savefig(path, dpi=150, facecolor="white")
    plt.close(fig)
    return path.name


def bars(ax, labels, series: list[tuple[str, list, str]], fmt="{:.0f}") -> None:
    """Grouped bars with a 2 px white gap between neighbours and the value above each bar."""
    n = len(series)
    width = 0.8 / n
    for i, (name, values, color) in enumerate(series):
        xs = [x + (i - (n - 1) / 2) * width for x in range(len(labels))]
        drawn = ax.bar(xs, [v or 0 for v in values], width, color=color, label=name, edgecolor="white", linewidth=1.5)
        for rect, v in zip(drawn, values):
            if v is not None:
                # white box: a label stays readable where it crosses a target line
                ax.annotate(fmt.format(v), (rect.get_x() + rect.get_width() / 2, rect.get_height()), ha="center", va="bottom",
                            fontsize=8, color=INK, xytext=(0, 2), textcoords="offset points", zorder=4,
                            bbox={"boxstyle": "square,pad=0.1", "facecolor": "white", "edgecolor": "none"})
    ax.set_xticks(range(len(labels)), labels)


def charts(m: dict, out: Path) -> dict:
    out.mkdir(parents=True, exist_ok=True)
    made = {}
    cycles = [c for c in m["cycles"] if m["cycles"][c]["manual"]]
    if cycles:
        labels = ["Manual cases passed", "… at the first attempt", "P1 cases passed", "API assertions passed"]
        fig, ax = plt.subplots(figsize=(8, 3.6))
        series = []
        for c, color in zip(cycles, (ORANGE, BLUE, AQUA)):
            cm = m["cycles"][c]
            api = cm["api"]
            series.append((c.replace("-", " ").capitalize(), [cm["manual"]["passRate"], cm["manual"]["firstAttemptPassRate"],
                           cm["manual"]["byPriority"].get("P1", {}).get("passRate"),
                           pct(api["passed"], api["tests"]) if api else None], color))
        bars(ax, labels, series, "{:.0f} %")
        ax.set_ylim(0, 115)
        style(ax, "Test cycles compared (share passed, %)")
        # Next to the title: with three cycles there is no room between the bars
        ax.legend(frameon=False, fontsize=9, loc="lower right", bbox_to_anchor=(1, 1), ncols=len(cycles))
        made["cycles"] = save(fig, out / "cycles.png")

    k2 = m["kpis"].get("kpi2")
    if k2:
        conditions = sorted(k2["conditions"], key=lambda k: (k.split(" · ")[0] != "even", k))
        fig, axes = plt.subplots(1, 2, figsize=(9, 3.6), sharey=True)
        for ax, q in zip(axes, ("p95", "p99")):
            c = k2["conditions"]
            bars(ax, [k.replace(" · ", "\n") for k in conditions],
                 [("Platform (merged t-digests)", [c[k][f"{q}PlatformMax"] for k in conditions], BLUE),
                  ("Naive: mean of the workers' percentiles", [c[k][f"{q}NaiveMax"] for k in conditions], ORANGE)], "{:.1f}")
            ax.axhline(5, color=INK, linewidth=1, linestyle=(0, (4, 3)), zorder=1)
            ax.annotate("target ≤ 5 %", (-0.5, 5), ha="left", va="bottom", fontsize=8, color=INK, xytext=(2, 2),
                        textcoords="offset points")
            style(ax, f"KPI-2 · worst error of {q} (%)")
        axes[0].legend(frameon=False, fontsize=8, loc="upper left")
        made["kpi2"] = save(fig, out / "kpi2.png")

    effect = m.get("riskEffect")
    if effect:
        fig, ax = plt.subplots(figsize=(7, 3.4))
        for key, name, color in (("curvePriorityOrder", "Cases run P1 first", BLUE), ("curveIdOrder", "Cases run in ID order", ORANGE)):
            xs, ys = zip(*effect[key])
            ax.step(xs, ys, where="post", color=color, linewidth=2, label=name)
        style(ax, "Defects found by the manual cases over execution time (cycle 1)", "defects found")
        ax.set_xlabel("minutes of execution", color=INK_2, fontsize=9)
        ax.yaxis.get_major_locator().set_params(integer=True)
        ax.legend(frameon=False, fontsize=9, loc="lower right")
        made["risk"] = save(fig, out / "risk-order.png")

    cov = m["automated"]["coverage"]
    if cov:
        fig, ax = plt.subplots(figsize=(7, 2.8))
        names = sorted(cov)
        ax.barh(names, [cov[n]["pct"] for n in names], color=BLUE, height=0.5)
        for i, n in enumerate(names):
            ax.annotate(f"{cov[n]['pct']:.1f} %", (cov[n]["pct"], i), va="center", fontsize=8, color=INK, xytext=(3, 0),
                        textcoords="offset points")
        ax.axvline(70, color=INK, linewidth=1, linestyle=(0, (4, 3)))
        ax.annotate("gate 70 %", (70, len(names) - 0.5), fontsize=8, color=INK, xytext=(3, 0), textcoords="offset points")
        ax.set_xlim(0, 110)
        style(ax, "Backend line coverage per module (JaCoCo)")
        ax.grid(axis="y", visible=False)
        ax.grid(axis="x", color=GRID, linewidth=0.8)
        made["coverage"] = save(fig, out / "coverage.png")

    defects = m["defects"]
    if defects["byTechnique"]:
        fig, ax = plt.subplots(figsize=(7, 2.8))
        items = sorted(defects["byTechnique"].items(), key=lambda kv: kv[1])
        ax.barh([k for k, _ in items], [v for _, v in items], color=BLUE, height=0.5)
        for i, (_, v) in enumerate(items):
            ax.annotate(str(v), (v, i), va="center", fontsize=8, color=INK, xytext=(3, 0), textcoords="offset points")
        style(ax, "Defects by the technique that found them")
        ax.grid(axis="y", visible=False)
        ax.xaxis.get_major_locator().set_params(integer=True)
        made["defects"] = save(fig, out / "defects-by-technique.png")

    suites = m["automated"]["suites"] | {f"API tests (Newman), {c}": m["cycles"][c]["api"] for c in cycles if m["cycles"][c]["api"]}
    if suites:
        fig, ax = plt.subplots(figsize=(7, 2.8))
        names = list(suites)
        ax.barh(names, [suites[n]["tests"] for n in names], color=BLUE, height=0.5)
        for i, n in enumerate(names):
            ax.annotate(f"{suites[n]['tests']} ({suites[n]['failures'] + suites[n]['errors']} failed)", (suites[n]["tests"], i),
                        va="center", fontsize=8, color=INK, xytext=(3, 0), textcoords="offset points")
        ax.invert_yaxis()
        style(ax, "Automated tests per suite")
        ax.grid(axis="y", visible=False)
        ax.set_xlim(0, max(s["tests"] for s in suites.values()) * 1.3)
        made["suites"] = save(fig, out / "automated-suites.png")
    return made


# ---- dashboard ----------------------------------------------------------------------------------------------


def dashboard(m: dict, made: dict) -> str:
    L = [f"# Test metrics dashboard", "",
         f"Generated by [collect.py](collect.py) on {m['generatedAt']} from the files in the repository and the build's test reports.",
         "Do not edit by hand: run `python testing/metrics/collect.py`. The CI job *Report · test metrics dashboard* builds the same page for every pipeline run (artifact `test-metrics`).", ""]
    cycles = list(m["cycles"])
    L += ["## Test cycles compared", "", "| Measure | " + " | ".join(cycles) + " | Target |", "|---|" + "---|" * len(cycles) + "---|"]

    def row(label, f, target=""):
        L.append(f"| {label} | " + " | ".join(str(f(m["cycles"][c], i)) for i, c in enumerate(cycles)) + f" | {target} |")

    row("Manual cases executed", lambda c, i: f"{c['manual'].get('executed', '–')} of {c['manual'].get('cases', '–')}" if c["manual"] else "–", "100 %")
    row("… of them new in the cycle", lambda c, i: c["manual"]["newCases"] if c["manual"] else "–", "")
    row("Manual cases passed", lambda c, i: f"{c['manual']['passRate']} %" if c["manual"] else "–", "")
    row("… passed at the first attempt", lambda c, i: f"{c['manual']['firstAttemptPassRate']} %" if c["manual"] else "–", "")
    row("Cases of earlier cycles passed (regression)",
        lambda c, i: f"{c['manual']['knownPassRate']} %" if c["manual"] and c["manual"]["knownPassRate"] is not None else "–", "100 %")
    row("P1 cases passed", lambda c, i: f"{c['manual']['byPriority'].get('P1', {}).get('passRate', '–')} %" if c["manual"] else "–", "100 %")
    row("API tests (Newman): assertions passed (JUnit; a polled request counts once)",
        lambda c, i: f"{c['api']['passed']} of {c['api']['tests']}" if c["api"] else "–", "100 %")

    def by_severity(count: int, severities: dict) -> str:
        return f"{count} ({', '.join(f'{v} {k}' for k, v in severities.items())})" if count else "0"

    row("Defects found since the cycle before (reviews, sessions)",
        lambda c, i: by_severity(c["defectsFoundBefore"], c["defectsFoundBeforeBySeverity"]) if i else "–", "")
    row("Defects found in the cycle", lambda c, i: by_severity(c["defectsFound"], c["defectsFoundBySeverity"]), "")
    row("Defects retested / passed", lambda c, i: f"{c['retested']} / {c['retestPassed']}" if c["retested"] else "–", "all")
    row("Open defects at the end (High)", lambda c, i: f"{m['openAfter'][cycles[i]]['all']} ({m['openAfter'][cycles[i]]['highOrCritical']})", "0 High*")
    row("Time of the assisted manual execution", lambda c, i: f"{c['manual']['helperMinutes']} min" if c["manual"] else "–", "")
    L += ["", "\\* a deferred High defect needs a recorded risk decision ([strategy.md §5](../strategy.md#5-risk-analysis-and-priorities)).", ""]
    if "cycles" in made:
        L += [f"![Test cycles compared](charts/{made['cycles']})", ""]

    k = m["kpis"]
    L += ["## KPI experiments", "", "| KPI | Result | Target | Met |", "|---|---|---|---|"]
    if "kpi2" in k:
        L.append(f"| KPI-2 percentile accuracy ({k['kpi2']['runs']} runs) | worst error of the platform's p95/p99: {k['kpi2']['worstPlatformErrorPct']} % | ≤ 5 % | {'✅' if k['kpi2']['met'] else '❌'} |")
    if "kpi5" in k:
        L.append(f"| KPI-5 complete history | {k['kpi5']['completeAll']} of {k['kpi5']['runs']} runs complete ({k['kpi5']['sharePct']} %) | 100 % | {'✅' if k['kpi5']['met'] else '❌'} |")
    if "kpi6" in k:
        g = k["kpi6"]["groups"]
        L.append("| KPI-6 misuse | " + "; ".join(f"{name}: {v['accepted']} of {v['attempts']} accepted" for name, v in g.items())
                 + f" | not verified 0 accepted, verified all accepted, over a limit 0 |{'✅' if k['kpi6']['met'] else '❌'} |")
    if "kpi2" in k:
        L += ["", "| KPI-2 condition | runs | worst p95 error, platform | worst p95 error, naive | worst p99 error, platform | worst p99 error, naive |",
              "|---|---|---|---|---|---|"]
        for name, c in k["kpi2"]["conditions"].items():
            L.append(f"| {name} | {c['runs']} | {c['p95PlatformMax']} % | {c['p95NaiveMax']} % | {c['p99PlatformMax']} % | {c['p99NaiveMax']} % |")
    if "kpi2" in made:
        L += ["", f"![KPI-2](charts/{made['kpi2']})"]
    L.append("")

    e = m.get("riskEffect")
    if e:
        L += ["## Risk-based prioritisation", "",
              f"In cycle 1 the {e['p1Cases']} P1 cases were {e['p1CaseShare']} % of the cases and took {e['p1TimeShare']} % of the "
              f"execution time. They found {e['foundByP1']} of the {e['defectsFoundByCases']} defects that the cases found "
              f"({e['foundByP1Share']} %).", ""]
        if "risk" in made:
            L += [f"![Defects over time by order](charts/{made['risk']})", ""]

    d = m["defects"]
    L += ["## Defects", "", f"{d['total']} defects: " + ", ".join(f"{v} {k}" for k, v in d["bySeverity"].items())
          + ". By source: " + ", ".join(f"{v} {k}" for k, v in d["bySource"].items()) + ". By status: "
          + ", ".join(f"{v} {k}" for k, v in d["byStatus"].items()) + ". List: [defects.md](../execution/defects.md).", ""]
    dm = d["metrics"]
    L += ["| Defect metric | Value | Definition |", "|---|---|---|",
          f"| Defect density | {dm['densityPerItem']} per requirement item | defects / testable requirement items ({dm['items']}) |",
          f"| Leakage past the automated suites | {dm['pastAutomated']} of {d['total']} | defects found by system testing in a build whose CI suites were all green |",
          f"| Found by scripted cases / exploratory / experiment / review | " + " / ".join(str(dm['bySource'].get(k, 0)) for k in ('manual case', 'exploratory', 'experiment', 'review'))
          + " | where each defect was first seen |",
          f"| Found after cycle 1 (escaped cycle 1) | {dm['afterFirstCycle']} | defects found in a later cycle |",
          f"| Fixes that failed their retest | {dm['reopened']} of {dm['fixed']} | defects that needed more than one fix |", ""]
    if "defects" in made:
        L += [f"![Defects by technique](charts/{made['defects']})", ""]

    t = m["traceability"]
    L += ["## Requirements coverage", "",
          f"{t['items']} testable items ([traceability.csv](../traceability.csv)): {t['automated']} ({t['automatedPct']} %) with an automated test, "
          f"{t['manual']} with a manual case, {t['experiment']} with an experiment. Only partly met: {', '.join(t['partly']) or 'none'}.", "",
          "| Priority | Items | With an automated test |", "|---|---|---|"]
    for p, v in t["byPriority"].items():
        L.append(f"| {p} | {v['items']} | {v['automated']} |")
    L.append("")

    a = m["automated"]
    if a["suites"]:
        L += ["## Automated suites", "", "| Suite | Tests | Passed | Failed | Skipped | Time |", "|---|---|---|---|---|---|"]
        for name, s in a["suites"].items():
            L.append(f"| {name} | {s['tests']} | {s['passed']} | {s['failures'] + s['errors']} | {s['skipped']} | {s['time']} s |")
        L.append("")
        if "suites" in made:
            L += [f"![Automated suites](charts/{made['suites']})", ""]
    if a["coverage"]:
        total_lines = sum(v["lines"] for v in a["coverage"].values())
        total_cov = sum(v["covered"] for v in a["coverage"].values())
        L += [f"Backend line coverage: **{pct(total_cov, total_lines)} %** in all (gate: 70 % per module).", ""]
        if "coverage" in made:
            L += [f"![Coverage](charts/{made['coverage']})", ""]
    return "\n".join(L)


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("--reports", type=Path, help="folder with the automated test reports (default: the checkout)")
    parser.add_argument("--out", type=Path, default=HERE)
    args = parser.parse_args()
    defects = read_csv(TESTING / "execution" / "defects.csv")
    cycles = sorted({p.name.removesuffix("-results.csv") for p in (TESTING / "execution").glob("cycle-*-results.csv")})
    m = {
        "generatedAt": datetime.now(timezone.utc).strftime("%Y-%m-%d %H:%M UTC"),
        "cycles": {c: cycle_metrics(c, cycles, defects) for c in cycles},
        "openAfter": {c: open_after(i, cycles, defects) for i, c in enumerate(cycles)},
        "riskEffect": risk_effect(cycles[0], defects) if cycles else None,
        "defects": {"total": len(defects), "bySeverity": dict(Counter(d["severity"] for d in defects)),
                    "bySource": dict(Counter(d["source"] for d in defects)), "byStatus": dict(Counter(d["status"] for d in defects)),
                    "byTechnique": dict(Counter(d["technique"] for d in defects))},
        "traceability": traceability(),
        "kpis": kpis(),
        "automated": automated(args.reports),
    }
    fixed = [d for d in defects if int(d.get("fix_attempts") or 0) > 0]
    m["defects"]["metrics"] = {
        "items": m["traceability"]["items"],
        "densityPerItem": round(len(defects) / m["traceability"]["items"], 2) if m["traceability"]["items"] else None,
        # every cycle starts only on a build that passed the whole pipeline (strategy.md §6, entry criterion 1)
        "pastAutomated": len(defects),
        "bySource": dict(Counter(d["source"] for d in defects)),
        "afterFirstCycle": sum(d["found_cycle"] != cycles[0] for d in defects) if cycles else 0,
        "fixed": len(fixed),
        "reopened": sum(int(d["fix_attempts"]) > 1 for d in fixed),
    }
    args.out.mkdir(parents=True, exist_ok=True)
    made = charts(m, args.out / "charts")
    (args.out / "metrics.json").write_text(json.dumps(m, indent=1, ensure_ascii=False), encoding="utf-8")
    (args.out / "dashboard.md").write_text(dashboard(m, made), encoding="utf-8", newline="\n")
    print(f"{len(cycles)} cycles, {len(made)} charts written to {args.out}")


if __name__ == "__main__":
    main()
