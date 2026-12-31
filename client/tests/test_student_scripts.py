"""Tests for client/scripts/setup-student-sftp.sh and install-student-key.sh.

Argument handling runs everywhere. The tests that really install a drop-in, create a group or
a user need root, so they are skipped otherwise (run them in a throwaway container, for example
``podman run --rm -v "$PWD":/repo:ro,Z ubuntu:24.04 ...``). They use a temp folder for the
drop-in, the key folder and the files root, and a uniquely named group, and clean up after.
"""

from __future__ import annotations

import os
import shutil
import stat
import subprocess
import time
import uuid
from pathlib import Path

import pytest

SCRIPTS = Path(__file__).resolve().parent.parent / "scripts"
SETUP = SCRIPTS / "setup-student-sftp.sh"
KEYS = SCRIPTS / "install-student-key.sh"

is_root = os.geteuid() == 0
needs_root = pytest.mark.skipif(not is_root, reason="needs root (run it in a throwaway container)")
needs_tools = pytest.mark.skipif(
    shutil.which("ssh-keygen") is None or shutil.which("useradd") is None,
    reason="needs ssh-keygen and useradd",
)


def run(script: Path, *args: str, env: dict[str, str] | None = None, path_prefix: Path | None = None):
    full_env = {**os.environ, **(env or {})}
    if path_prefix is not None:
        full_env["PATH"] = f"{path_prefix}:{full_env['PATH']}"
    return subprocess.run(["bash", str(script), *args], capture_output=True, text=True, env=full_env, timeout=60)


def fake_sshd(directory: Path, body: str) -> Path:
    directory.mkdir(exist_ok=True)
    sshd = directory / "sshd"
    sshd.write_text(f"#!/bin/sh\n{body}\n")
    sshd.chmod(sshd.stat().st_mode | stat.S_IEXEC)
    return directory


# --- argument handling (no root needed: it is checked before anything is touched) -----------


def test_setup_rejects_unknown_and_extra_arguments() -> None:
    assert run(SETUP, "--bogus").returncode == 2
    assert run(SETUP, "--no-reload", "extra").returncode == 2


def test_setup_help_does_not_apply_anything(tmp_path: Path) -> None:
    dropin = tmp_path / "50-tsm-students.conf"
    result = run(SETUP, "--help", env={"SSHD_DROPIN": str(dropin)})

    assert result.returncode == 0
    assert "Usage" in result.stderr
    assert not dropin.exists()


def test_key_script_checks_its_arguments() -> None:
    assert run(KEYS).returncode == 2
    assert run(KEYS, "ann").returncode == 2
    assert run(KEYS, "Bad;Login", "/nonexistent").returncode == 2


# --- real installs (root only) -------------------------------------------------------------


@pytest.fixture
def server(tmp_path: Path):
    """A throwaway sshd drop-in, key folder, files root and group, so nothing real is touched."""
    group = f"tsmtest-{uuid.uuid4().hex[:8]}"
    env = {
        "SSHD_DROPIN": str(tmp_path / "sshd_config.d" / "50-tsm-students.conf"),
        "STUDENT_KEYS_DIR": str(tmp_path / "keys"),
        "FILES_ROOT": str(tmp_path / "files"),
        "STUDENT_LOGIN_GROUP": group,
    }
    yield {"env": env, "group": group, "dropin": Path(env["SSHD_DROPIN"]), "tmp": tmp_path}
    subprocess.run(["groupdel", group], capture_output=True)


@needs_root
def test_setup_writes_the_policy_and_is_idempotent(server) -> None:
    bin_dir = fake_sshd(server["tmp"] / "bin", "exit 0")

    first = run(SETUP, "--no-reload", env=server["env"], path_prefix=bin_dir)
    second = run(SETUP, "--no-reload", env=server["env"], path_prefix=bin_dir)

    assert first.returncode == 0 and second.returncode == 0, first.stderr + second.stderr
    config = server["dropin"].read_text()
    assert f"Match Group {server['group']}" in config
    for line in (
        "ForceCommand internal-sftp",
        f"ChrootDirectory {server['env']['FILES_ROOT']}",
        "PasswordAuthentication no",
        "AllowStreamLocalForwarding no",
        "PermitOpen none",
        "PermitTTY no",
    ):
        assert line in config
    assert subprocess.run(["getent", "group", server["group"]], capture_output=True).returncode == 0
    assert [p.name for p in server["dropin"].parent.iterdir()] == [server["dropin"].name]  # no temp files


@needs_root
def test_setup_can_allow_password_login_explicitly(server) -> None:
    bin_dir = fake_sshd(server["tmp"] / "bin", "exit 0")

    result = run(SETUP, "--no-reload", env={**server["env"], "STUDENT_PASSWORD_AUTH": "yes"}, path_prefix=bin_dir)

    assert result.returncode == 0
    assert "PasswordAuthentication yes" in server["dropin"].read_text()
    assert run(SETUP, "--no-reload", env={**server["env"], "STUDENT_PASSWORD_AUTH": "maybe"}, path_prefix=bin_dir).returncode == 2


@needs_root
def test_setup_restores_the_previous_config_when_sshd_rejects_the_new_one(server) -> None:
    good = fake_sshd(server["tmp"] / "good", "exit 0")
    broken = fake_sshd(server["tmp"] / "broken", 'echo "sshd: simulated error" >&2; exit 1')
    assert run(SETUP, "--no-reload", env=server["env"], path_prefix=good).returncode == 0
    before = server["dropin"].read_text()

    result = run(SETUP, "--no-reload", env={**server["env"], "STUDENT_PASSWORD_AUTH": "yes"}, path_prefix=broken)

    assert result.returncode != 0
    assert server["dropin"].read_text() == before
    assert [p.name for p in server["dropin"].parent.iterdir()] == [server["dropin"].name]


@needs_root
def test_a_failed_first_install_leaves_no_config_behind(server) -> None:
    broken = fake_sshd(server["tmp"] / "broken", "exit 1")

    result = run(SETUP, "--no-reload", env=server["env"], path_prefix=broken)

    assert result.returncode != 0
    assert not server["dropin"].exists()


@needs_root
def test_an_interrupted_setup_does_not_leave_an_unvalidated_config(server) -> None:
    good = fake_sshd(server["tmp"] / "good", "exit 0")
    slow = fake_sshd(server["tmp"] / "slow", "sleep 10")
    assert run(SETUP, "--no-reload", env=server["env"], path_prefix=good).returncode == 0
    before = server["dropin"].read_text()

    env = {**os.environ, **server["env"], "STUDENT_PASSWORD_AUTH": "yes", "PATH": f"{slow}:{os.environ['PATH']}"}
    proc = subprocess.Popen(["bash", str(SETUP), "--no-reload"], env=env, stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
    time.sleep(1.5)  # it is now inside "sshd -t", with the new file already in place
    assert server["dropin"].read_text() != before
    proc.terminate()
    proc.wait(timeout=10)

    assert server["dropin"].read_text() == before
    assert [p.name for p in server["dropin"].parent.iterdir()] == [server["dropin"].name]


@pytest.fixture
def student(server):
    login = f"stu{uuid.uuid4().hex[:6]}"
    subprocess.run(["groupadd", "-f", server["group"]], check=True)
    subprocess.run(["useradd", "-M", "-U", "-s", "/usr/sbin/nologin", "-G", server["group"], login], check=True)
    yield login
    subprocess.run(["userdel", login], capture_output=True)
    subprocess.run(["groupdel", login], capture_output=True)


def keygen(path: Path, *args: str) -> Path:
    subprocess.run(["ssh-keygen", "-q", "-N", "", "-f", str(path), *args], check=True)
    return path.with_suffix(".pub")


@needs_root
@needs_tools
def test_key_script_accepts_good_keys_and_rejects_bad_ones(server, student) -> None:
    keys_dir = Path(server["env"]["STUDENT_KEYS_DIR"])
    ed = keygen(server["tmp"] / "ed", "-t", "ed25519")
    rsa_big = keygen(server["tmp"] / "rsa4096", "-t", "rsa", "-b", "4096")
    rsa_small = keygen(server["tmp"] / "rsa2048", "-t", "rsa", "-b", "2048")
    evil = server["tmp"] / "evil.pub"
    evil.write_text('command="touch /tmp/pwned" ssh-ed25519 AAAAC3Nza evil\n')

    assert run(KEYS, student, str(ed), env=server["env"]).returncode == 0
    installed = keys_dir / student
    assert installed.read_text().split()[0] == "ssh-ed25519" and len(installed.read_text().split()) == 2  # no comment
    assert (installed.stat().st_uid, stat.S_IMODE(installed.stat().st_mode)) == (0, 0o644)
    assert run(KEYS, student, str(rsa_big), env=server["env"]).returncode == 0
    assert run(KEYS, student, str(rsa_small), env=server["env"]).returncode == 1  # too short
    assert run(KEYS, student, str(evil), env=server["env"]).returncode == 1  # options are not accepted
    assert not Path("/tmp/pwned").exists()


@needs_root
@needs_tools
def test_key_script_refuses_users_outside_the_student_group(server) -> None:
    outsider = f"out{uuid.uuid4().hex[:6]}"
    subprocess.run(["useradd", "-M", "-s", "/bin/false", outsider], check=True)
    try:
        key = keygen(server["tmp"] / "ed", "-t", "ed25519")
        assert run(KEYS, outsider, str(key), env=server["env"]).returncode == 1
    finally:
        subprocess.run(["userdel", outsider], capture_output=True)
        subprocess.run(["groupdel", outsider], capture_output=True)
