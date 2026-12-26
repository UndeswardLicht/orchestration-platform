"""What every KPI experiment shares: the API client, the stack it runs against, and the result files.

The default stack is the QA environment (sh testing/qa-env.sh up). Another one, for example the experiment VMs
of deploy/gcp/experiment-vms.sh, is described by a small TOML file (--site FILE, see site.example.toml). It
holds addresses and commands, never a password or a token.
"""

from __future__ import annotations

import csv
import getpass
import http.cookiejar
import json
import os
import socket
import ssl
import subprocess
import time
import tomllib
import urllib.error
import urllib.parse
import urllib.request
from dataclasses import dataclass, field
from datetime import datetime, timezone
from pathlib import Path

HERE = Path(__file__).resolve().parent
ROOT = HERE.parent.parent
RESULTS = HERE / "results"  # --out changes it (use_results)
NL = "\n"
ENDED = ("COMPLETED", "FAILED", "CANCELLED")

# ---- results ------------------------------------------------------------------------------------------------


def use_results(folder: Path) -> None:
    global RESULTS
    RESULTS = folder
    RESULTS.mkdir(parents=True, exist_ok=True)


def write_csv(name: str, rows: list[dict]) -> Path:
    RESULTS.mkdir(parents=True, exist_ok=True)
    path = RESULTS / name
    with path.open("w", newline="", encoding="utf-8") as out:
        writer = csv.DictWriter(out, fieldnames=list(rows[0]))
        writer.writeheader()
        writer.writerows(rows)
    return path


def read_csv(name: str) -> list[dict]:
    path = RESULTS / name
    if not path.exists():
        return []
    with path.open(newline="", encoding="utf-8") as lines:
        return list(csv.DictReader(lines))


def write_json(name: str, value: object) -> Path:
    RESULTS.mkdir(parents=True, exist_ok=True)
    path = RESULTS / name
    path.write_text(json.dumps(value, indent=1), encoding="utf-8")
    return path


# ---- times --------------------------------------------------------------------------------------------------


def instant(text: str) -> datetime:
    """An ISO-8601 time with a zone. Docker writes nanoseconds, of which Python keeps the microseconds."""
    return datetime.fromisoformat(text.replace("Z", "+00:00"))


def seconds_between(start: str, end: str) -> float:
    return round((instant(end) - instant(start)).total_seconds(), 3)


# ---- the stack ----------------------------------------------------------------------------------------------


@dataclass
class Site:
    """Where the parts of the stack are and how to reach the Docker engines of the Demo Target and the workers."""

    name: str = "QA stack (testing/qa-env.sh)"
    base_url: str = "https://localhost:18543"
    verify_tls: bool = False  # the QA stack's certificate comes from Caddy's local CA
    login: str = "admin"
    password_command: list[str] = field(default_factory=lambda: ["sh", str(ROOT / "testing" / "qa-env.sh"), "password"])
    target_url: str = "http://demo-target:8090"
    # The docker command line of each machine, e.g. ["ssh", "deploy@10.10.0.7", "docker"]
    target_docker: list[str] = field(default_factory=lambda: ["docker"])
    target_container: str = "ltp-qa-demo-target-1"
    worker_dockers: list[list[str]] = field(default_factory=lambda: [["docker"]])

    @staticmethod
    def load(path: Path | None) -> "Site":
        if path is None:
            return Site()
        data = tomllib.loads(path.read_text(encoding="utf-8"))
        return Site(
            name=data["name"],
            base_url=data["base_url"].rstrip("/"),
            verify_tls=data.get("verify_tls", True),
            login=data.get("login", "admin"),
            password_command=data.get("password_command", []),
            target_url=data["target"]["url"],
            target_docker=data["target"].get("docker", ["docker"]),
            target_container=data["target"]["container"],
            worker_dockers=[w["docker"] for w in data["workers"]],
        )

    def password(self) -> str:
        """LTP_ADMIN_PASSWORD, else the site's command, else asked for. Never written anywhere."""
        if os.environ.get("LTP_ADMIN_PASSWORD"):
            return os.environ["LTP_ADMIN_PASSWORD"]
        if self.password_command:
            return run(self.password_command)
        return getpass.getpass(f"Password of {self.login} at {self.base_url}: ")


def run(command: list[str], stdin: str | None = None, timeout: float = 60) -> str:
    """The command's output. Its error output is shown when it fails."""
    # bytes: text mode would send "\r\n" to a container's shell on Windows
    done = subprocess.run(command, input=None if stdin is None else stdin.encode(), capture_output=True, timeout=timeout)
    if done.returncode != 0:
        raise RuntimeError(f"{' '.join(command[:4])} … ended with {done.returncode}: {done.stderr.decode(errors='replace').strip()[-400:]}")
    return done.stdout.decode(errors="replace").strip()


class DemoTarget:
    """The Demo Target's admin endpoints, called inside its container, so the admin token never leaves it."""

    def __init__(self, site: Site):
        self.site = site

    def admin(self, method: str, path: str) -> object:
        body = "--post-data= " if method == "POST" else ""
        script = (f'wget -qO- {body}--header "X-Admin-Token: $(cat /run/secrets/DEMO_ADMIN_TOKEN)" '
                  f'"http://127.0.0.1:8090/admin/{path}"\n')
        # the script goes in on stdin: no quoting through ssh, and Git Bash rewrites no paths
        return json.loads(run([*self.site.target_docker, "exec", "-i", self.site.target_container, "sh", "-s"], stdin=script))

    def latency(self, factor: float) -> None:
        now = self.admin("POST", f"latency?factor={factor}")["latencyFactor"]
        if abs(now - factor) > 1e-9:
            raise RuntimeError(f"the Demo Target has latency factor {now}, not {factor}")

    def reset(self) -> None:
        self.admin("POST", "reset")


# ---- API client ---------------------------------------------------------------------------------------------

_resolve = socket.getaddrinfo


def ipv4_first(*args, **kwargs) -> list:
    """The stack publishes its ports on 127.0.0.1 only. "localhost" gives ::1 first, and Windows needs 2 s to find that
    nobody listens there: 2 s more on every call, which made a lost worker look 1 to 2 s later than it was."""
    return sorted(_resolve(*args, **kwargs), key=lambda found: found[0] != socket.AF_INET)


socket.getaddrinfo = ipv4_first


class Api:
    """The public API with a session cookie and the CSRF token, as the web app uses it."""

    def __init__(self, base: str, login: str, password: str, verify_tls: bool = False):
        self.base = base
        self.credentials = {"login": login, "password": password}
        self.jar = http.cookiejar.CookieJar()
        context = ssl.create_default_context()
        if not verify_tls:
            context.check_hostname = False
            context.verify_mode = ssl.CERT_NONE
        self.opener = urllib.request.build_opener(
            urllib.request.HTTPCookieProcessor(self.jar), urllib.request.HTTPSHandler(context=context)
        )
        self.sign_in()

    def sign_in(self) -> None:
        self._send("GET", "/api/v1/auth/csrf")
        status, _ = self._send("POST", "/api/v1/auth/login", self.credentials)
        if status != 200:
            raise SystemExit(f"sign-in failed: {status}")

    def _xsrf(self) -> str:
        return next((c.value for c in self.jar if c.name == "XSRF-TOKEN"), "")

    def _send(self, method: str, path: str, body: object | None = None) -> tuple[int, object]:
        data = None if body is None else json.dumps(body).encode()
        request = urllib.request.Request(self.base + path, data=data, method=method)
        request.add_header("X-XSRF-TOKEN", self._xsrf())
        if data is not None:
            request.add_header("Content-Type", "application/json")
        try:
            with self.opener.open(request, timeout=30) as response:
                raw = response.read()
                status = response.status
        except urllib.error.HTTPError as error:
            raw, status = error.read(), error.code
        try:
            return status, json.loads(raw) if raw else None
        except json.JSONDecodeError:
            return status, raw.decode(errors="replace")

    def call(self, method: str, path: str, body: object | None = None) -> tuple[int, object]:
        """One call. An experiment runs for hours: an ended session signs in again, and a read that found no
        connection is repeated. A write is not repeated, because it may have arrived (a second run would start)."""
        for attempt in range(1, 6):
            try:
                status, answer = self._send(method, path, body)
                break
            except (urllib.error.URLError, TimeoutError, ConnectionError):
                if method != "GET" or attempt == 5:
                    raise
                time.sleep(2 * attempt)
        if status == 401:
            self.sign_in()
            status, answer = self._send(method, path, body)
        return status, answer

    def get(self, path: str) -> object:
        status, body = self.call("GET", path)
        if status != 200:
            raise RuntimeError(f"GET {path}: {status} {body}")
        return body

    def expect(self, wanted: int, method: str, path: str, body: object | None = None) -> object:
        """A write that must answer with the status `wanted`."""
        status, answer = self.call(method, path, body)
        if status != wanted:
            raise RuntimeError(f"{method} {path}: {status} {answer}")
        return answer


def connect(site: Site) -> Api:
    return Api(site.base_url, site.login, site.password(), site.verify_tls)


# ---- steps the experiments share ----------------------------------------------------------------------------


def scenario(api: Api, name: str, script: str) -> int:
    return api.expect(201, "POST", "/api/v1/scenarios", {"name": f"{name} {int(time.time())}", "script": script})["id"]


def ensure_target(api: Api, site: Site, demo: DemoTarget) -> None:
    """Makes the Demo Target a verified target (US-21) if it is not one yet: add, publish its token, check."""
    host = urllib.parse.urlsplit(site.target_url).hostname
    found = next((t for t in api.get("/api/v1/targets") if t["host"] == host), None)
    target = found or api.expect(201, "POST", "/api/v1/targets", {"host": host})
    if target["status"] == "VERIFIED":
        return
    token = api.get(f"/api/v1/targets/{target['id']}")["proof"]["token"]
    demo.admin("POST", f"verification-tokens?token={token}")
    checked = api.expect(200, "POST", f"/api/v1/targets/{target['id']}/verify")
    if checked["status"] != "VERIFIED":
        raise SystemExit(f"{host} could not be verified: {checked['lastError']}")
    print(f"{host} is now a verified target")


def wait_end(api: Api, run_id: int, timeout: float) -> dict:
    """The run's details once it ended (a COMPLETED run: with its final summary), or as they are after timeout."""
    until = time.time() + timeout
    while True:
        details = api.get(f"/api/v1/runs/{run_id}")
        run = details["run"]
        if run["status"] in ENDED and (run["status"] != "COMPLETED" or (details["summary"] or {}).get("done")):
            return details
        if time.time() > until:
            return details
        time.sleep(1)


def wait_free(api: Api, workers: int, timeout: float = 60) -> None:
    until = time.time() + timeout
    while time.time() < until:
        online = [w for w in api.get("/api/v1/workers") if w["status"] == "ONLINE"]
        busy = {s["workerId"] for r in api.get("/api/v1/runs?size=20")["items"] if r["status"] in ("QUEUED", "RUNNING", "CANCELLING")
                for s in api.get(f"/api/v1/runs/{r['id']}")["segments"]}
        if len([w for w in online if w["id"] not in busy]) >= workers:
            return
        time.sleep(1)
    raise RuntimeError(f"{workers} workers did not become free")


def environment(api: Api, site: Site, **parameters: object) -> dict:
    """What a result depends on: time, versions, machine sizes, limits, and the experiment's own parameters."""
    workers = api.get("/api/v1/workers")
    commit = subprocess.run(["git", "-C", str(ROOT), "rev-parse", "--short", "HEAD"], capture_output=True, text=True).stdout.strip()
    dirty = bool(subprocess.run(["git", "-C", str(ROOT), "status", "--porcelain"], capture_output=True, text=True).stdout.strip())
    limits = api.get("/api/v1/settings/limits")
    return {
        "at": datetime.now(timezone.utc).isoformat(timespec="seconds"),
        "site": site.name,
        "commit": commit + (" + uncommitted changes" if dirty else ""),
        "workers": [{k: w.get(k) for k in ("name", "status", "cpus", "memMb", "version")} for w in workers],
        "limits": {k: v for k, v in limits.items() if k != "updatedBy"},
        "k6": "grafana/k6:2.4.0",
        **({"parameters": parameters} if parameters else {}),
    }
