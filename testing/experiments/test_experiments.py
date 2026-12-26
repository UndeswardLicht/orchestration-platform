"""Tests of the experiments' own logic, without a stack:  python -m unittest discover testing/experiments"""

from __future__ import annotations

import contextlib
import io
import os
import socket
import subprocess
import sys
import tempfile
import unittest
from collections import Counter
from pathlib import Path
from unittest import mock

import kpi1
import kpi3
import stage


class Results(unittest.TestCase):
    """Writes results to a temporary folder and keeps the output quiet."""

    def setUp(self):
        folder = tempfile.TemporaryDirectory()
        self.addCleanup(folder.cleanup)
        self.addCleanup(stage.use_results, stage.RESULTS)
        stage.use_results(Path(folder.name))
        quiet = contextlib.redirect_stdout(io.StringIO())
        self.out = quiet.__enter__()
        self.addCleanup(quiet.__exit__, None, None, None)


class PlanTest(unittest.TestCase):
    def test_every_block_of_four_has_each_condition_once(self):
        trials = kpi1.plan(30, 2026)
        self.assertEqual([t.number for t in trials], list(range(1, 121)))
        for start in range(0, 120, 4):
            self.assertEqual({t.condition for t in trials[start:start + 4]}, set(kpi1.CONDITIONS))

    def test_the_order_depends_on_the_seed_only(self):
        self.assertEqual(kpi1.plan(10, 1), kpi1.plan(10, 1))
        self.assertNotEqual(kpi1.plan(10, 1), kpi1.plan(10, 2))


def result(trial: int, run: int, condition: str, verdict: str) -> dict:
    return {"trial": trial, "run": run, "condition": condition, "verdict": verdict, "compared": verdict in kpi1.COMPARED,
            "broken": verdict in ("WARN", "FAIL")}


class OutcomesTest(unittest.TestCase):
    def test_the_first_run_counts_without_and_the_second_with_confirmation(self):
        rows = [
            result(1, 1, "+20 %", "WARN"), result(1, 2, "+20 %", "FAIL"),  # found by both
            result(2, 1, "+20 %", "FAIL"), result(2, 2, "+20 %", "PASS"),  # FAIL only because the trial before was broken too
            result(3, 1, "+20 %", "PASS"), result(3, 2, "+20 %", "WARN"),  # broken once, on the second run: found by neither
        ]
        self.assertEqual(kpi1.outcomes(rows)["+20 %"], {"trials": 3, "failsWithout": 2, "failsWith": 1, "runs": 6, "brokenRuns": 4})

    def test_values_read_back_from_the_csv_count_the_same(self):
        rows = [result(1, 1, "A/A", "PASS"), result(1, 2, "A/A", "WARN")]
        self.assertEqual(kpi1.outcomes([{k: str(v) for k, v in r.items()} for r in rows]), kpi1.outcomes(rows))

    def test_a_run_that_was_not_compared_and_half_a_trial_do_not_count(self):
        rows = [result(1, 1, "A/A", "PASS"), result(1, 2, "A/A", "ERROR"), result(1, 2, "A/A", "PASS"), result(2, 1, "A/A", "WARN")]
        self.assertEqual(kpi1.outcomes(rows)["A/A"]["trials"], 1)
        self.assertEqual(kpi1.complete_trials(rows), {1})


class FakeApi:
    def get(self, path: str) -> dict:
        return {"gate": "PASS"}


class Kpi1RunTest(Results):
    """The loop over the trials, with made-up runs."""

    def run_kpi1(self, verdicts: list[str], rows: list[dict], reps: int = 1) -> tuple[list[dict], list[float]]:
        ids = iter(range(100, 200))
        answers = iter(verdicts)
        factors: list[float] = []

        def one_run(api, state):
            verdict = next(answers)
            rules = [] if verdict == "ERROR" else [{"status": verdict, "inARow": 0, "baseline": 80.0, "actual": 81.0, "limit": 88.0, "diffPct": 1.25}]
            return {"run": {"id": next(ids), "status": "FAILED" if verdict == "ERROR" else "COMPLETED"}, "summary": None,
                    "verdict": {"verdict": verdict, "rules": rules, "lastReportAt": "2026-12-26T10:00:00Z", "computedAt": "2026-12-26T10:00:00.250Z"}}

        demo = mock.Mock()
        demo.latency.side_effect = factors.append
        with mock.patch.object(kpi1, "one_run", one_run):
            try:
                kpi1.kpi1(FakeApi(), None, demo, {"reps": reps, "seed": 1}, rows)
            finally:
                demo.reset.assert_called_once()  # the Demo Target never stays slow
        return stage.read_csv("kpi1.csv"), factors

    def test_two_runs_per_trial_with_the_trials_slowdown(self):
        rows, factors = self.run_kpi1(["PASS"] * 8, [])
        self.assertEqual(Counter(r["condition"] for r in rows), dict.fromkeys(kpi1.CONDITIONS, 2))
        self.assertEqual(sorted(factors), sorted(kpi1.CONDITIONS.values()))
        self.assertEqual({r["verdictLatencyMs"] for r in rows}, {"250"})

    def test_a_run_that_was_not_compared_is_repeated(self):
        rows, _ = self.run_kpi1(["PASS", "ERROR", "PASS"] + ["PASS"] * 6, [])
        self.assertEqual([(r["run"], r["compared"]) for r in rows[:3]], [("1", "True"), ("2", "False"), ("2", "True")])
        self.assertEqual(kpi1.complete_trials(rows), {1, 2, 3, 4})

    def test_three_runs_in_a_row_that_were_not_compared_stop_the_experiment(self):
        with self.assertRaisesRegex(RuntimeError, "trial 1"):
            self.run_kpi1(["ERROR"] * 3, [])

    def test_resume_repeats_the_trial_it_was_stopped_in_and_leaves_out_the_done_ones(self):
        first, _ = self.run_kpi1(["PASS"] * 8, [])
        stopped = first[:3]  # trial 1 is complete, trial 2 has its first run
        rows, factors = self.run_kpi1(["PASS"] * 6, stopped)
        self.assertEqual(len(factors), 3)
        self.assertEqual(Counter(r["trial"] for r in rows), {"1": 2, "2": 2, "3": 2, "4": 2})

    def test_kpi4_takes_the_latency_of_every_run(self):
        self.run_kpi1(["PASS"] * 8, [])
        kpi1.kpi4()
        rows = stage.read_csv("kpi4.csv")
        self.assertEqual((len(rows), rows[0]["verdictLatencyMs"], rows[0]["within5s"]), (8, "250", "True"))
        self.assertIn("8 of 8", self.out.getvalue())


class HeldTest(unittest.TestCase):
    def reason(self, status="COMPLETED", rps=1000.0, error_rate=0.0, p95=80.0):
        return kpi3.why_not_held(1000, status, rps, error_rate, p95, light_p95=80.0)

    def test_at_the_limits(self):
        self.assertEqual(self.reason(rps=980.0, error_rate=0.0099, p95=120.0), "")
        self.assertIn("of the rate", self.reason(rps=979.0))
        self.assertIn("failed", self.reason(error_rate=0.01))
        self.assertIn("p95", self.reason(p95=120.1))

    def test_a_run_that_did_not_complete_does_not_hold_the_rate(self):
        self.assertEqual(self.reason(status="FAILED"), "run FAILED")
        self.assertEqual(kpi3.why_not_held(1000, "COMPLETED", None, None, None, 80.0), "run COMPLETED")


class SearchTest(unittest.TestCase):
    def test_finds_the_limit_to_five_percent_from_below_and_from_above(self):
        for limit in (37, 400, 1234, 5000):
            for start in (50, 400, 9000):
                probes = []
                best = kpi3.search(lambda rate: probes.append(rate) or rate <= limit, start)
                self.assertLessEqual(best, limit)
                self.assertGreaterEqual(best, limit * 0.95 - 1, f"limit {limit} from {start}: {best}")
                self.assertLess(len(probes), 20)
                self.assertEqual(len(probes), len(set(probes)), "no rate is measured twice")

    def test_one_bad_run_does_not_end_the_search(self):
        """The dry run of 26 Dec: 2 795 requests/s missed once, 3 265 held later."""
        stalled = {600}

        def measure(rate: int) -> bool:
            if rate in stalled:
                stalled.remove(rate)
                return False
            return rate <= 1000

        self.assertGreaterEqual(kpi3.search(kpi3.twice(measure), 400), 949)
        always = []
        self.assertFalse(kpi3.twice(lambda rate: always.append(rate))(700))
        self.assertEqual(always, [700, 700])

    def test_stops_at_the_ceiling_and_at_the_lowest_rate(self):
        self.assertEqual(kpi3.search(lambda rate: True, 400, ceiling=1000), 1000)
        self.assertEqual(kpi3.search(lambda rate: False, 400), 0)


class KillTest(Results):
    def test_a_run_that_ended_before_it_ran_says_why_at_once(self):
        api = mock.Mock()
        api.get.return_value = {"run": {"status": "FAILED", "failureReason": "Cannot start k6"}, "segments": [{"status": "FAILED"}]}
        with self.assertRaisesRegex(RuntimeError, "FAILED.*Cannot start k6"):
            kpi3.started(api, 1)

    def test_waits_until_every_segment_runs(self):
        api = mock.Mock()
        api.get.return_value = {"run": {"status": "RUNNING"}, "segments": [{"status": "RUNNING"}, {"status": "ASSIGNED"}]}
        self.assertIsNone(kpi3.started(api, 1))

    def test_an_unreachable_machine_does_not_stop_the_raw_archive_check(self):
        def docker(command):
            if command[0] == "off":
                raise RuntimeError("no route to host")
            return "w2" if "ps" in command else "PATH=/bin\nLTP_RAW_ARCHIVE_DIR=/k6-io/raw"

        with mock.patch.object(kpi3, "run", docker):
            kpi3.warn_about_raw_archive(mock.Mock(worker_dockers=[["off"], ["docker"]]))
        self.assertIn("could not check", self.out.getvalue())
        self.assertIn("KPI-3 WARNING", self.out.getvalue())


class OutputTest(unittest.TestCase):
    def test_a_windows_log_file_takes_every_character(self):
        code = ("import sys, kpi; sys.argv = ['kpi.py', 'kpi4']; "
                "kpi.stage.use_results = lambda _: None; kpi.kpi1.kpi4 = lambda: print('LOST \\u2192 COMPLETED'); kpi.main()")
        done = subprocess.run([sys.executable, "-c", code], cwd=Path(kpi1.__file__).parent, capture_output=True,
                              env={**os.environ, "PYTHONIOENCODING": "cp1252"})
        self.assertEqual("LOST \u2192 COMPLETED", done.stdout.decode("utf-8").strip(), done.stderr.decode("utf-8", "replace"))


class StageTest(unittest.TestCase):
    def test_localhost_is_tried_over_ipv4_first(self):
        found = [(socket.AF_INET6, 1, 6, "", ("::1", 443, 0, 0)), (socket.AF_INET, 1, 6, "", ("127.0.0.1", 443))]
        with mock.patch.object(stage, "_resolve", return_value=found):
            self.assertEqual([f[4][0] for f in socket.getaddrinfo("localhost", 443)], ["127.0.0.1", "::1"])

    def test_the_example_site_file(self):
        site = stage.Site.load(Path(stage.HERE / "site.example.toml"))
        self.assertEqual(site.target_url, "http://10.10.0.20:8090")
        self.assertEqual(len(site.worker_dockers), 2)
        self.assertEqual(site.target_docker[-1], "docker")

    def test_docker_times_have_nanoseconds(self):
        self.assertEqual(stage.seconds_between("2026-12-26T10:00:00.123456789Z", "2026-12-26T10:00:15.623456Z"), 15.5)


if __name__ == "__main__":
    unittest.main()
