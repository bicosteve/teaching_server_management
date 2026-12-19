"""F18 — SSH-lockout recovery cron entrypoint (runs AS root, no TUI).

Install this in root's crontab (see the install guide in ``client/README.md``).
On each tick it:

  1. logs in as the AGENT service account (creds from a root-only config file),
  2. reports any locked-out students (watcher), and
  3. drains and applies any APPROVED recoveries (applier).

It is non-interactive: no prompts, no sudo. The config file (``--config``,
default ``/etc/tsm/ssh-recovery.conf``) is a simple ``key=value`` file holding
``base_url``, ``username`` and ``password`` for the agent account; keep it
``chmod 600`` and owned by root.

This cron is OPTIONAL: if it is never installed, F18 simply does nothing and the
rest of the system is unaffected.
"""

from __future__ import annotations

import argparse
import logging
import sys

from api.client import TsmClient
from config import DEFAULT_BASE_URL
from operations.ssh_recovery import (
    detect_locked_students,
    drain_recoveries,
    report_lockouts,
)

log = logging.getLogger("tsm.ssh_recovery.cron")

DEFAULT_CONFIG_PATH = "/etc/tsm/ssh-recovery.conf"


def load_agent_config(path: str) -> dict[str, str]:
    """Parse a root-only ``key=value`` config file (``#`` comments allowed)."""
    config: dict[str, str] = {}
    with open(path, encoding="utf-8") as handle:
        for raw in handle:
            line = raw.strip()
            if not line or line.startswith("#") or "=" not in line:
                continue
            key, _, value = line.partition("=")
            config[key.strip()] = value.strip()
    missing = [k for k in ("username", "password") if not config.get(k)]
    if missing:
        raise ValueError(f"config {path} missing: {', '.join(missing)}")
    return config


def run_once(client: TsmClient) -> None:
    """One tick: report lockouts, then drain recoveries."""
    report_lockouts(client, detect_locked_students())
    drain_recoveries(client)


def main(argv: list[str] | None = None) -> int:
    logging.basicConfig(
        level=logging.INFO,
        format="%(asctime)s %(levelname)s %(name)s %(message)s",
    )
    parser = argparse.ArgumentParser(description="TSM SSH-lockout recovery cron")
    parser.add_argument(
        "--config",
        default=DEFAULT_CONFIG_PATH,
        help="Agent config file (default: %(default)s)",
    )
    args = parser.parse_args(argv)

    try:
        config = load_agent_config(args.config)
    except (OSError, ValueError) as exc:
        log.error("cannot load agent config: %s", exc)
        return 2

    base_url = config.get("base_url", DEFAULT_BASE_URL)
    try:
        with TsmClient(base_url=base_url) as client:
            client.login(config["username"], config["password"])
            run_once(client)
    except Exception as exc:  # noqa: BLE001 — a cron must log and exit non-zero, never traceback-spam
        log.error("ssh-recovery tick failed: %s", exc)
        return 1
    return 0


if __name__ == "__main__":
    sys.exit(main())
