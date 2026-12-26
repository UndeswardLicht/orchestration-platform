"""Tables for the thesis from the result files of testing/experiments/kpi.py.

The experiments write one CSV row per run; everything here is computed from those rows, so a table can always be
traced back to its runs. Percentiles of runs are compared, never averaged into one another.
"""

from __future__ import annotations

from pathlib import Path

import numpy as np
import pandas as pd

ROOT = Path(__file__).resolve().parents[2]
RESULTS = ROOT / "testing" / "experiments" / "results"
CONDITIONS = ["A/A", "+10 %", "+20 %", "+50 %"]


def load(name: str, folder: Path | None = None) -> pd.DataFrame:
    """A result file. While the real experiment has not run yet, the dry run's file with a clear note."""
    if folder is not None:
        return pd.read_csv(folder / name)
    if (RESULTS / name).exists():
        return pd.read_csv(RESULTS / name)
    dry_run = RESULTS / "dry-run" / name
    if dry_run.exists():
        print(f"NOTE: {name} is from the DRY RUN (few repetitions on one machine), not a result for the thesis")
        return pd.read_csv(dry_run)
    raise FileNotFoundError(f"{name}: run python testing/experiments/kpi.py first (testing/experiments/README.md)")


def wilson(hits: int, n: int, z: float = 1.959964) -> tuple[float, float]:
    """95 % confidence interval of a share (Wilson score). Unlike p ± 1.96·SE it stays right near 0 % and 100 %,
    which is where the detection rates and the false alarms are."""
    if n == 0:
        return float("nan"), float("nan")
    p = hits / n
    centre = (p + z * z / (2 * n)) / (1 + z * z / n)
    half = z * np.sqrt(p * (1 - p) / n + z * z / (4 * n * n)) / (1 + z * z / n)
    return max(0.0, centre - half), min(1.0, centre + half)


def detection(kpi1: pd.DataFrame) -> pd.DataFrame:
    """KPI-1: per condition, how many trials fail without confirmation (first run of the pair broke the rule) and
    with it (the platform failed the pair's second run), each with its share and 95 % interval."""
    compared = kpi1[kpi1["compared"]]
    pairs = compared.pivot(index=["condition", "trial"], columns="run", values=["broken", "verdict"]).dropna()
    rows = []
    for condition in CONDITIONS:
        if condition not in pairs.index.get_level_values(0):
            continue
        trials = pairs.loc[condition]
        n = len(trials)
        for arm, hits in (("without confirmation", int(trials["broken"][1].astype(bool).sum())),
                          ("with confirmation", int((trials["verdict"][2] == "FAIL").sum()))):
            low, high = wilson(hits, n)
            rows.append({"condition": condition, "arm": arm, "trials": n, "failed": hits, "share": hits / n, "low": low, "high": high})
    return pd.DataFrame(rows)


def latency(kpi4: pd.DataFrame, limit_ms: int = 5000) -> pd.Series:
    """KPI-4: from the last worker report to the stored verdict."""
    values = kpi4["verdictLatencyMs"]
    return pd.Series({"verdicts": len(values), "median ms": values.median(), "p95 ms": values.quantile(0.95), "slowest ms": values.max(),
                      "share within 5 s": (values <= limit_ms).mean()})


def scaling(kpi3: pd.DataFrame) -> pd.DataFrame:
    """KPI-3: highest rate held per worker count over the rounds, and the efficiency RPS(N) / (N × RPS(1))."""
    table = kpi3.groupby("workers")["maxRps"].agg(rounds="count", median="median", lowest="min", highest="max")
    if 1 in table.index:
        table["efficiency"] = table["median"] / (table.index * table.loc[1, "median"])
    return table


def loss(kill: pd.DataFrame) -> pd.DataFrame:
    """KPI-3 kill / NFR-04: seconds from the kill until each step."""
    steps = {"detectSec": ("marked LOST", 15), "reissueSec": ("segment reissued", 30), "loadAgainSec": ("load again on the new worker", None)}
    rows = []
    for column, (step, limit) in steps.items():
        values = kill[column].dropna()
        rows.append({"step": step, "seen": len(values), "median s": values.median(), "slowest s": values.max(),
                     "limit s": limit, "within limit": None if limit is None else int((values <= limit).sum())})
    return pd.DataFrame(rows).set_index("step")
