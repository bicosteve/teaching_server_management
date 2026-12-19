#!/usr/bin/env python3
"""Simulated operations agent — LOCAL DEV ONLY. NOT the real client.

The real client (``main.py``) applies privileged OS changes on the teaching
server: it creates Linux groups, system accounts, folders and firewall rules,
then reports back. This script does **none** of that. It only drives the
server-side approval queue forward for local UI testing:

    poll APPROVED operations  ->  POST success feedback  ->  op becomes COMPLETED

That makes the app-side rows (teams, memberships, course sync, etc.) appear as
if an agent had provisioned them, **without touching any real machine**. Use it
so you don't have to hand-POST feedback while clicking through the UI.

Per operation type it sends the ``provisionedLogins`` the server pre-computed in
``payload.provisioning`` (so IMPORT_TEAMS / IMPORT_STUDENTS actually materialise
their rows). Operation types with no login list just get ``success: true``.

By default it SKIPS destructive/irreversible op types — DELETE_STUDENTS,
ARCHIVE_COURSE, UNARCHIVE_COURSE — because auto-completing those would mutate
test data in surprising ways (deactivating accounts, flipping all enrollments
to COMPLETED). Pass ``--all`` to drain those too.

Usage:
    python3 sim_agent.py --base-url http://localhost:8080
    python3 sim_agent.py --base-url http://localhost:8080 --all --interval 2

Ctrl-C to stop. The stack keeps running.
"""

from __future__ import annotations

import argparse
import sys
import time

import httpx

from api.client import TsmClient

# Op types that have visible, non-destructive side effects (or none) — safe to
# auto-complete during local testing.
DESTRUCTIVE_TYPES = {"DELETE_STUDENTS", "ARCHIVE_COURSE", "UNARCHIVE_COURSE"}


def provisioned_logins_for(op: dict) -> list[str] | None:
    """Extract the logins the server expects this op to report as provisioned.

    The server embeds a ready-made ``payload.provisioning`` block:
      - IMPORT_TEAMS:    provisioning.teams[].members[].login
      - IMPORT_STUDENTS / DELETE_STUDENTS: provisioning.logins (or rows[][5])
    Returns None for op types that take no login list (they ignore it).
    """
    op_type = op.get("type")
    payload = op.get("payload") or {}
    provisioning = payload.get("provisioning") or {}

    if op_type == "IMPORT_TEAMS":
        logins: list[str] = []
        for team in provisioning.get("teams", []) or []:
            for member in team.get("members", []) or []:
                login = member.get("login")
                if login:
                    logins.append(login)
        return logins

    if op_type in ("IMPORT_STUDENTS", "DELETE_STUDENTS"):
        # Prefer an explicit logins list if present; otherwise fall back to the
        # login column (index 5) of each payload row.
        if isinstance(provisioning.get("logins"), list):
            return [str(x) for x in provisioning["logins"]]
        logins = []
        for row in payload.get("rows", []) or []:
            if isinstance(row, list) and len(row) > 5 and row[5]:
                logins.append(str(row[5]))
        return logins

    # Every other type ignores provisionedLogins.
    return None


def drain_once(client: TsmClient, *, include_destructive: bool) -> int:
    """Drain all currently-APPROVED ops. Returns how many were completed."""
    approved = client.list_approved_operations()
    completed = 0
    for op in approved:
        op_id = op.get("id")
        op_type = op.get("type")
        if op_type in DESTRUCTIVE_TYPES and not include_destructive:
            print(f"  · skip {op_type} {op_id} (destructive; pass --all to drain)")
            continue

        logins = provisioned_logins_for(op)
        try:
            result = client.report_execution_feedback(
                op_id,
                success=True,
                execution_result="simulated agent (local dev): no real OS changes applied",
                provisioned_logins=logins,
            )
        except httpx.HTTPStatusError as exc:
            print(f"  ✗ {op_type} {op_id} -> HTTP {exc.response.status_code}: {exc.response.text[:200]}")
            continue

        new_status = result.get("status")
        count = f" ({len(logins)} logins)" if logins else ""
        marker = "✓" if new_status == "COMPLETED" else "→"
        print(f"  {marker} {new_status} {op_type} {op_id}{count}")
        completed += 1
    return completed


def main() -> int:
    parser = argparse.ArgumentParser(
        description="Simulated agent: drain APPROVED operations for local dev (no real OS changes).",
    )
    parser.add_argument("--base-url", default="http://localhost:8080",
                        help="Server base URL (default: http://localhost:8080)")
    parser.add_argument("--username", default="admin", help="Admin username (default: admin)")
    parser.add_argument("--password", default="password", help="Admin password (default: password)")
    parser.add_argument("--interval", type=float, default=3.0,
                        help="Seconds between polls (default: 3)")
    parser.add_argument("--all", action="store_true",
                        help="Also drain destructive ops (DELETE_STUDENTS/ARCHIVE_COURSE/UNARCHIVE_COURSE)")
    parser.add_argument("--once", action="store_true",
                        help="Drain once and exit (don't loop)")
    args = parser.parse_args()

    print(f"[sim-agent] LOCAL DEV ONLY — no real OS changes. base-url={args.base_url}")
    try:
        with TsmClient(args.base_url) as client:
            client.login(args.username, args.password)
            print(f"[sim-agent] logged in as {args.username}; polling every {args.interval}s. Ctrl-C to stop.")
            while True:
                try:
                    n = drain_once(client, include_destructive=args.all)
                    if n:
                        print(f"[sim-agent] completed {n} operation(s).")
                except httpx.HTTPError as exc:
                    print(f"[sim-agent] poll error: {exc}", file=sys.stderr)
                if args.once:
                    break
                time.sleep(args.interval)
    except httpx.HTTPStatusError as exc:
        print(f"[sim-agent] login failed: HTTP {exc.response.status_code} {exc.response.text[:200]}",
              file=sys.stderr)
        return 1
    except KeyboardInterrupt:
        print("\n[sim-agent] stopped.")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
