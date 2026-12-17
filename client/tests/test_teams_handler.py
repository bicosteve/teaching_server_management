"""Tests for the IMPORT_TEAMS client handler and team group-name derivation."""

from __future__ import annotations

import pytest

from operations.handlers.groups import team_group_name


def test_team_group_name_derives_within_budget():
    g = team_group_name("Operating Systems", "2025/26", "Alpha Team")
    assert g.startswith("c-")
    assert "alpha" in g
    assert len(g) <= 32
    # validates against the Linux group pattern
    from config import LINUX_GROUP_NAME_PATTERN

    assert LINUX_GROUP_NAME_PATTERN.fullmatch(g)


def test_team_group_name_rejects_empty_team():
    with pytest.raises(ValueError):
        team_group_name("OS", "2025", "")


def test_team_group_name_long_course_keeps_full_team_slug():
    # Pins the core budget guarantee: the course slug truncates, but the
    # team slug survives intact so teams stay distinguishable.
    from config import LINUX_GROUP_NAME_PATTERN

    g = team_group_name(
        "A Very Long Course Name That Exceeds Everything", "2025", "Beta Squad Nine"
    )
    assert g.endswith("-beta-squad-nine")
    assert len(g) <= 32
    assert g.startswith("c-")
    assert LINUX_GROUP_NAME_PATTERN.fullmatch(g)


def test_team_group_name_rejects_unresolvable_overflow():
    # Team slug + prefix alone exceeds the 32-char budget: no course room
    # left, so the overflow is unresolvable and must raise.
    with pytest.raises(ValueError):
        team_group_name(
            "OS", "2025", "Supercalifragilistic Expialidocious Team Alpha"
        )
