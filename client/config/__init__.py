"""Client configuration knobs."""

from __future__ import annotations

import re

# API / CLI
DEFAULT_BASE_URL = "http://localhost:8080"
API_TIMEOUT_SECONDS = 10.0
APPROVED_OPERATION_STATUS = "APPROVED"
# Matches server OperationExecutionFeedbackRequest @Size(max = 1000).
EXECUTION_RESULT_MAX_LEN = 1000

# Shared Linux group name constraints.
LINUX_GROUP_NAME_MAX_LEN = 32
LINUX_GROUP_NAME_PATTERN = re.compile(
	rf"^[a-z_][a-z0-9_-]{{0,{LINUX_GROUP_NAME_MAX_LEN - 1}}}$"
)

# Course Linux group naming
COURSE_GROUP_DIGIT_PREFIX = "c-"

# Course / project file tree root on the teaching server.
FILES_ROOT = "/srv/teaching-server-management"

# Subprocess timeouts (seconds).
GROUP_LOOKUP_TIMEOUT = 10
COMMAND_TIMEOUT = 30

# Absolute paths used by LinuxGroupManager.
GROUPADD = "/usr/sbin/groupadd"
GROUPDEL = "/usr/sbin/groupdel"
GROUPMOD = "/usr/sbin/groupmod"
GPASSWD = "/usr/bin/gpasswd"
GETENT = "/usr/bin/getent"
SUDO = "sudo"

# Absolute paths used for student account provisioning.
USERADD = "/usr/sbin/useradd"
USERMOD = "/usr/sbin/usermod"
USERDEL = "/usr/sbin/userdel"

# PROV-05 student login policy: students are SFTP-only. Their accounts have no home and a
# nologin shell, and belong to this group; the sshd "Match Group" block installed by
# client/scripts/setup-student-sftp.sh keys on it. The setup script creates the group.
STUDENT_LOGIN_GROUP = "tsm-students"
STUDENT_SHELL = "/usr/sbin/nologin"
# Where install-student-key.sh keeps each student's public key (root-owned, one file per login).
# Must match KEYS_DIR in client/scripts. DELETE_STUDENTS removes the file so a recreated login
# can never inherit an old key.
STUDENT_KEYS_DIR = "/etc/ssh/authorized_keys"

# Student login validation (Linux username constraints).
STUDENT_LOGIN_PATTERN = re.compile(r"^[a-z_][a-z0-9_-]{0,31}$")

# Slug path segments (exactly the output grammar of slugify): one or more
# lowercase-alphanumeric groups joined by single hyphens, no leading/trailing
# hyphen, empty rejected. Permits a leading digit (e.g. "3d-graphics"), unlike
# STUDENT_LOGIN_PATTERN which must not be reused for slug segments.
SLUG_SEGMENT_PATTERN = re.compile(r"^[a-z0-9]+(?:-[a-z0-9]+)*$")

# F18 — SSH-lockout recovery cron (runs as root; direct-root, NOT sudo).
# faillock reports/resets per-user failed-login tallies under pam_faillock.
FAILLOCK = "/usr/sbin/faillock"
# A student is "locked out" once their failed-login tally reaches this many.
SSH_FAILLOCK_THRESHOLD = 3
# System/service accounts the watcher never reports, even if they lock out.
# The server is the final authority on student-vs-staff (it 400s a non-student),
# but pre-filtering here keeps obvious system accounts off the wire entirely.
SSH_RECOVERY_SKIP_LOGINS = frozenset({"root", "daemon", "bin", "sys", "sync"})

# Absolute paths used by CourseDirectoryManager.
MKDIR = "/bin/mkdir"
MV = "/bin/mv"
RM = "/bin/rm"
RMDIR = "/bin/rmdir"
CHOWN = "/bin/chown"
CHMOD = "/bin/chmod"
TEE = "/usr/bin/tee"
