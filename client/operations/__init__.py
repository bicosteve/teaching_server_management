"""Runs the server operations approved in the web application on this Linux machine.

The entry point is :class:`~operations.dispatcher.OperationDispatcher`. The handlers themselves are in
:mod:`operations.handlers`; :mod:`operations.shell` runs every command through ``sudo`` without a shell.
"""

from operations.dispatcher import OperationDispatcher

__all__ = ["OperationDispatcher"]
