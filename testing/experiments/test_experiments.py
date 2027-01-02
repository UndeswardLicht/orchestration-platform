"""Tests of the experiments' own logic, without a stack:  python -m unittest discover testing/experiments"""

from __future__ import annotations

import contextlib
import io
import itertools
import json
import os
import socket
import subprocess
import sys
import tempfile
import threading
import unittest
from collections import Counter
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path
from unittest import mock

import kpi1
import kpi3
import manual
import nfr02
import stage
import uptime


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

    def test_no_docker_command_has_braces_that_git_bash_would_take_away(self):
        """Its ssh turns {{.State.FinishedAt}} into .State.FinishedAt, and Docker then answers with that text."""
        asked = []

        def ssh(command, stdin=None):
            asked.append(command)
            if "ps" in command:
                return "w2"
            return "PATH=/bin" if "exec" in command else json.dumps([{"State": {"Running": True, "FinishedAt": "2026-12-30T19:18:25.229006823Z"}}])

        site = mock.Mock(worker_dockers=[["ssh", "deploy@10.10.0.7", "docker"]])
        with mock.patch.object(kpi3, "run", ssh), mock.patch.object(kpi3, "remote", ssh):
            kpi3.warn_about_raw_archive(site)
            self.assertEqual(kpi3.machine_of(site, "w2"), 0)
            self.assertEqual(kpi3.finished_at(site.worker_dockers[0], "w2"), "2026-12-30T19:18:25.229006823Z")
        self.assertEqual(len(asked), 4)
        self.assertFalse([c for c in asked if any(set("{}'\"* ") & set(part) for part in c)])


    def test_the_kill_is_when_docker_says_but_never_outside_its_command(self):
        died = "2026-12-30T10:00:02.300000000Z"
        at = stage.instant(died).timestamp()
        self.assertEqual(kpi3.kill_time(died, at - 2.3, at + 0.1), at)
        self.assertEqual(kpi3.kill_time(died, at + 5, at + 7.4), at + 5)  # the worker's clock is behind
        self.assertEqual(kpi3.kill_time(died, at - 9, at - 7), at - 7)  # and ahead


class OutputTest(unittest.TestCase):
    def test_a_windows_log_file_takes_every_character(self):
        code = ("import sys, kpi; sys.argv = ['kpi.py', 'kpi4']; "
                "kpi.stage.use_results = lambda _: None; kpi.kpi1.kpi4 = lambda: print('LOST \\u2192 COMPLETED'); kpi.main()")
        done = subprocess.run([sys.executable, "-c", code], cwd=Path(kpi1.__file__).parent, capture_output=True,
                              env={**os.environ, "PYTHONIOENCODING": "cp1252"})
        self.assertEqual("LOST \u2192 COMPLETED", done.stdout.decode("utf-8").strip(), done.stderr.decode("utf-8", "replace"))


class Platform(ThreadingHTTPServer):
    """A platform for the API client. `trouble` holds what happens to the next calls: a status, "drop" (no answer, the call
    did not arrive) or "lose" (the call arrived, its answer did not)."""

    daemon_threads = True

    def __init__(self):
        super().__init__(("127.0.0.1", 0), Handler)
        self.trouble: list = []
        self.runs: list[int] = [7]
        self.logins = self.calls = 0
        self.deleted = False
        threading.Thread(target=self.serve_forever, daemon=True).start()

    def handle_error(self, request, client_address):
        pass


class Handler(BaseHTTPRequestHandler):
    def log_message(self, *args):
        pass

    def answer(self):
        platform = self.server
        body = self.rfile.read(int(self.headers.get("Content-Length") or 0))
        login = "/auth/" in self.path
        platform.calls += not login
        trouble = platform.trouble.pop(0) if platform.trouble and not login else None
        if trouble == "drop":
            return self.connection.close()
        if isinstance(trouble, int):
            return self.reply(trouble)
        status, value = 200, {"body": body.decode()}
        if login:
            platform.logins += self.command == "POST"
        elif self.command == "POST":
            platform.runs.insert(0, platform.runs[0] + 1)
            status, value = 202, {"runId": platform.runs[0]}
        elif self.command == "DELETE":
            status, value = (404 if platform.deleted else 204), None
            platform.deleted = True
        elif "scenarioId=" in self.path:
            value = {"items": [{"id": platform.runs[0]}]}
        if trouble == "lose":
            return self.connection.close()
        self.reply(status, value)

    do_GET = do_POST = do_PUT = do_DELETE = answer

    def reply(self, status, value=None):
        data = b"" if value is None else json.dumps(value).encode()
        self.send_response(status)
        self.send_header("Content-Length", str(len(data)))
        self.end_headers()
        self.wfile.write(data)


class LostConnectionTest(Results):
    def setUp(self):
        super().setUp()
        self.platform = Platform()
        self.addCleanup(self.platform.server_close)
        self.addCleanup(self.platform.shutdown)
        self.api = stage.Api(f"http://127.0.0.1:{self.platform.server_port}", "admin", "x")
        self.pauses: list[float] = []
        patched = mock.patch.object(stage.time, "sleep", self.pauses.append)
        patched.start()
        self.addCleanup(patched.stop)

    def test_a_read_and_a_put_wait_until_the_platform_is_back(self):
        """30 Dec 2026: a single 502 ended KPI-5."""
        self.platform.trouble = [502, "drop", 503, 504]
        self.assertEqual(self.api.get("/api/v1/runs/12"), {"body": ""})
        self.assertEqual(self.pauses, [2, 4, 5, 5])
        self.assertIn("connected again", self.out.getvalue())
        self.platform.trouble = ["lose"]
        self.assertEqual(self.api.expect(200, "PUT", "/api/v1/settings/limits", {"maxRps": 1}), {"body": '{"maxRps": 1}'})

    def test_gives_up_after_its_patience(self):
        self.platform.trouble = [502] * 100
        with mock.patch.object(stage, "PATIENCE_SEC", 60), self.assertRaisesRegex(RuntimeError, "502.*gave up after 61 s"):
            self.api.get("/api/v1/runs")

    def test_an_error_of_the_platform_itself_is_not_repeated(self):
        self.platform.trouble = [500]
        with self.assertRaisesRegex(RuntimeError, "500"):
            self.api.get("/api/v1/runs")
        self.assertEqual((self.platform.calls, self.pauses), (1, []))

    def test_an_ended_session_signs_in_again(self):
        self.platform.trouble = [401]
        self.api.get("/api/v1/runs")
        self.assertEqual(self.platform.logins, 2)

    def test_a_delete_whose_answer_was_lost_counts_as_done(self):
        self.platform.trouble = ["lose"]
        self.assertIsNone(self.api.expect(204, "DELETE", "/api/v1/scenarios/1/rules/2"))
        with self.assertRaisesRegex(RuntimeError, "404"):
            self.api.expect(204, "DELETE", "/api/v1/scenarios/1/rules/2")

    def test_a_start_is_neither_lost_nor_made_twice(self):
        cases = {"the start did not arrive": [None, "drop"], "its answer was lost": [None, "lose"], "502": [None, 502],
                 "lost, and the connection stays away": [None, "lose", "drop", 502], "did not arrive, twice": [None, "drop", None, "drop"]}
        for name, trouble in cases.items():
            with self.subTest(name):
                self.platform.runs = [7]
                self.platform.trouble = list(trouble)
                self.assertEqual(stage.start_run(self.api, {"scenarioId": 1}), 8)
                self.assertEqual(self.platform.runs, [8, 7])

    def test_a_refused_start_is_an_error(self):
        self.platform.trouble = [None, 409]
        with self.assertRaisesRegex(RuntimeError, "409"):
            stage.start_run(self.api, {"scenarioId": 1})


class SshTest(Results):
    def ssh(self, *results):
        done = [r if isinstance(r, Exception) else mock.Mock(returncode=r[0], stdout=r[1], stderr=r[2]) for r in results]
        return mock.patch.object(stage.subprocess, "run", side_effect=done)

    def test_waits_for_a_machine_that_is_away(self):
        away = (255, b"", b"ssh: connect to host 203.0.113.7 port 22: Connection timed out")
        with self.ssh(away, subprocess.TimeoutExpired("ssh", 60), (0, b"ok\n", b"")), mock.patch.object(stage.time, "sleep"):
            self.assertEqual(stage.remote(["ssh", "deploy@203.0.113.7", "docker", "start", "w"]), "ok")

    def test_a_refused_key_and_a_failed_command_end_at_once(self):
        for answer in ((255, b"", b"deploy@203.0.113.7: Permission denied (publickey)."), (1, b"", b"No such container: w")):
            with self.ssh(answer), self.assertRaisesRegex(RuntimeError, "Permission denied|No such container"):
                stage.remote(["ssh", "deploy@203.0.113.7", "docker", "start", "w"])

    def test_a_local_command_is_not_taken_for_a_lost_connection(self):
        with self.ssh((255, b"", b"boom")), self.assertRaisesRegex(RuntimeError, "ended with 255"):
            stage.remote(["docker", "start", "w"])


class DeadlineTest(unittest.TestCase):
    def test_standby_hardly_counts(self):
        with mock.patch.object(stage.time, "monotonic", side_effect=[0, 1, 15000, 15001, 15049]):
            deadline = stage.Deadline(60)
            self.assertEqual([deadline.passed() for _ in range(4)], [False, False, False, False])
            self.assertAlmostEqual(deadline.left, 60 - 1 - 10 - 1 - 10)


class NewStartTest(Results):
    def test_results_of_an_earlier_start_are_set_aside(self):
        stage.write_csv("kpi1.csv", [{"trial": 1}])
        stage.set_aside("kpi1.csv", "kpi3-kill.csv")
        self.assertEqual(stage.read_csv("kpi1.csv"), [])
        self.assertEqual(stage.read_csv("kpi1.previous.csv"), [{"trial": "1"}])


class LockedFileTest(Results):
    def test_waits_while_another_program_has_the_file_open(self):
        real, refused = os.replace, [PermissionError(5, "Access is denied")] * 3

        def replace(source, target):
            if refused:
                raise refused.pop()
            real(source, target)

        with mock.patch.object(stage.os, "replace", replace):
            stage.write_csv("a.csv", [{"x": 1}])
        self.assertEqual(stage.read_csv("a.csv"), [{"x": "1"}])


class PlatformLimits:
    """The API as `scale` uses it, for a platform whose workers hold 500 requests/s each."""

    normal = {"maxRps": 1000, "maxDurationSec": 1800, "k6Cpus": 1, "k6MemoryMb": 512, "warmupSec": 10}

    def __init__(self):
        self.limits = dict(self.normal)

    def get(self, path):
        return self.limits | {"updatedBy": "admin"}

    def expect(self, wanted, method, path, body):
        if method == "PUT":
            self.limits = body
        return {"id": 5}


class ScaleTest(Results):
    site = mock.Mock(target_url="http://demo-target:8090", worker_dockers=[])
    settings = {"reps": 3, "seed": 2026, "workers": [1, 2, 4], "duration": 40, "lightRate": 50, "firstRate": 400, "maxRate": 20_000, "k6Cpus": 0.3}

    def scale(self, api, stop_after=10_000, resume=False, **changed):
        runs = itertools.count(1)
        self.measured = []

        def measure(load, workers, rate):
            if next(runs) > stop_after:
                raise KeyboardInterrupt
            self.measured.append((workers, rate))
            assert api.limits["maxRps"] == kpi3.MAX_RATE and api.limits["k6Cpus"] == 0.3
            rps = min(rate, 500 * workers)
            return {"runId": 1, "status": "COMPLETED", "failureReason": "", "rps": rps, "errorRate": 0.0, "p95": 80.0, "p99": 90.0, "requests": 1}

        with mock.patch.object(kpi3.Load, "measure", measure):
            kpi3.scale(api, self.site, resume, **(self.settings | changed))

    def files(self):
        return [[{k: v for k, v in r.items()} for r in stage.read_csv(name)] for name in ("kpi3-probes.csv", "kpi3-scale.csv")]

    def test_stopped_anywhere_and_resumed_it_measures_the_same_once(self):
        self.scale(PlatformLimits())
        whole, all_runs = self.files(), list(self.measured)
        for stop in range(0, len(all_runs) + 1):
            with self.subTest(stopped_after=stop):
                api = PlatformLimits()
                if stop < len(all_runs):
                    with self.assertRaises(KeyboardInterrupt):
                        self.scale(api, stop)
                    self.assertEqual(api.limits, api.normal)
                    first = self.measured
                    self.scale(api, resume=True, reps=99, k6Cpus=None)  # the settings of the start count
                    self.assertEqual(self.files(), whole)
                    repeated = 0 if stop >= 2 else stop  # the light-load runs are one step
                    self.assertEqual(first[repeated:] + self.measured, all_runs)
                self.assertEqual(api.limits, api.normal)

    def test_limits_left_raised_by_a_machine_that_went_off_are_put_back(self):
        api = PlatformLimits()
        with self.assertRaises(KeyboardInterrupt):
            self.scale(api, 5)
        for how in ("resumed", "started again"):
            with self.subTest(how):
                stage.write_json(kpi3.SCALE_STATE, kpi3.saved(kpi3.SCALE_STATE) | {"raised": True})
                api.limits = api.normal | {"maxRps": kpi3.MAX_RATE, "k6Cpus": 0.3}
                self.scale(api, resume=how == "resumed")
                self.assertEqual(api.limits, api.normal)
                self.assertFalse(kpi3.saved(kpi3.SCALE_STATE)["raised"])

    def test_raised_limits_of_an_unknown_experiment_are_not_taken_for_normal(self):
        api = PlatformLimits()
        api.limits["maxRps"] = kpi3.MAX_RATE
        with self.assertRaisesRegex(SystemExit, "Settings"):
            self.scale(api)

    def test_nothing_or_another_stack_to_resume(self):
        with self.assertRaisesRegex(SystemExit, "nothing to resume"):
            self.scale(PlatformLimits(), resume=True)
        stage.write_json(kpi3.SCALE_STATE, {"target": "http://10.10.0.20:8090"})
        with self.assertRaisesRegex(SystemExit, "another stack"):
            self.scale(PlatformLimits(), resume=True)


class KillLoopTest(Results):
    site = mock.Mock(target_url="http://demo-target:8090", worker_dockers=[["docker"]])

    def kill(self, outcomes, resume=False):
        api = mock.Mock()
        api.expect.return_value = {"id": 5}

        def one_kill(load, site, state, pick):
            outcome = next(answers)
            if isinstance(outcome, BaseException):
                raise outcome
            return {"runId": outcome, "segment": 0, "detectSec": 13.1, "reissueSec": 14.2, "loadAgainSec": 16.0, "status": "COMPLETED", "reassigned": True}

        answers = iter(outcomes)
        with mock.patch.object(kpi3, "one_kill", one_kill), mock.patch.object(kpi3, "remote") as remote:
            kpi3.kill(api, self.site, resume, reps=3, seed=1, duration=90, rate=100, workers=2)
        return remote

    def test_a_repetition_it_could_not_watch_is_repeated_and_noted(self):
        self.kill([1, kpi3.Blind("no look"), 3, 4])
        self.assertEqual([(r["rep"], r["runId"], r["repeats"]) for r in stage.read_csv("kpi3-kill.csv")], [("1", "1", "0"), ("2", "3", "1"), ("3", "4", "0")])

    def test_resume_starts_the_killed_worker_again_and_does_the_rest(self):
        with self.assertRaises(KeyboardInterrupt):
            self.kill([1, KeyboardInterrupt()])
        stage.write_json(kpi3.KILL_STATE, kpi3.saved(kpi3.KILL_STATE) | {"victim": {"machine": 0, "container": "w2"}})
        remote = self.kill([2, 3], resume=True)
        remote.assert_called_once_with(["docker", "start", "w2"])
        self.assertIsNone(kpi3.saved(kpi3.KILL_STATE)["victim"])
        self.assertEqual([r["rep"] for r in stage.read_csv("kpi3-kill.csv")], ["1", "2", "3"])
        self.assertIn("3 of 3 within 15 s", self.out.getvalue())

    def test_a_new_start_starts_a_worker_that_was_left_stopped(self):
        stage.write_json(kpi3.KILL_STATE, {"target": self.site.target_url, "victim": {"machine": 0, "container": "w2"}})
        self.kill([1, 2, 3]).assert_called_once_with(["docker", "start", "w2"])

    def observe(self, gap):
        """A worker that is LOST 13 s after the kill; one answer of the API takes `gap` seconds."""
        clock = [1000.0]
        api = mock.Mock()

        def get(path):
            clock[0] += gap if 1012 < clock[0] < 1012 + 1 else 0.3
            if path.endswith("/workers"):
                return [{"id": 9, "status": "LOST" if clock[0] >= 1013 else "ONLINE", "lastHeartbeatAt": "2026-12-30T10:00:00Z"}]
            return {"run": {"status": "COMPLETED", "reassigned": True}, "summary": {"done": True},
                    "segments": [{"index": 0, "attempt": 2, "startedAt": "2026-12-30T10:00:16Z", "assignedAt": "2026-12-30T10:00:14Z"}]}

        api.get = get
        with mock.patch.object(kpi3.time, "time", lambda: clock[0]), mock.patch.object(kpi3.time, "sleep", lambda s: clock.__setitem__(0, clock[0] + s)), \
                mock.patch.object(kpi3, "remote", return_value=json.dumps([{"State": {"FinishedAt": "2026-12-30T10:00:00.5Z"}}])):
            return kpi3.observe(api, 1, {"index": 0, "attempt": 1, "workerId": 9, "workerName": "w"}, ["docker"], 999.9, 1000.0, 90)

    def test_a_loss_seen_after_a_blind_moment_does_not_count(self):
        row = self.observe(gap=0.3)
        self.assertAlmostEqual(row["detectSec"], 13.2, delta=0.6)
        self.assertLess(row["detectUncertaintySec"], 1)
        self.assertEqual((row["killedAt"], row["reissueSec"], row["loadAgainSec"]), ("2026-12-30T10:00:00.5Z", 13.5, 15.5))
        with self.assertRaisesRegex(kpi3.Blind, "no look at the worker"):
            self.observe(gap=40)


class UptimeTest(unittest.TestCase):
    def calls(self, *minutes):
        """Each minute as (minute, results of its regions)."""
        start = stage.instant("2026-12-31T10:00:07Z")
        return [(start + minute * uptime.MINUTE, f"region-{i}", passed) for minute, results in minutes for i, passed in enumerate(results)]

    def test_one_region_that_fails_lowers_the_share_but_is_no_outage(self):
        got = uptime.availability(self.calls((0, [True] * 3), (1, [True, True, False]), (2, [True] * 3)))
        self.assertEqual((got["calls"], got["passed"], got["availabilityPct"]), (9, 8, 88.889))
        self.assertEqual((got["minutesDown"], got["outages"], got["met"]), (0, [], False))

    def test_minutes_down_in_a_row_are_one_outage_and_gaps_are_named(self):
        down, up = [False, False, True], [True] * 3
        got = uptime.availability(self.calls((0, up), (1, down), (2, down), (3, up), (6, down)))
        self.assertEqual(got["outages"], [{"from": "2026-12-31T10:01:00+00:00", "minutes": 2}, {"from": "2026-12-31T10:06:00+00:00", "minutes": 1}])
        self.assertEqual((got["minutesObserved"], got["minutesNotObserved"], got["minutesDown"]), (5, 2, 3))

    def test_a_result_that_google_repeats_is_one_call(self):
        start = stage.instant("2026-12-31T10:00:30Z")
        points = [(start + i * uptime.MINUTE / 6, region, not (region == "a" and 6 <= i < 12)) for i in range(18) for region in "ab"]
        calls = uptime.once_a_minute(points)
        self.assertEqual(len(calls), 8)  # 3 calls a region, seen in 4 minutes
        self.assertEqual([(at.minute, region) for at, region, passed in calls if not passed], [(1, "a")])

    def test_99_percent_is_enough(self):
        self.assertTrue(uptime.availability(self.calls(*[(m, [m != 5]) for m in range(100)]))["met"])
        self.assertFalse(uptime.availability(self.calls(*[(m, [m not in (5, 9)]) for m in range(100)]))["met"])


class CapacityTest(unittest.TestCase):
    def look(self, clock, used, quota="200000 100000"):
        text = f"{quota}\n{clock} 99.0\n{300 * 2**20}\nusage_usec {int(used * 1e6)}\nuser_usec 1\nthrottled_usec 500000"
        with mock.patch.object(nfr02, "remote", return_value=text):
            return nfr02.look(["docker"], "control")

    def test_100_percent_is_both_cpus_busy(self):
        before = self.look(100.0, 10.0)
        self.assertEqual(before["cpus"], 2)
        self.assertEqual(nfr02.between(before, self.look(105.0, 20.0)), {"seconds": 5.0, "cpuPct": 100.0, "throttledSec": 0.0, "memoryMb": 300})
        self.assertEqual(nfr02.between(before, self.look(105.0, 12.5))["cpuPct"], 25.0)
        self.assertIsNone(self.look(1.0, 1.0, quota="max 100000")["cpus"])

    def test_the_rule(self):
        def judged(run, workers=(8,) * 200, status="COMPLETED"):
            rows = [{"phase": "idle", "cpuPct": 1.0, "throttledSec": 0, "memoryMb": 300}]
            rows += [{"phase": "run", "cpuPct": c, "throttledSec": 0, "memoryMb": 310} for c in run]
            got = nfr02.summary(rows, list(workers), 8, 200, status)
            return got["met"], got["valid"]

        self.assertEqual(judged([20.0] * 99 + [90.0]), (True, True))  # one peak is not the 95th percentile
        self.assertEqual(judged([20.0] * 90 + [70.0] * 10), (False, True))
        self.assertEqual(judged([20.0], workers=[3] * 4 + [8] * 196 + [5] * 4), (True, True))  # they start and stop one after another
        self.assertEqual(judged([20.0], workers=[8] * 98 + [7] * 4 + [8] * 98), (True, False))
        self.assertEqual(judged([20.0], workers=[7] * 20 + [8] * 180), (True, False))
        self.assertEqual(judged([20.0], workers=[7] * 200), (True, False))
        self.assertEqual(judged([20.0], status="FAILED"), (True, False))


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


K6_SUMMARY = """
    HTTP
    http_req_duration..............: avg=47.13ms min=12.4ms med=40.02ms max=1.2s p(90)=71.5ms p(95)={p95}
      { expected_response:true }...: avg=47.13ms min=12.4ms med=40.02ms max=1.2s p(90)=71.5ms p(95)=1ms
    http_req_failed................: {failed}% 3 out of 750
    http_reqs......................: 750 49.9/s
"""


def k6_summary(p95: str, failed: str) -> str:
    return K6_SUMMARY.replace("{p95}", p95).replace("{failed}", failed)


class ManualComparison(Results):
    """T-10: the right answers come from the numbers the person read."""

    def test_reads_the_two_numbers_of_a_summary(self):
        self.assertEqual(manual.numbers(k6_summary("82.5ms", "0.40")), {"p95Ms": 82.5, "errorPct": 0.4})

    def test_reads_every_way_k6_writes_a_duration(self):
        for text, expected in {"812.5µs": 0.8125, "47.13ms": 47.13, "1.2s": 1200, "1m2s": 62_000}.items():
            self.assertAlmostEqual(manual.milliseconds(text), expected)

    def test_the_rules_allow_exactly_their_limit(self):
        older = {"p95Ms": 100.0, "errorPct": 0.0}
        for p95, errors, expected in ((110.0, 1.0, "pass"), (110.1, 0.0, "fail"), (90.0, 1.01, "fail"), (90.0, 0.0, "pass")):
            self.assertEqual(manual.right_answer(older, {"p95Ms": p95, "errorPct": errors}), expected, (p95, errors))

    def test_ten_pairs_in_a_mixed_order_after_one_for_practice(self):
        pairs = manual.plan(10)
        self.assertEqual(len(pairs), 11)
        self.assertEqual(Counter(pairs[1:]), Counter(manual.CONDITIONS))
        self.assertNotEqual(pairs[1:], manual.CONDITIONS)

    def prepare_pairs(self, newer: list[str]) -> None:
        manual.folder().mkdir()
        for pair, p95 in enumerate(newer):
            manual.summary_file(pair, "older").write_text(k6_summary("100ms", "0.00"), encoding="utf-8")
            manual.summary_file(pair, "newer").write_text(k6_summary(p95, "0.00"), encoding="utf-8")

    def test_practice_does_not_count_and_wrong_answers_are_told_apart(self):
        self.prepare_pairs(["200ms", "105ms", "150ms", "104ms"])
        #      practice: Enter, f | right: Enter, a typing mistake, p | missed: Enter, p | false alarm: Enter, f
        with mock.patch("builtins.input", side_effect=["", "f", "", "x", "p", "", "p", "", "f"]):
            manual.compare()
        result = json.loads((stage.RESULTS / "manual.json").read_text(encoding="utf-8"))
        self.assertEqual({k: result[k] for k in ("pairs", "right", "missed", "falseAlarms")},
                         {"pairs": 3, "right": 1, "missed": 1, "falseAlarms": 1})

    def test_goes_on_after_a_stop_without_asking_again(self):
        self.prepare_pairs(["200ms", "105ms", "150ms"])
        with mock.patch("builtins.input", side_effect=["", "f", "", "p", KeyboardInterrupt]), self.assertRaises(KeyboardInterrupt):
            manual.compare()
        with mock.patch("builtins.input", side_effect=["", "f"]) as asked:
            manual.compare()
        self.assertEqual(asked.call_count, 2)
        self.assertEqual([row["pair"] for row in stage.read_csv("manual.csv")], ["0", "1", "2"])

    def test_new_pairs_never_replace_answered_ones(self):
        stage.write_csv("manual.csv", [{"pair": 1, "answer": "pass", "seconds": 9.5}])
        with self.assertRaises(SystemExit):
            manual.prepare(10)


if __name__ == "__main__":
    unittest.main()
