#!/usr/bin/env python3
"""Turns test and lint results into readable reports for a GitHub Actions run.

Writes a Markdown table to the run's summary page ($GITHUB_STEP_SUMMARY; stdout when run locally) and
prints GitHub annotations for every failed test, so failures show up on the run page and in the pull
request. Standard library only. The exit code is always 0: the step that ran the tests or the linter is
the one that fails the job.

  ci_summary.py junit "Backend tests" "**/target/surefire-reports/TEST-*.xml"
  ci_summary.py lint  "Web lint (oxlint)" web/reports/lint.txt
  ci_summary.py format "Web format (Prettier)" web/reports/format.txt
  ci_summary.py coverage "Backend coverage (JaCoCo)" "**/target/site/jacoco/jacoco.csv"   (run in the repository root)
  ci_summary.py trivy "Dependency scan (Trivy)" reports/trivy-jars.json
"""

import csv
import glob
import json
import os
import re
import sys
import xml.etree.ElementTree as ET


def out(markdown: str) -> None:
    target = os.environ.get("GITHUB_STEP_SUMMARY")
    if target:
        with open(target, "a", encoding="utf-8") as f:
            f.write(markdown + "\n")
    else:
        print(markdown)


def annotate(level: str, title: str, message: str) -> None:
    # Workflow commands must stay on one line
    message = message.replace("%", "%25").replace("\r", "").replace("\n", "%0A")
    title = title.replace(",", " ").replace("::", " ")
    print(f"::{level} title={title}::{message}")


def first_line(text: str | None, limit: int = 200) -> str:
    line = (text or "").strip().splitlines()[0] if (text or "").strip() else ""
    return line if len(line) <= limit else line[: limit - 1] + "…"


def junit(title: str, patterns: list[str]) -> None:
    files = sorted({f for p in patterns for f in glob.glob(p, recursive=True)})
    suites = []
    failed = []
    for path in files:
        root = ET.parse(path).getroot()
        for suite in [root] if root.tag == "testsuite" else root.iter("testsuite"):
            cases = list(suite.iter("testcase"))
            if not cases:
                continue
            counts = {"tests": len(cases), "failed": 0, "skipped": 0, "time": 0.0}
            for case in cases:
                counts["time"] += float(case.get("time") or 0)
                problem = case.find("failure")
                if problem is None:
                    problem = case.find("error")
                if problem is not None:
                    counts["failed"] += 1
                    name = f"{case.get('classname') or suite.get('name')} › {case.get('name')}"
                    failed.append((name, first_line(problem.get("message") or problem.text)))
                elif case.find("skipped") is not None:
                    counts["skipped"] += 1
            suites.append((suite.get("name") or os.path.basename(path), counts))

    total = sum(c["tests"] for _, c in suites)
    bad = sum(c["failed"] for _, c in suites)
    skipped = sum(c["skipped"] for _, c in suites)
    seconds = sum(c["time"] for _, c in suites)
    icon = "❌" if bad else ("⚠️" if total == 0 else "✅")

    lines = [f"### {icon} {title}", ""]
    if total == 0:
        lines.append(f"No test results found ({', '.join(patterns)}).")
    else:
        lines += [
            "| Tests | Passed | Failed | Skipped | Suites | Test time (sum) |",
            "|---:|---:|---:|---:|---:|---:|",
            f"| **{total}** | {total - bad - skipped} | {bad} | {skipped} | {len(suites)} | {seconds:.1f} s |",
        ]
    if failed:
        lines += ["", "**Failed tests**", ""]
        lines += [f"- `{name}`: {message}" for name, message in failed[:50]]
        if len(failed) > 50:
            lines.append(f"- … and {len(failed) - 50} more")
        for name, message in failed:
            annotate("error", f"{title}: {name}", message or "failed")
    if suites:
        lines += ["", "<details><summary>Per suite</summary>", "", "| Suite | Tests | Failed | Skipped | Time |",
                  "|---|---:|---:|---:|---:|"]
        for name, c in sorted(suites, key=lambda s: (-s[1]["failed"], s[0])):
            lines.append(f"| {name} | {c['tests']} | {c['failed']} | {c['skipped']} | {c['time']:.1f} s |")
        lines += ["", "</details>"]
    out("\n".join(lines) + "\n")


# oxlint -f github: "::warning file=src/a.ts,line=3,...,title=eslint(no-unused-vars)::src/a.ts:3:9: message"
FINDING = re.compile(r"^::(warning|error) [^:]*title=([^:]+)::(.*)$")
TOTALS = re.compile(r"Finished in \S+ on (\d+) files with (\d+) rules")


def lint(title: str, path: str) -> None:
    text = open(path, encoding="utf-8").read() if os.path.exists(path) else ""
    findings = [m.groups() for m in map(FINDING.match, text.splitlines()) if m]
    totals = TOTALS.search(text)
    errors = sum(1 for level, _, _ in findings if level == "error")
    warnings = len(findings) - errors
    icon = "❌" if findings else ("⚠️" if not totals else "✅")
    lines = [f"### {icon} {title}", ""]
    if not totals:
        lines.append(f"No linter output found in `{path}`.")
    else:
        lines += [
            "| Files | Rules | Errors | Warnings |",
            "|---:|---:|---:|---:|",
            f"| {totals.group(1)} | {totals.group(2)} | {errors} | {warnings} |",
        ]
    if findings:
        lines += ["", "| Level | Rule | Where and what |", "|---|---|---|"]
        lines += [f"| {level} | `{rule}` | {message} |" for level, rule, message in findings[:100]]
    out("\n".join(lines) + "\n")


def format_check(title: str, path: str) -> None:
    text = open(path, encoding="utf-8").read() if os.path.exists(path) else ""
    text = re.sub(r"\x1b\[[0-9;]*m", "", text)  # colour codes, if Prettier thinks it writes to a terminal
    files = [m.group(1) for m in re.finditer(r"^\[warn\] (?!Code style issues)(.+)$", text, re.M)]
    ok = "All matched files use Prettier code style" in text
    icon = "✅" if ok else "❌"
    lines = [f"### {icon} {title}", ""]
    if ok:
        lines.append("All files formatted.")
    elif files:
        lines += [f"{len(files)} file(s) not formatted (fix: `cd web && npm run format`):", ""]
        lines += [f"- `{f}`" for f in files[:100]]
        for f in files:
            print(f"::error file=web/{f},title=Prettier::File is not formatted; run npm run format in web/")
    else:
        lines.append(f"No Prettier output found in `{path}`.")
    out("\n".join(lines) + "\n")


def min_line_coverage() -> float | None:
    """The gate's minimum from pom.xml (jacoco.minLineCoverage, e.g. 0.70), so it is written down once."""
    try:
        pom = open("pom.xml", encoding="utf-8").read()
    except OSError:
        return None
    m = re.search(r"<jacoco\.minLineCoverage>\s*([0-9.]+)\s*<", pom)
    return float(m.group(1)) if m else None


def coverage(title: str, patterns: list[str]) -> None:
    """JaCoCo CSV reports (one per Maven module): line and branch coverage against the gate's minimum."""
    rows = []
    for path in sorted({f for p in patterns for f in glob.glob(p, recursive=True)}):
        with open(path, encoding="utf-8") as f:
            data = list(csv.DictReader(f))
        sums = {k: sum(int(r[k]) for r in data) for k in ("LINE_MISSED", "LINE_COVERED", "BRANCH_MISSED", "BRANCH_COVERED")}
        rows.append((data[0]["GROUP"] if data else path, sums))

    def ratio(covered: int, missed: int) -> float | None:
        return covered / (covered + missed) if covered + missed else None

    def pct(value: float | None) -> str:
        return f"{100 * value:.1f} %" if value is not None else "—"

    minimum = min_line_coverage()
    below = [name for name, s in rows
             if minimum is not None and (ratio(s["LINE_COVERED"], s["LINE_MISSED"]) or 0) < minimum]
    icon = "❌" if below else ("⚠️" if not rows else "✅")
    lines = [f"### {icon} {title}", ""]
    if minimum is not None:
        lines += [f"Gate: every module's tests must cover at least **{pct(minimum)}** of its lines "
                  "(`jacoco.minLineCoverage` in `pom.xml`; `mvn verify` fails below it).", ""]
    if not rows:
        lines.append(f"No coverage reports found ({', '.join(patterns)}).")
    else:
        lines += ["| Module | Lines | Branches | Gate |", "|---|---:|---:|:---:|"]
        total = {k: 0 for k in rows[0][1]}
        for name, s in rows:
            gate = "—" if minimum is None else ("❌" if name in below else "✅")
            lines.append(f"| {name} | {pct(ratio(s['LINE_COVERED'], s['LINE_MISSED']))} | "
                         f"{pct(ratio(s['BRANCH_COVERED'], s['BRANCH_MISSED']))} | {gate} |")
            total = {k: total[k] + s[k] for k in total}
        lines.append(f"| **All** | **{pct(ratio(total['LINE_COVERED'], total['LINE_MISSED']))}** | "
                     f"**{pct(ratio(total['BRANCH_COVERED'], total['BRANCH_MISSED']))}** | |")
    for name in below:
        annotate("error", f"{title}: {name}", f"Line coverage is below the minimum of {pct(minimum)}")
    out("\n".join(lines) + "\n")


def trivy(title: str, path: str) -> None:
    """Trivy JSON report: findings per target and severity."""
    if not os.path.exists(path):
        out(f"### ⚠️ {title}\n\nNo Trivy report found in `{path}`.\n")
        return
    with open(path, encoding="utf-8") as f:
        report = json.load(f)
    order = ["CRITICAL", "HIGH", "MEDIUM", "LOW", "UNKNOWN"]
    rows, findings = [], []
    for result in report.get("Results") or []:
        vulns = result.get("Vulnerabilities") or []
        counts = {s: sum(1 for v in vulns if v.get("Severity") == s) for s in order}
        rows.append((result.get("Target", "?"), result.get("Type", ""), counts))
        findings += [(result.get("Target", "?"), v) for v in vulns]
    icon = "❌" if any(v.get("Severity") == "CRITICAL" for _, v in findings) else ("⚠️" if findings else "✅")
    lines = [f"### {icon} {title}", "", f"Scanned: `{report.get('ArtifactName', '?')}`", ""]
    if not rows:
        lines.append("Nothing to scan was found.")
    else:
        lines += ["| Target | Type | " + " | ".join(order) + " |", "|---|---|" + "---:|" * len(order)]
        lines += [f"| {t} | {ty} | " + " | ".join(str(c[s]) for s in order) + " |" for t, ty, c in rows]
    if findings:
        lines += ["", "| Severity | ID | Package | Installed | Fixed in | Target |", "|---|---|---|---|---|---|"]
        findings.sort(key=lambda f: order.index(f[1].get("Severity", "UNKNOWN")))
        for target, v in findings[:100]:
            lines.append(f"| {v.get('Severity')} | {v.get('VulnerabilityID')} | {v.get('PkgName')} | "
                         f"{v.get('InstalledVersion', '')} | {v.get('FixedVersion') or 'no fix yet'} | {target} |")
    out("\n".join(lines) + "\n")


def npm_audit(title: str, path: str) -> None:
    """npm audit --json: vulnerable packages per severity."""
    try:
        with open(path, encoding="utf-8") as f:
            report = json.load(f)
    except (OSError, ValueError):
        out(f"### ⚠️ {title}\n\nNo npm audit report found in `{path}`.\n")
        return
    meta = report.get("metadata", {})
    counts = meta.get("vulnerabilities", {})
    deps = meta.get("dependencies", {})
    order = ["critical", "high", "moderate", "low", "info"]
    icon = "❌" if counts.get("critical", 0) + counts.get("high", 0) else ("⚠️" if counts.get("total") else "✅")
    lines = [f"### {icon} {title}", "", f"Dependencies checked: {deps.get('total', '?')} "
             f"({deps.get('prod', '?')} production, {deps.get('dev', '?')} development)", "",
             "| " + " | ".join(s.capitalize() for s in order) + " |", "|" + "---:|" * len(order),
             "| " + " | ".join(str(counts.get(s, 0)) for s in order) + " |"]
    vulns = report.get("vulnerabilities") or {}
    if vulns:
        lines += ["", "| Package | Severity | Affected versions | Fix available |", "|---|---|---|---|"]
        for name, v in sorted(vulns.items(), key=lambda kv: order.index(kv[1].get("severity", "info"))):
            lines.append(f"| {name} | {v.get('severity')} | {v.get('range', '')} | {'yes' if v.get('fixAvailable') else 'no'} |")
    out("\n".join(lines) + "\n")


COMMANDS = {"junit", "lint", "format", "coverage", "trivy", "npm-audit"}


def main(argv: list[str]) -> None:
    if len(argv) < 3 or argv[0] not in COMMANDS:
        sys.exit(__doc__)
    kind, title, rest = argv[0], argv[1], argv[2:]
    if kind == "junit":
        junit(title, rest)
    elif kind == "lint":
        lint(title, rest[0])
    elif kind == "format":
        format_check(title, rest[0])
    elif kind == "coverage":
        coverage(title, rest)
    elif kind == "npm-audit":
        npm_audit(title, rest[0])
    else:
        trivy(title, rest[0])


if __name__ == "__main__":
    main(sys.argv[1:])
