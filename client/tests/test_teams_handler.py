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
