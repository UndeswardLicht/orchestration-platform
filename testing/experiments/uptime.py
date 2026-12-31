"""NFR-04, availability: is the public platform reachable at least 99 % of the time?

    python testing/experiments/uptime.py create     Google Cloud calls the health page once a minute from several regions
    python testing/experiments/uptime.py report     availability so far → results/uptime.json, results/uptime-failures.csv
    python testing/experiments/uptime.py delete     removes the check, and with it the way to report: run "report" first

The probe is an uptime check of Google Cloud Monitoring, so it needs no machine of ours and also sees an outage of the
whole VM. A call passes if GET /actuator/health answers 200 with "status":"UP" over HTTPS with a valid certificate
within 10 s. The health page includes the database.

How it is counted:
  - every region calls once a minute. Google writes the latest result down every 10 s; the last one of each minute counts;
  - availability = passed calls / all calls. Nothing is taken out: deploys and planned restarts count as downtime;
  - a minute is DOWN if more than half of its calls failed. Minutes in a row that are DOWN are one outage;
  - minutes without any call are named as "not observed" and count neither way.
Google keeps the calls for 6 weeks.

Needs gcloud, signed in (deploy/gcp/README.md). GCP_PROJECT, GCP_REGION and GCP_VM_NAME as in deploy/gcp/create-vm.sh;
the host is that VM's reserved address, or --host. Project and host are not written to the results.
"""

from __future__ import annotations

import argparse
import json
import os
import shutil
import subprocess
import sys
import time
import urllib.error
import urllib.parse
import urllib.request
from collections import defaultdict
from datetime import datetime, timedelta, timezone

import stage
from stage import instant, write_csv, write_json

NAME = "LTP availability (NFR-04)"
TARGET = 0.99
API = "https://monitoring.googleapis.com/v3/projects/"
MINUTE = timedelta(minutes=1)


def gcloud(*args: str) -> str:
    program = shutil.which("gcloud")  # on Windows a .cmd file, which subprocess does not find by its short name
    if not program:
        raise SystemExit("gcloud is not installed (deploy/gcp/README.md)")
    done = subprocess.run([program, *args], capture_output=True, text=True)
    if done.returncode != 0:
        raise SystemExit(f"gcloud {' '.join(args[:3])}: {done.stderr.strip()[-300:]}")
    return done.stdout.strip()


class Monitoring:
    def __init__(self) -> None:
        self.project = os.environ.get("GCP_PROJECT") or gcloud("config", "get-value", "project")
        self.token = gcloud("auth", "print-access-token")

    def call(self, method: str, path: str, body: dict | None = None, **query: str) -> dict:
        url = f"{API}{self.project}/{path}" + (f"?{urllib.parse.urlencode(query)}" if query else "")
        request = urllib.request.Request(url, method=method, data=None if body is None else json.dumps(body).encode(),
                                         headers={"Authorization": f"Bearer {self.token}", "Content-Type": "application/json"})
        for pause in (15, 30, 60, None):  # 429: Google's quota of queries per minute, seen now and then even on the first one
            try:
                with urllib.request.urlopen(request, timeout=60) as response:
                    return json.loads(response.read() or b"{}")
            except urllib.error.HTTPError as error:
                if error.code == 429 and pause:
                    print(f"Google's quota per minute is used up; again in {pause} s", flush=True)
                    time.sleep(pause)
                    continue
                raise SystemExit(f"Google Cloud Monitoring answered {error.code}: {error.read().decode(errors='replace')[:400]}") from None

    def check(self) -> dict | None:
        found = self.call("GET", "uptimeCheckConfigs", pageSize="100").get("uptimeCheckConfigs", [])
        return next((c for c in found if c["displayName"] == NAME), None)

    def calls(self, check_id: str, start: datetime, end: datetime) -> list[tuple[datetime, str, bool]]:
        """Every call as (time, region, passed)."""
        out, page = [], ""
        while True:
            answer = self.call("GET", "timeSeries", pageSize="50000", pageToken=page, **{
                "filter": f'metric.type="monitoring.googleapis.com/uptime_check/check_passed" AND metric.labels.check_id="{check_id}"',
                "interval.startTime": start.isoformat(), "interval.endTime": end.isoformat()})
            for series in answer.get("timeSeries", []):
                region = series["metric"]["labels"]["checker_location"]
                out += [(instant(p["interval"]["endTime"]), region, p["value"]["boolValue"]) for p in series["points"]]
            page = answer.get("nextPageToken", "")
            if not page:
                return once_a_minute(out)


def once_a_minute(points: list[tuple[datetime, str, bool]]) -> list[tuple[datetime, str, bool]]:
    """Google repeats the result of a call every 10 s until the next call: the last one per region and minute is kept."""
    last = {(region, at.replace(second=0, microsecond=0)): (at, region, passed) for at, region, passed in sorted(points)}
    return sorted(last.values())


def public_host() -> str:
    region, vm = os.environ.get("GCP_REGION", "europe-west1"), os.environ.get("GCP_VM_NAME", "ltp-vm")
    address = gcloud("compute", "addresses", "describe", f"{vm}-ip", "--region", region, "--format", "value(address)")
    return address.replace(".", "-") + ".sslip.io"


def config(project: str, host: str) -> dict:
    return {
        "displayName": NAME,
        "monitoredResource": {"type": "uptime_url", "labels": {"project_id": project, "host": host}},
        "httpCheck": {"path": "/actuator/health", "port": 443, "useSsl": True, "validateSsl": True, "requestMethod": "GET",
                      "acceptedResponseStatusCodes": [{"statusValue": 200}]},
        "contentMatchers": [{"content": '"status":"UP"', "matcher": "CONTAINS_STRING"}],
        "period": "60s", "timeout": "10s",
    }


def availability(calls: list[tuple[datetime, str, bool]]) -> dict:
    """The numbers of the report (rules: top of this file)."""
    minutes: dict[datetime, list[bool]] = defaultdict(list)
    for at, _, passed in calls:
        minutes[at.replace(second=0, microsecond=0)].append(passed)
    down = sorted(m for m, results in minutes.items() if sum(results) * 2 < len(results))
    outages: list[list[datetime]] = []
    for minute in down:
        if outages and minute - outages[-1][1] == MINUTE:
            outages[-1][1] = minute
        else:
            outages.append([minute, minute])
    first, last = min(minutes), max(minutes)
    passed = sum(p for _, _, p in calls)
    share = passed / len(calls)
    return {
        "from": first.isoformat(), "to": (last + MINUTE).isoformat(), "days": round((last + MINUTE - first) / timedelta(days=1), 2),
        "regions": sorted({region for _, region, _ in calls}), "calls": len(calls), "passed": passed,
        "availabilityPct": round(100 * share, 3), "targetPct": 100 * TARGET, "met": share >= TARGET,
        "minutesObserved": len(minutes), "minutesNotObserved": round((last - first) / MINUTE) + 1 - len(minutes), "minutesDown": len(down),
        "outages": [{"from": a.isoformat(), "minutes": round((b - a) / MINUTE) + 1} for a, b in outages],
    }


def create(cloud: Monitoring, host: str | None) -> None:
    if cloud.check():
        print("The check exists already; nothing changed")
        return
    cloud.call("POST", "uptimeCheckConfigs", config(cloud.project, host or public_host()))
    print("Created: one call a minute from every region. The first results come after about 5 minutes")


def report(cloud: Monitoring) -> None:
    check = cloud.check()
    if not check:
        raise SystemExit("There is no check: uptime.py create")
    end = datetime.now(timezone.utc)
    calls = cloud.calls(check["name"].rsplit("/", 1)[1], end - timedelta(days=42), end)
    if not calls:
        raise SystemExit("No results yet: they come about 5 minutes after the start")
    numbers = availability(calls)
    write_json("uptime.json", numbers)
    write_csv("uptime-failures.csv", [{"at": at.isoformat(), "region": region} for at, region, passed in calls if not passed]
              or [{"at": "", "region": "no call failed"}])
    print(f"NFR-04 availability: {numbers['availabilityPct']} % of {numbers['calls']} calls in {numbers['days']} days "
          f"(target ≥ {numbers['targetPct']:.0f} %); {numbers['minutesDown']} minutes down in {len(numbers['outages'])} outages, "
          f"{numbers['minutesNotObserved']} minutes not observed")


def main() -> None:
    for stream in (sys.stdout, sys.stderr):
        stream.reconfigure(encoding="utf-8")
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("what", choices=["create", "report", "delete"])
    parser.add_argument("--host", help="host name of the platform; default: the address of the VM")
    args = parser.parse_args()
    cloud = Monitoring()
    if args.what == "create":
        create(cloud, args.host)
    elif args.what == "report":
        report(cloud)
    elif check := cloud.check():
        cloud.call("DELETE", f"uptimeCheckConfigs/{check['name'].rsplit('/', 1)[1]}")
        print("Deleted")
    else:
        print("There is no check")


if __name__ == "__main__":
    main()
