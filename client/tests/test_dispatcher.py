"""Tests for OperationDispatcher routing (F9 adds WRITE_FIREWALL_RULES)."""

from __future__ import annotations

from operations.dispatcher import OperationDispatcher
from operations.handlers.archive import (
    ArchiveCourseHandler,
    UnarchiveCourseHandler,
)
from operations.handlers.firewall import FirewallRulesHandler


def test_routes_write_firewall_rules():
    dispatcher = OperationDispatcher()
    assert isinstance(
        dispatcher.handlers["WRITE_FIREWALL_RULES"], FirewallRulesHandler
    )


def test_routes_archive_course():
    dispatcher = OperationDispatcher()
    assert isinstance(dispatcher.handlers["ARCHIVE_COURSE"], ArchiveCourseHandler)
    assert isinstance(dispatcher.handlers["UNARCHIVE_COURSE"], UnarchiveCourseHandler)


def test_routes_provision_students():
    dispatcher = OperationDispatcher()
    assert "PROVISION_STUDENTS" in dispatcher.handlers
