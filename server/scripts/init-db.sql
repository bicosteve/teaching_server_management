-- Schema for teaching-server-management

CREATE EXTENSION IF NOT EXISTS pgcrypto;

CREATE TABLE IF NOT EXISTS users (
	id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
	first_name TEXT NOT NULL,
	last_name TEXT NOT NULL,
	email TEXT NOT NULL UNIQUE,
	password_hash TEXT NOT NULL,
	role TEXT NOT NULL CHECK (role IN ('ADMIN', 'TEACHER', 'STUDENT', 'TA', 'AGENT')),
	username TEXT NOT NULL UNIQUE,
	status TEXT NOT NULL CHECK (status IN ('ACTIVE', 'INACTIVE', 'PENDING', 'MARKED_FOR_REMOVAL')),
	created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
	admission_number TEXT,
	since_when TEXT
);

CREATE TABLE IF NOT EXISTS courses (
	id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
	teacher_id UUID NOT NULL REFERENCES users (id),
	name TEXT NOT NULL,
	description TEXT,
	academic_year TEXT NOT NULL,
	status TEXT NOT NULL DEFAULT 'PENDING' CHECK (status IN ('PENDING', 'APPROVED', 'REJECTED', 'SYNCED', 'FAILED')),
	archived_at TIMESTAMPTZ,
	UNIQUE (name, academic_year)
);

CREATE TABLE IF NOT EXISTS enrollments (
	id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
	course_id UUID NOT NULL REFERENCES courses (id),
	student_id UUID NOT NULL REFERENCES users (id),
	status VARCHAR NOT NULL DEFAULT 'ACTIVE',
	status_updated_at TIMESTAMPTZ NOT NULL DEFAULT now(),
	UNIQUE (course_id, student_id)
);

CREATE TABLE IF NOT EXISTS course_assistants (
	id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
	course_id UUID NOT NULL REFERENCES courses (id),
	assistant_id UUID NOT NULL REFERENCES users (id),
	UNIQUE (course_id, assistant_id)
);

CREATE TABLE IF NOT EXISTS projects (
	id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
	course_id UUID NOT NULL REFERENCES courses (id),
	name TEXT NOT NULL,
	description TEXT,
	type TEXT NOT NULL,
	deadline TIMESTAMPTZ NOT NULL,
	status TEXT NOT NULL DEFAULT 'PENDING' CHECK (status IN ('PENDING', 'APPROVED', 'REJECTED', 'SYNCED', 'FAILED'))
);

CREATE TABLE IF NOT EXISTS teams (
	id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
	project_id UUID NOT NULL REFERENCES projects (id),
	name TEXT NOT NULL,
	storage_path TEXT NOT NULL,
	UNIQUE (project_id, name)
);

CREATE TABLE IF NOT EXISTS team_members (
	team_id UUID NOT NULL REFERENCES teams (id),
	student_id UUID NOT NULL REFERENCES users (id),
	PRIMARY KEY (team_id, student_id)
);

ALTER TABLE team_members ADD COLUMN IF NOT EXISTS project_id UUID REFERENCES projects (id);
CREATE UNIQUE INDEX IF NOT EXISTS uq_team_members_project_student ON team_members (project_id, student_id);

CREATE TABLE IF NOT EXISTS assignments (
	id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
	course_id UUID NOT NULL REFERENCES courses (id),
	name TEXT NOT NULL,
	description TEXT,
	deadline TIMESTAMPTZ NOT NULL
);

CREATE TABLE IF NOT EXISTS submissions (
	id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
	project_id UUID REFERENCES projects (id),
	assignment_id UUID REFERENCES assignments (id),
	student_id UUID REFERENCES users (id),
	team_id UUID REFERENCES teams (id),
	storage_path TEXT NOT NULL,
	submitted_at TIMESTAMPTZ NOT NULL DEFAULT now(),
	CHECK (
		(project_id IS NOT NULL AND team_id IS NOT NULL
			AND assignment_id IS NULL AND student_id IS NULL)
		OR
		(assignment_id IS NOT NULL AND student_id IS NOT NULL
			AND project_id IS NULL AND team_id IS NULL)
	)
);

CREATE TABLE IF NOT EXISTS server_operations (
	id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
	type TEXT NOT NULL,
	payload JSONB NOT NULL DEFAULT '{}'::jsonb,
	status TEXT NOT NULL CHECK (status IN ('PENDING', 'REJECTED', 'APPROVED', 'FAILED', 'COMPLETED')),
	requested_by UUID NOT NULL REFERENCES users (id),
	approved_by UUID REFERENCES users (id),
	created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
	approved_at TIMESTAMPTZ,
	executed_at TIMESTAMPTZ,
	execution_result TEXT
);

CREATE TABLE IF NOT EXISTS server_operation_courses (
	operation_id UUID PRIMARY KEY REFERENCES server_operations (id) ON DELETE CASCADE,
	course_id UUID NOT NULL REFERENCES courses (id) ON DELETE CASCADE
);

CREATE TABLE IF NOT EXISTS server_operation_projects (
	operation_id UUID PRIMARY KEY REFERENCES server_operations (id) ON DELETE CASCADE,
	project_id UUID NOT NULL REFERENCES projects (id) ON DELETE CASCADE
);

CREATE TABLE IF NOT EXISTS server_operation_teams (
	operation_id UUID PRIMARY KEY REFERENCES server_operations (id) ON DELETE CASCADE,
	team_id UUID NOT NULL REFERENCES teams (id) ON DELETE CASCADE
);

-- F18: a RECOVER_SSH_LOCKOUT operation targets a student (by login in the payload),
-- not a course. This typed link lets the idempotency + 24h cooldown checks find a
-- student's prior recovery operations by an indexed student_id join, not JSON parsing.
CREATE TABLE IF NOT EXISTS server_operation_students (
	operation_id UUID PRIMARY KEY REFERENCES server_operations (id) ON DELETE CASCADE,
	student_id UUID NOT NULL REFERENCES users (id) ON DELETE CASCADE
);

-- F9/F10: one firewall rule set per team (source of truth; the client writes
-- the files, the server only stores/validates the text). last_write_status +
-- updated_at back the write-feedback staleness guard.
CREATE TABLE IF NOT EXISTS firewall_rules (
	id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
	team_id UUID NOT NULL UNIQUE REFERENCES teams (id) ON DELETE CASCADE,
	iptables_rules TEXT,
	hosts_allow TEXT,
	updated_at TIMESTAMPTZ NOT NULL DEFAULT now(),
	last_write_status TEXT NOT NULL
);

CREATE TABLE IF NOT EXISTS audit_logs (
	id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
	user_id UUID NOT NULL REFERENCES users (id),
	action TEXT NOT NULL,
	created_at TIMESTAMPTZ NOT NULL DEFAULT now()
);

CREATE TABLE IF NOT EXISTS email_send_log (
	id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
	operation_id UUID NOT NULL REFERENCES server_operations (id) ON DELETE CASCADE,
	login TEXT NOT NULL,
	email TEXT,
	status TEXT NOT NULL CHECK (status IN ('SENT', 'FAILED')),
	error TEXT,
	sent_at TIMESTAMPTZ NOT NULL DEFAULT now()
);

CREATE TABLE IF NOT EXISTS password_reset_tokens (
	id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
	token TEXT NOT NULL UNIQUE,
	user_id UUID NOT NULL REFERENCES users (id),
	expires_at TIMESTAMPTZ NOT NULL,
	used_at TIMESTAMPTZ,
	created_at TIMESTAMPTZ NOT NULL DEFAULT now()
);

CREATE INDEX IF NOT EXISTS idx_courses_teacher_id ON courses (teacher_id);
CREATE INDEX IF NOT EXISTS idx_enrollments_course_id ON enrollments (course_id);
CREATE INDEX IF NOT EXISTS idx_enrollments_student_id ON enrollments (student_id);
CREATE INDEX IF NOT EXISTS idx_course_assistants_assistant_id ON course_assistants (assistant_id);
CREATE INDEX IF NOT EXISTS idx_projects_course_id ON projects (course_id);
CREATE INDEX IF NOT EXISTS idx_assignments_course_id ON assignments (course_id);
CREATE INDEX IF NOT EXISTS idx_teams_project_id ON teams (project_id);
CREATE INDEX IF NOT EXISTS idx_team_members_student_id ON team_members (student_id);
CREATE INDEX IF NOT EXISTS idx_submissions_project_id ON submissions (project_id);
CREATE INDEX IF NOT EXISTS idx_submissions_assignment_id ON submissions (assignment_id);
CREATE INDEX IF NOT EXISTS idx_submissions_student_id ON submissions (student_id);
CREATE INDEX IF NOT EXISTS idx_submissions_team_id ON submissions (team_id);
CREATE INDEX IF NOT EXISTS idx_server_operations_requested_by ON server_operations (requested_by);
CREATE INDEX IF NOT EXISTS idx_server_operations_approved_by ON server_operations (approved_by);
CREATE INDEX IF NOT EXISTS idx_server_operation_courses_course_id ON server_operation_courses (course_id);
CREATE INDEX IF NOT EXISTS idx_server_operation_projects_project_id ON server_operation_projects (project_id);
CREATE INDEX IF NOT EXISTS idx_server_operation_teams_team_id ON server_operation_teams (team_id);
CREATE INDEX IF NOT EXISTS idx_server_operation_students_student_id ON server_operation_students (student_id);
CREATE INDEX IF NOT EXISTS idx_audit_logs_user_id ON audit_logs (user_id);
CREATE INDEX IF NOT EXISTS idx_email_send_log_operation_id ON email_send_log (operation_id);
CREATE INDEX IF NOT EXISTS idx_password_reset_tokens_user_id ON password_reset_tokens (user_id);
CREATE UNIQUE INDEX IF NOT EXISTS uq_users_admission_number ON users (admission_number) WHERE admission_number IS NOT NULL;
