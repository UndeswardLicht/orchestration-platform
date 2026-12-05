#!/usr/bin/env python3
"""Sends the pipeline result by e-mail through Gmail's SMTP server (cicd/README.md#notifications).

Reads everything from environment variables, which the workflow fills from GitHub Secrets and the run
context; nothing secret is in this file:
  MAIL_USERNAME      Gmail address that sends (GitHub secret)
  MAIL_APP_PASSWORD  16-character Gmail app password of that account, not its normal password (secret)
  MAIL_TO            recipients, comma-separated (secret; defaults to MAIL_USERNAME)
  NEEDS_JSON         ${{ toJSON(needs) }}: result of every pipeline job
  COMMIT_MESSAGE     first line is used
  GITHUB_*           set by GitHub Actions (repository, run id, commit, branch, actor, event)
Without MAIL_USERNAME / MAIL_APP_PASSWORD it prints a notice and exits 0, so forks and repositories
without the secrets still get a green pipeline.
"""

import json
import os
import smtplib
import ssl
import sys
from email.message import EmailMessage

ICONS = {"success": "✅", "failure": "❌", "cancelled": "⏹", "skipped": "⏭"}


def overall(results: dict[str, str]) -> str:
    values = set(results.values())
    if "failure" in values:
        return "failure"
    if "cancelled" in values:
        return "cancelled"
    return "success"


def main() -> None:
    user = os.environ.get("MAIL_USERNAME", "").strip()
    password = os.environ.get("MAIL_APP_PASSWORD", "").replace(" ", "")
    recipients = [r.strip() for r in (os.environ.get("MAIL_TO") or user).split(",") if r.strip()]
    if not user or not password:
        print("::notice title=E-mail notification::Skipped: secrets MAIL_USERNAME and MAIL_APP_PASSWORD are not set")
        return

    needs = json.loads(os.environ.get("NEEDS_JSON") or "{}")
    results = {job: info.get("result", "unknown") for job, info in needs.items()}
    status = overall(results)

    env = os.environ.get
    repo = env("GITHUB_REPOSITORY", "?")
    server = env("GITHUB_SERVER_URL", "https://github.com")
    run_url = f"{server}/{repo}/actions/runs/{env('GITHUB_RUN_ID', '')}"
    sha = env("GITHUB_SHA", "")[:7]
    ref = env("GITHUB_REF_NAME", "?")
    title = (env("COMMIT_MESSAGE") or "").strip().splitlines()[0:1]

    subject = f"[{repo.split('/')[-1]}] {ICONS.get(status, '')} Pipeline {status} on {ref} ({sha})"
    body = [
        f"Pipeline: {env('GITHUB_WORKFLOW', '?')} #{env('GITHUB_RUN_NUMBER', '?')}",
        f"Result:   {status.upper()}",
        f"Branch:   {ref}",
        f"Commit:   {sha} {title[0] if title else ''}".rstrip(),
        f"Trigger:  {env('GITHUB_EVENT_NAME', '?')} by {env('GITHUB_ACTOR', '?')}",
        "",
        "Stages:",
        *[f"  {ICONS.get(r, '•')} {job:<20} {r}" for job, r in results.items()],
        "",
        f"Logs and reports: {run_url}",
    ]

    message = EmailMessage()
    message["Subject"] = subject
    message["From"] = user
    message["To"] = ", ".join(recipients)
    message.set_content("\n".join(body))

    try:
        with smtplib.SMTP_SSL("smtp.gmail.com", 465, context=ssl.create_default_context(), timeout=30) as smtp:
            smtp.login(user, password)
            smtp.send_message(message)
    except (smtplib.SMTPException, OSError) as e:
        # A failed notification must be visible, but must not turn a good pipeline red
        print(f"::warning title=E-mail notification::Could not send: {type(e).__name__}: {e}")
        return
    print(f"E-mail sent to {len(recipients)} recipient(s): {subject}")


if __name__ == "__main__":
    sys.exit(main())
