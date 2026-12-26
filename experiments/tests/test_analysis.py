"""Run in the experiments environment:  python -m unittest discover -s experiments/tests -t experiments"""

import unittest

import pandas as pd

from ltp_experiments import analysis


def runs(condition: str, *pairs: tuple[str, str], first_trial: int = 1) -> list[dict]:
    return [{"trial": trial, "run": run, "condition": condition, "verdict": verdict, "compared": verdict != "ERROR", "broken": verdict in ("WARN", "FAIL")}
            for trial, pair in enumerate(pairs, first_trial) for run, verdict in enumerate(pair, 1)]


class AnalysisTest(unittest.TestCase):
    def test_wilson_interval(self):
        low, high = analysis.wilson(0, 30)
        self.assertEqual(low, 0.0)
        self.assertAlmostEqual(high, 0.1135, places=4)
        low, high = analysis.wilson(27, 30)
        self.assertAlmostEqual(low, 0.7438, places=4)
        self.assertAlmostEqual(high, 0.9654, places=4)

    def test_detection_takes_the_first_run_without_and_the_second_with_confirmation(self):
        rows = runs("+20 %", ("WARN", "FAIL"), ("FAIL", "PASS"), ("PASS", "WARN")) + runs("A/A", ("PASS", "PASS"), first_trial=4)
        rows.append({"trial": 5, "run": 1, "condition": "A/A", "verdict": "PASS", "compared": True, "broken": False})  # stopped here
        table = analysis.detection(pd.DataFrame(rows)).set_index(["condition", "arm"])
        self.assertEqual(table.loc[("+20 %", "without confirmation"), "failed"], 2)
        self.assertEqual(table.loc[("+20 %", "with confirmation"), "failed"], 1)
        self.assertEqual(table.loc[("A/A", "with confirmation"), "trials"], 1)

    def test_efficiency_compares_with_one_worker(self):
        table = analysis.scaling(pd.DataFrame({"workers": [1, 1, 4, 4], "maxRps": [900, 1100, 3000, 3800]}))
        self.assertAlmostEqual(table.loc[4, "efficiency"], 3400 / 4000)

    def test_a_loss_that_was_never_seen_is_not_counted_as_within_the_limit(self):
        table = analysis.loss(pd.DataFrame({"detectSec": [15.0, 15.4, None], "reissueSec": [16.0, 16.5, None], "loadAgainSec": [18.0, 19.0, None]}))
        self.assertEqual((table.loc["marked LOST", "seen"], table.loc["marked LOST", "within limit"]), (2, 1))


if __name__ == "__main__":
    unittest.main()
