"""F18 — the cron entrypoint imports cleanly and parses its config file.

Importing the module must have no side effects (no network, no privileged
calls): a cron process imports it every tick. The config loader must reject a
file missing the agent credentials, and accept a well-formed one.
"""

from __future__ import annotations

import pytest

import ssh_recovery_cron


def test_module_exposes_main_and_run_once() -> None:
    assert callable(ssh_recovery_cron.main)
    assert callable(ssh_recovery_cron.run_once)
    assert callable(ssh_recovery_cron.load_agent_config)


def test_load_agent_config_parses_key_values(tmp_path) -> None:
    cfg = tmp_path / "ssh-recovery.conf"
    cfg.write_text(
        "# agent creds\n"
        "base_url = http://localhost:8080\n"
        "username = svc-ssh-recovery\n"
        "password = s3cret\n",
        encoding="utf-8",
    )
    config = ssh_recovery_cron.load_agent_config(str(cfg))
    assert config["username"] == "svc-ssh-recovery"
    assert config["password"] == "s3cret"
    assert config["base_url"] == "http://localhost:8080"


def test_load_agent_config_rejects_missing_credentials(tmp_path) -> None:
    cfg = tmp_path / "ssh-recovery.conf"
    cfg.write_text("base_url = http://localhost:8080\n", encoding="utf-8")
    with pytest.raises(ValueError):
        ssh_recovery_cron.load_agent_config(str(cfg))
