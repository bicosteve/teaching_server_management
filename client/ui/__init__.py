"""Terminal user interface of the client: lists the approved operations, asks for confirmation and
the ``sudo`` password, runs them and shows a result per operation."""

from ui.app import run_ui

__all__ = ["run_ui"]
