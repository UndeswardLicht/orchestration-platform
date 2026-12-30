"""What every KPI experiment shares: the API client, the stack it runs against, and the result files.

The default stack is the QA environment (sh testing/qa-env.sh up). Another one, for example the experiment VMs
of deploy/gcp/experiment-vms.sh, is described by a small TOML file (--site FILE, see site.example.toml). It
holds addresses and commands, never a password or a token.
"""

from __future__ import annotations

import csv
import getpass
import http.client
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
from collections.abc import Callable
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


def put_in_place(part: Path, path: Path, patience: float = 60) -> None:
    """Replaces `path` as a whole. Windows refuses that while another program (a virus scanner, Excel) has the file open."""
    until = time.monotonic() + patience
    while True:
        try:
            return os.replace(part, path)
        except PermissionError:
            if time.monotonic() > until:
                raise
            time.sleep(0.05)


def write_csv(name: str, rows: list[dict]) -> Path:
    RESULTS.mkdir(parents=True, exist_ok=True)
    path = RESULTS / name
    part = path.with_suffix(".part")  # replaced as a whole: a machine that goes off leaves the file before or after, never half
    with part.open("w", newline="", encoding="utf-8") as out:
        writer = csv.DictWriter(out, fieldnames=list(rows[0]))
        writer.writeheader()
        writer.writerows(rows)
    put_in_place(part, path)
    return path


def set_aside(*names: str) -> None:
    """For a new start: results of an earlier one become *.previous.*, so --resume can never mix the two."""
    for name in names:
        path = RESULTS / name
        if path.exists():
            put_in_place(path, path.with_suffix(".previous" + path.suffix))
            print(f"The earlier {name} is now {path.stem}.previous{path.suffix}", flush=True)


def read_csv(name: str) -> list[dict]:
    path = RESULTS / name
    if not path.exists():
        return []
    with path.open(newline="", encoding="utf-8") as lines:
        return list(csv.DictReader(lines))


def write_json(name: str, value: object) -> Path:
    RESULTS.mkdir(parents=True, exist_ok=True)
    path = RESULTS / name
    part = path.with_suffix(".part")
    part.write_text(json.dumps(value, indent=1), encoding="utf-8")
    put_in_place(part, path)
    return path


# ---- times --------------------------------------------------------------------------------------------------


def instant(text: str) -> datetime:
    """An ISO-8601 time with a zone. Docker writes nanoseconds, of which Python keeps the microseconds."""
    return datetime.fromisoformat(text.replace("Z", "+00:00"))


def seconds_between(start: str, end: str) -> float:
    return round((instant(end) - instant(start)).total_seconds(), 3)


# ---- lost connections ----------------------------------------------------------------------------------------

PATIENCE_SEC = 2 * 3600  # an experiment runs for hours; the load runs without this machine, so waiting harms nothing
GATEWAY = (502, 503, 504)  # the proxy answers, the platform behind it does not (yet)


class LostConnection(RuntimeError):
    """No answer: the network, the machine or the platform behind its proxy is away. Whether a command arrived is unknown."""


def wait_out(what: str, action: Callable[[], object], patience: float | None = None) -> object:
    """The result of `action`, which is repeated while the connection is lost. Only for what may safely happen twice."""
    limit = PATIENCE_SEC if patience is None else patience
    waited, pause = 0, 2
    while True:
        try:
            result = action()
        except LostConnection as lost:
            if waited >= limit:
                raise RuntimeError(f"{what}: {lost}; gave up after {waited} s of waiting") from lost
            if not waited:
                print(f"  {datetime.now():%H:%M:%S} {what}: {lost}. Trying again for up to {limit / 60:.0f} minutes", flush=True)
            time.sleep(pause)
            waited, pause = waited + pause, min(5, 2 * pause)
        else:
            if waited:
                print(f"  {datetime.now():%H:%M:%S} {what}: connected again", flush=True)
            return result


class Deadline:
    """A time limit in which standby of this machine and a lost connection hardly count: one step is at most STEP_SEC."""

    STEP_SEC = 10

    def __init__(self, seconds: float):
        self.left = seconds
        self.last = time.monotonic()

    def passed(self) -> bool:
        now = time.monotonic()
        self.left -= min(now - self.last, self.STEP_SEC)
        self.last = now
        return self.left <= 0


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
            return remote(self.password_command)
        return getpass.getpass(f"Password of {self.login} at {self.base_url}: ")


def run(command: list[str], stdin: str | None = None, timeout: float = 60) -> str:
    """The command's output. Its error output is shown when it fails."""
    ssh = Path(command[0]).stem == "ssh"
    # bytes: text mode would send "\r\n" to a container's shell on Windows
    try:
        done = subprocess.run(command, input=None if stdin is None else stdin.encode(), capture_output=True, timeout=timeout)
    except subprocess.TimeoutExpired:
        if ssh:
            raise LostConnection(f"ssh gave no answer within {timeout:.0f} s") from None
        raise
    if done.returncode != 0:
        error = done.stderr.decode(errors="replace").strip()[-400:]
        # 255 is ssh's own error, not the command's; a key that is refused is refused again
        if ssh and done.returncode == 255 and not any(text in error for text in ("Permission denied", "verification failed", "Too many auth")):
            raise LostConnection(f"ssh: {error.splitlines()[-1] if error else 'connection closed'}")
        raise RuntimeError(f"{' '.join(command[:4])} … ended with {done.returncode}: {error}")
    return done.stdout.decode(errors="replace").strip()


def remote(command: list[str], stdin: str | None = None) -> str:
    """`run` for a command that may run twice (inspect, start, set a value): waits while its machine is unreachable."""
    return wait_out("ssh", lambda: run(command, stdin))


class DemoTarget:
    """The Demo Target's admin endpoints, called inside its container, so the admin token never leaves it."""

    def __init__(self, site: Site):
        self.site = site

    def admin(self, method: str, path: str) -> object:
        body = "--post-data= " if method == "POST" else ""
        script = (f'wget -qO- {body}--header "X-Admin-Token: $(cat /run/secrets/DEMO_ADMIN_TOKEN)" '
                  f'"http://127.0.0.1:8090/admin/{path}"\n')
        # the script goes in on stdin: no quoting through ssh, and Git Bash rewrites no paths
        return json.loads(remote([*self.site.target_docker, "exec", "-i", self.site.target_container, "sh", "-s"], stdin=script))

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
        self.sign_in(patience=120)  # a restart of the platform takes a minute; longer, a wrong address is likelier

    def sign_in(self, patience: float | None = None) -> None:
        def attempt() -> int:
            self._connected("GET", "/api/v1/auth/csrf")
            return self._connected("POST", "/api/v1/auth/login", self.credentials)[0]

        status = wait_out("sign-in", attempt, patience)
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
            with error:
                raw, status = error.read(), error.code
        try:
            return status, json.loads(raw) if raw else None
        except json.JSONDecodeError:
            return status, raw.decode(errors="replace")

    def call(self, method: str, path: str, body: object | None = None) -> tuple[int, object]:
        """One call. An experiment runs for hours: an ended session signs in again, and while the connection is lost,
        whatever may happen twice is repeated. A POST is not, because it may have arrived: LostConnection (see start_run)."""
        sent = 0

        def attempt() -> tuple[int, object]:
            nonlocal sent
            sent += 1
            return self._connected(method, path, body)

        def patient() -> tuple[int, object]:
            return attempt() if method == "POST" else wait_out(method, attempt)

        status, answer = patient()
        if status == 401:
            self.sign_in()
            status, answer = patient()
        if method == "DELETE" and status == 404 and sent > 1:
            return 204, None  # an earlier attempt arrived, only its answer did not
        return status, answer

    def _connected(self, method: str, path: str, body: object | None = None) -> tuple[int, object]:
        """The platform's own answer, or LostConnection."""
        try:
            status, answer = self._send(method, path, body)
        except (OSError, http.client.HTTPException) as error:  # URLError, timeouts and resets are OSErrors
            reason = getattr(error, "reason", error)
            if isinstance(reason, ssl.SSLCertVerificationError):
                raise
            raise LostConnection(f"no connection ({reason})") from error
        if status in GATEWAY:
            raise LostConnection(f"the platform does not answer ({status})")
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
    password = site.password()
    try:
        return Api(site.base_url, site.login, password, site.verify_tls)
    except RuntimeError as error:
        raise SystemExit(f"{site.name}: {error}") from None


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


def start_run(api: Api, body: dict) -> int:
    """Starts a run and gives its id. If the answer is lost, the scenario's newest run tells whether the start arrived,
    so no start is lost and none happens twice. The scenario must be used by this experiment only."""

    def newest() -> int:
        return max((r["id"] for r in api.get(f"/api/v1/runs?scenarioId={body['scenarioId']}&size=1")["items"]), default=0)

    before = newest()
    for _ in range(20):
        try:
            return api.expect(202, "POST", "/api/v1/runs", body)["runId"]
        except LostConnection as lost:
            print(f"  start of a run: {lost}", flush=True)
            time.sleep(3)  # a request that is still on its way
            found = newest()
            if found > before:
                return found
    raise RuntimeError("20 starts of a run got no answer")


def wait_end(api: Api, run_id: int, timeout: float) -> dict:
    """The run's details once it ended (a COMPLETED run: with its final summary), or as they are after timeout."""
    deadline = Deadline(timeout)
    while True:
        details = api.get(f"/api/v1/runs/{run_id}")
        run = details["run"]
        if run["status"] in ENDED and (run["status"] != "COMPLETED" or (details["summary"] or {}).get("done")):
            return details
        if deadline.passed():
            return details
        time.sleep(1)


def wait_free(api: Api, workers: int, timeout: float = 60) -> None:
    deadline = Deadline(timeout)
    while not deadline.passed():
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
