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
