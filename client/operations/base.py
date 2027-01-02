"""Base class of every operation handler."""

from abc import ABC, abstractmethod
from typing import Any


class OperationHandler(ABC):
	"""An operation is validated first and only then executed.

	``validate`` rejects a bad payload before anything runs; ``execute`` does the work, using ``sudo`` through
	:mod:`operations.shell`, and returns a result dictionary that is reported back to the server.
	"""

	@abstractmethod
	def validate(self, params: dict[str, Any]) -> None:
		pass

	@abstractmethod
	def execute(self, params: dict[str, Any], *, sudo_password: str) -> dict:
		pass
