"""One handler per operation type.

Courses and their folders, student accounts, teams and team groups, assignment/project folders,
archiving, the firewall file and the read-only submission scan. Every handler validates the payload
first and only then executes it.
"""

from operations.handlers.courses import (
	CreateCourseHandler,
	DeleteCourseHandler,
	UpdateCourseHandler,
)
from operations.handlers.files import CourseDirectoryManager, course_directory_path
from operations.handlers.groups import LinuxGroupManager, course_group_name
from operations.handlers.students import StudentImportHandler

__all__ = [
	"CreateCourseHandler",
	"UpdateCourseHandler",
	"DeleteCourseHandler",
	"CourseDirectoryManager",
	"course_directory_path",
	"LinuxGroupManager",
	"course_group_name",
	"StudentImportHandler",
]
