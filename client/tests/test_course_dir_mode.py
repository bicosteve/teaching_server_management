"""The course folder is traversable by its group but not writable; team folders stay group-writable."""

from pathlib import Path
from unittest.mock import patch

from config import CHMOD, CHOWN
from operations.handlers.files import FILE_PERMISSION, CourseDirectoryManager


def test_course_directory_is_not_writable_by_the_course_group() -> None:
    with patch("operations.handlers.files.run_sudo") as sudo:
        CourseDirectoryManager._secure(Path("/srv/x/2026-2027/demo"), "c-demo-2026-2027", "pw")

    commands = [call.args[0] for call in sudo.call_args_list]
    assert commands == [
        [CHOWN, "root:c-demo-2026-2027", "/srv/x/2026-2027/demo"],
        [CHMOD, "2750", "/srv/x/2026-2027/demo"],
    ]


def test_team_folders_keep_group_write() -> None:
    assert FILE_PERMISSION["COURSE_GROUP_ONLY"] == "2770"
    assert FILE_PERMISSION["COURSE_DIR"] == "2750"


# --- PROVISION_FOLDERS also secures the course folder ---------------------------------------

import pytest  # noqa: E402
from unittest.mock import Mock  # noqa: E402

from operations.handlers.files import course_directory_path  # noqa: E402
from operations.handlers.groups import course_group_name  # noqa: E402
from operations.handlers.provisioning import ProvisionFoldersHandler  # noqa: E402
from operations.shell import ShellCommandError  # noqa: E402


def _assignment_params(logins: list[str]) -> dict:
    return {
        "provisioning": {
            "course_name": "PA1",
            "academic_year": "2026/2027",
            "assignments": [{"name": "Lab 1", "logins": logins}],
            "projects": [],
        }
    }


def test_provisioning_secures_the_course_folder_after_creating_children() -> None:
    course_dir = str(course_directory_path("PA1", "2026/2027"))
    group = course_group_name("PA1", "2026/2027")
    with (
        patch("operations.handlers.provisioning.run_command", return_value=Mock(returncode=0)),
        patch("operations.handlers.provisioning.run_sudo") as sudo,
    ):
        result = ProvisionFoldersHandler().execute(_assignment_params(["ann"]), sudo_password="pw")

    commands = [call.args[0] for call in sudo.call_args_list]
    assert result["success"] is True
    # an older 2770 course folder (or one that mkdir -p just created) ends up root:<group> 2750
    assert commands[-2:] == [[CHOWN, f"root:{group}", course_dir], [CHMOD, "2750", course_dir]]


def test_provisioning_leaves_the_course_folder_alone_when_nothing_was_created() -> None:
    with (
        patch("operations.handlers.provisioning.run_command", return_value=Mock(returncode=2)),
        patch("operations.handlers.provisioning.run_sudo") as sudo,
    ):
        result = ProvisionFoldersHandler().execute(_assignment_params(["ghost"]), sudo_password="pw")

    assert result["provisioned_logins"] == []
    sudo.assert_not_called()


def test_failure_to_secure_the_course_folder_fails_the_operation() -> None:
    course_dir = str(course_directory_path("PA1", "2026/2027"))

    def fake_sudo(command, password):
        if command[0] == CHOWN and command[-1] == course_dir:
            raise ShellCommandError(command, 1, stderr="chown: invalid group")

    with (
        patch("operations.handlers.provisioning.run_command", return_value=Mock(returncode=0)),
        patch("operations.handlers.provisioning.run_sudo", side_effect=fake_sudo),
    ):
        result = ProvisionFoldersHandler().execute(_assignment_params(["ann"]), sudo_password="pw")

    assert result["success"] is False
    assert result["provisioned_logins"] == ["ann"]  # the student folder itself was created
    assert [e["course"] for e in result["errors"]] == ["PA1"]
    assert "course folder" in result["errors"][0]["error"]
