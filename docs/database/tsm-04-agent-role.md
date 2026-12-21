# TSM-04: allow the SSH recovery agent role

## What changes

The application already uses `UserRole.AGENT` for its narrowly scoped SSH
recovery service account. The old PostgreSQL `users_role_check` allowed only
`ADMIN`, `TEACHER`, `STUDENT`, and `TA`, so real account creation failed with
SQLSTATE `23514`. The new constraint permits those four roles plus `AGENT`.
It still rejects unknown/lowercase roles; `role` remains `NOT NULL`.
Application authorization, credentials, user rows, and account-seeding behavior
are unchanged. This script does not create an agent account or enable its login.

Fresh databases initialized with the updated `server/scripts/init-db.sql` have
the corrected constraint. **Existing databases require an explicit upgrade.**
The official PostgreSQL Docker image runs `/docker-entrypoint-initdb.d` only
when initializing an empty data directory. Neither restarting Compose nor
rerunning `CREATE TABLE IF NOT EXISTS users` updates an existing constraint.
Do not delete/reset a database volume to apply this fix.

## Prerequisites and preflight (PostgreSQL 18)

Schedule an approved maintenance window. Confirm the database identity and
schema, take an appropriate backup, and verify recovery procedures before
running DDL. Test against a restored staging copy first. Use a database role
that owns the target `users` table (or an explicitly authorized maintenance
role); the runtime application must not be granted new DDL privileges.

The upgrade uses an unqualified `users` name, like `init-db.sql`. **Select the
intended schema explicitly** and inspect its constraint. The examples assume
`public`; substitute the actual schema if different. Do not include untrusted
schemas in `search_path`. A missing/renamed `users_role_check` fails the upgrade;
a customized constraint, nullability, or unexpected role data requires a
separately reviewed migration, not blind execution of this one.

From the repository root, using a preconfigured libpq service named
`tsm-maintenance` that identifies the intended host, database, and maintenance
user (use a protected password file or interactive password prompt, not a
password in the command, shell history, or connection URL):

```sh
PGSERVICE=tsm-maintenance PGOPTIONS='-c search_path=public' \
  psql -X -v ON_ERROR_STOP=1 <<'SQL'
SELECT current_database(), current_user, current_schema(),
       current_setting('search_path'), 'users'::regclass::oid;
SELECT n.nspname AS schema_name, c.relname AS table_name,
       x.conname, x.convalidated, pg_get_constraintdef(x.oid)
FROM pg_constraint x
JOIN pg_class c ON c.oid = x.conrelid
JOIN pg_namespace n ON n.oid = c.relnamespace
WHERE x.conrelid = 'users'::regclass AND x.conname = 'users_role_check';
SELECT attnotnull FROM pg_attribute
WHERE attrelid = 'users'::regclass AND attname = 'role' AND NOT attisdropped;
SELECT role, count(*) FROM users GROUP BY role ORDER BY role;
SQL
```

Verify the expected target schema, a validated four-role legacy CHECK (or the
same five-role CHECK if already upgraded), `attnotnull = true`, and no unexpected
roles/nulls. Do not publish database output that reveals sensitive information.
No service, live migration, or deployment is automatically authorized by this
runbook.

## Apply explicitly

Only after the preflight and approval:

```sh
PGSERVICE=tsm-maintenance PGOPTIONS='-c search_path=public' \
  psql -X -v ON_ERROR_STOP=1 \
  -f server/scripts/upgrades/tsm-04-agent-role.sql
```

The file owns `BEGIN`/`COMMIT`; do **not** use `--single-transaction` or wrap it
in another transaction. Do not use a client that ignores SQL errors or commits
individual statements outside the supplied transaction.

The upgrade replaces the named CHECK in one `ALTER TABLE`, inside a transaction.
It does not update/delete user rows, change table ownership, or grant privileges.
It is repeatable with the expected schema, including when `AGENT` users already
exist. Repeating it still acquires a lock and scans the table; it is not a free
startup check. Do not run it automatically at every application startup.

### Locking and failure behavior

- `ALTER TABLE` takes `ACCESS EXCLUSIVE` on `users`, blocking reads and writes
  until commit. Validation scans existing rows; large tables need a measured
  maintenance window. This is **not** an online/zero-downtime migration.
- Transaction-local `lock_timeout = '5s'` bounds each lock acquisition wait;
  `statement_timeout = '60s'` bounds each statement. A large table may need a
  separately reviewed timeout change after staging measurements. The script
  does not change global database settings or terminate other sessions.
- If lock acquisition, validation, or another statement fails, `psql` exits
  nonzero (`ON_ERROR_STOP=1`); disconnect rolls back the transaction, including
  any dropped constraint. In an interactive session, issue `ROLLBACK` and do
  not issue `COMMIT` after an error. Diagnose blockers/drift and schedule a new
  attempt; do not remove checks or kill sessions merely to make it pass.
- If the connection fails around commit, treat the outcome as unknown until
  you inspect the constraint from a new connection. Do not assume failure
  implies the upgrade was not committed.

## Verify and recover

Rerun the preflight with the same explicit schema. Confirm the CHECK lists
exactly `ADMIN`, `TEACHER`, `STUDENT`, `TA`, `AGENT`, `convalidated = true`, and
`attnotnull = true`. Confirm preserved users and expected application behavior
using approved monitoring; do not dump password hashes or create test accounts
in production just to verify this DDL. Existing agent authorization tests still
apply: permitting a stored role does not grant admin access.

Before commit, errors roll back to the original constraint and data. After a
successful commit, prefer leaving the widened CHECK in place if application
code is rolled back: it still accepts all legacy roles. Reinstating the old
four-role CHECK fails when `AGENT` rows exist; deleting/reclassifying service
accounts may break audit/recovery references and is **not** a safe automatic
rollback. Any narrowing migration or backup restore needs its own approved plan
and data/recovery assessment.

## Regression checks (disposable database only)

Use JDK 25 and PostgreSQL 18. Initialize a **disposable** database from
`server/scripts/init-db.sql`; never use the live development or production DB.
Supply `TSM_IT_DATASOURCE_URL`, `TSM_IT_DATASOURCE_USERNAME`, and
`TSM_IT_DATASOURCE_PASSWORD` securely, then run from `server/`:

```sh
./mvnw test
TSM_IT_DISPOSABLE_DB=true ./mvnw -Dtest=AgentRoleSchemaIT,UsersRoleUpgradeIT test
```

The first command runs the default suite (including seed/access-control tests).
The second runs 9 fresh-schema cases and 6 upgrade cases. The upgrade IT creates
and removes a generated private schema per test and checks row preservation,
repeat execution, unknown/null roles, failed validation rollback, lock-timeout
rollback, and rejection of missing expected constraints. It needs schema-creation
permissions on the disposable DB only. `AgentRoleSchemaIT` rolls back inserted
fixtures. Both IT classes skip unless the URL and explicit disposable-database
acknowledgement are supplied.

References: [PostgreSQL 18 ALTER TABLE](https://www.postgresql.org/docs/18/sql-altertable.html),
[official PostgreSQL Docker image initialization](https://hub.docker.com/_/postgres).
