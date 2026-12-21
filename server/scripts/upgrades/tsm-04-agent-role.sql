-- TSM-04: widen the existing users role constraint to match UserRole.
-- Opt-in only. Select and verify the target database/schema before executing.
-- See docs/database/tsm-04-agent-role.md. Run with psql -X -v ON_ERROR_STOP=1.
-- Do not wrap in another transaction: this file owns BEGIN/COMMIT.
BEGIN;
SET LOCAL lock_timeout = '5s';
SET LOCAL statement_timeout = '60s';

-- Fail on a missing/renamed constraint rather than silently ignoring drift.
-- The validated replacement scans users under ACCESS EXCLUSIVE until COMMIT.
ALTER TABLE users
    DROP CONSTRAINT users_role_check,
    ADD CONSTRAINT users_role_check
        CHECK (role IN ('ADMIN', 'TEACHER', 'STUDENT', 'TA', 'AGENT'));

COMMIT;
