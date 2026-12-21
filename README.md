# Teaching Server Management

A web application for managing a university teaching server. Teachers create
courses, enroll students, define projects, and organise students into teams.
Teams are not just database rows — each team is a **real Linux group with a
project folder** on the teaching server, so creating one goes through an
admin-approval pipeline before it is provisioned by a privileged client agent.

- **Server:** Spring Boot + JSF (Jakarta Faces), PostgreSQL.
- **Client:** a separate Python agent that applies the privileged OS-level
  changes (Linux groups, student accounts, folders, firewall rules) on the
  teaching server itself and reports back. See [`client/README.md`](client/README.md).

---

## Quick start (local dev)

You only need Docker.

```bash
make env     # create .env from the example (once)
make up      # build + start Postgres and the server
make health  # wait until the server answers
# open http://localhost:8080/login
# log in as admin / password  (also: teacher / password, student / password)
```

One command that brings up the stack **and** keeps the approval queue drained
(so approved operations complete without a real agent running):

```bash
make dev     # up + health + simulated draining agent (foreground; Ctrl-C to stop)
```

Day to day: `make logs`, `make down`, `make reset`, `make test`.

---

## What has been done

### 1. Student-led team registration (feature — PR #40)

Previously teams were **teacher-driven only**: a teacher uploaded a
`team_name,admission_number` CSV, which created a pending `IMPORT_TEAMS`
operation an admin approved, after which the agent provisioned the Linux group
and folder. Students had no say in who they worked with.

This feature lets an **enrolled student self-organise a team**:

- A student forms a team by picking teammates from their course roster
  (themselves + up to 4 others; solo teams allowed).
- Forming a team reuses the **existing `IMPORT_TEAMS` approval pipeline** — a
  student-formed team is mechanically identical to a teacher CSV import; only
  the *source* of the rows differs. No new provisioning code, no new Linux-group
  logic, and **no new database table**.
- The team becomes a **real, admin-approved Linux group** — a student team is a
  real `teams` row, not a DB-only placeholder.
- The owner can edit the roster, attach the team to a project, and withdraw from
  a project (which detaches but keeps the team intact).
- Teachers get a **read-only view** of every student team and its members per
  project.

**Rules enforced (app-side, best-effort — see "What I'm struggling with"):**

| Rule | Where enforced |
|---|---|
| Team size ≤ 5 (owner + up to 4) | Service check on register / edit |
| One team per student per course | App check over provisioned rows + pending op payloads |
| One registered team per owner per course | App check (team name = owner's username) |
| Members must be ACTIVE-enrolled | Validated against the course roster |
| Deadline collision (a team can't be on two projects in the same course with the same exact deadline) | Service check on attach |
| Owner-only roster edit / attach / withdraw | Service check |
| Team becomes real only after admin approval | No `teams` row / Linux group until the agent reports success |

**Key architectural decision — no new table.** A team's *pending* state is
derived from the `IMPORT_TEAMS` operation payload (jsonb); its *provisioned*
state lives in the existing `teams` / `team_members` tables. Full rationale and
trade-offs in [`docs/design/student-team-registration.md`](docs/design/student-team-registration.md).

**Lifecycle of a student team:**

```
student picks members
  → server builds an IMPORT_TEAMS payload (team_name = owner's username)
  → PENDING operation (requestedBy = student), linked to the project
  → ADMIN approves                         ← shows as "queued" to the student
  → client agent creates the Linux group + folder, reports provisioned logins
  → executeApproved: creates the real Team + TeamMembership rows  (COMPLETED)
  → teacher sees the team + members on the project
```

Tested with **~50 service/integration unit tests** for the feature; the full
server suite is green (437 tests, excluding the known `contextLoads` flake).

### 2. Developer-convenience tooling (PR #40)

Two local-dev helpers were added so you don't have to hand-drive the two-stage
approval + provisioning flow while testing the UI:

- **`client/sim_agent.py` + `make dev` / `make sim`** — a **simulated** agent
  (clearly *not* the real `main.py`) that polls `APPROVED` operations and POSTs
  the execution feedback a real agent would send, so operations reach
  `COMPLETED` and the app-side rows appear as provisioned — **without any real
  OS changes**. Destructive operation types (`DELETE_STUDENTS`,
  `ARCHIVE_COURSE`, `UNARCHIVE_COURSE`) are skipped unless you pass `--all`.
- **Known password for imported students in the `dev` profile** — when the
  `dev` Spring profile is active, students created by a CSV import get the
  password `password`, so you can log in as them immediately without the
  set-password link flow. **Hard-guarded by the profile**: in prod the behaviour
  is unchanged (unusable secret + set-password token).

---

## What I'm struggling with

These are the areas I find hardest and where the design is weakest, so they are
the most likely sources of confusion or bugs:

### 1. Team creation (the two-stage, async nature)

The single biggest source of confusion is that **creating a team is not
instant** and **admin approval alone does not provision it.** The flow is:

```
PENDING ──admin approves──► APPROVED ("queued") ──agent executes & reports──► COMPLETED (provisioned)
```

- When a student registers a team and an admin approves it, the student sees it
  as **"queued"** — this is **`APPROVED`, waiting for the client agent to
  execute it**, not a bug. The server never touches the teaching server itself;
  the real Linux group is created by the **client agent**, which then reports
  which logins it provisioned.
- Locally there is **no agent running** (it is deliberately not part of
  `docker-compose.yml`), so without `make dev` / the simulated agent, every
  approved operation sits at `APPROVED` forever and the team never materialises.
  This caught me out — "I approved it but nothing happened" was actually the
  system working as designed, just missing the execution tier.
- Because there is **no dedicated table** for pending teams, team state is
  derived from the operation payload (jsonb) before approval and from
  `teams`/`team_members` after. That makes the "do I have a team?" question
  harder to answer and the enforcement rules harder to reason about.

### 2. Assigning a project to a team

- **Attaching a team to a project is itself an approval round-trip.** There is
  no simple "set this team's project" update — attaching (and editing the
  roster, and re-attaching) enqueues a **fresh `IMPORT_TEAMS` operation** that
  must be approved and executed again. So an already-approved team reverts to
  "queued" after an edit, which is surprising.
- The **one-team-per-student-per-course** and **deadline-collision** checks are
  **not database constraints** — they are application-side checks run over the
  union of provisioned `team_members` rows **and** every pending `IMPORT_TEAMS`
  payload for the course. This is **best-effort and not atomic**: two students
  submitting at the same instant can both pass the check and both claim the same
  member. The collision is only resolved **at admin-approval time** by rejecting
  the later operation. I find this race window and the "resolve it later"
  approach the trickiest part to hold in my head and to test.
- A long-pending (never-approved) operation keeps a member "reserved" until it
  is approved or rejected, because the uniqueness set is derived live from
  pending + provisioned state. There is no explicit "release."

---

## What can be improved

In rough priority order:

1. **Make the execution tier visible / self-serve locally.** The "queued but
   nothing happens" trap would disappear if the UI explained that `APPROVED`
   means "waiting for the agent," and if `make up` optionally wired the
   simulated agent by default in dev. `make dev` is a first step; surfacing the
   state in the UI is the real fix.

2. **Add a dedicated `student_team_requests` table.** The "no new table"
   decision keeps the schema small but pushes real cost into the application:
   the uniqueness and one-team-per-course rules become O(pending ops) jsonb
   scans instead of simple SQL, and they **can't be DB constraints**, so the
   double-submit race exists. A small table (owner, course, project, status,
   members) would let a `UNIQUE` constraint enforce one-team-per-student-per-
   course atomically and make the queries plain SQL. This is the single change
   that would most improve correctness.

3. **Make attach / roster-edit not require full re-approval where possible.**
   Because a roster edit enqueues a fresh import, every edit requires an
   approved team to pending. Distinguishing "membership changed (needs the
   agent)" from "project link changed (DB-only)" could let project re-assignment
   avoid a provisioning round-trip.

4. **Explicit conflict release instead of approval-time rejection.** Resolving
   the double-claim race only at approval time means a stale pending op reserves
   a student indefinitely. Expiring or explicitly cancelling stale pending ops
   (or the table in #2) would make team membership predictable.

5. **Batch admin approval.** Every student team — and every roster edit and
   re-attach — creates a separate PENDING operation an admin must approve. For a
   large cohort this is real admin load; batch-approval would help.

6. **Clearer labelling of the two kinds of team in the teacher UI.** Teacher-CSV
   teams and student-formed teams are now both real `teams` rows; the teacher
   view should distinguish them by provenance so they aren't confused.

7. **Notifications.** Students currently poll the "My team" page to see whether
   their team was approved. An email/notification on approval, rejection, or
   roster change would close the loop (explicitly out of scope this iteration).

---

## Documentation

- [`docs/design/student-team-registration.md`](docs/design/student-team-registration.md) — full design, decisions, invariants, and open risks for the team feature.
- [`client/README.md`](client/README.md) — the privileged client agent (and the optional SSH-lockout recovery cron).
- `make help` — all available developer and testing targets.


### Team-import replacement semantics (TSM-01)

Teacher CSV imports and student requests replace memberships **only for teams
named in decoded payload rows** on the target project. Omitted teams remain
unchanged. Within each named team, only known users confirmed in the client's
`provisionedLogins` are rebuilt; a named team with no confirmed members is left
empty. Empty payloads change nothing. All named teams are cleared before
rebuilding so one import can move students between them without violating the
per-project membership constraint. A confirmed student still assigned to an
omitted team is preserved there and reported as a row error, not falsely added.

### Team-aware feedback conflict check (TSM-02)

Successful client feedback permits roster edits and re-imports of existing
teams. On the target project, memberships in any team named in the payload
are allowed because those teams will be replaced together. On other projects
in the same course, a membership is allowed only when its team name matches
that student's destination team name. Any different-team membership still
rejects the whole operation before database memberships are changed. Other
courses are not considered. This rule applies to student requests and teacher
CSV imports; matching names identify the same logical team across projects.

The check considers all decoded payload rows, not just client-confirmed users.
It is not concurrency control: reservation and execution races remain separate
work (TSM-03). Rejection after feedback cannot undo changes already made by the
Linux client. The client still appends group membership rather than revoking
removed members (TSM-05), so database roster removal does not establish Linux
access revocation.

### Database upgrade: SSH recovery agent role (TSM-04)

Fresh initialization now accepts the existing `AGENT` service role. Existing
PostgreSQL volumes need an explicit constraint upgrade; restarting Compose does
not apply it. See the [TSM-04 upgrade runbook](docs/database/tsm-04-agent-role.md)
for preflight, approved execution, locking, verification, and recovery. Do not
reset a database volume to apply this change.

### PostgreSQL integration tests

The PostgreSQL-backed suite is opt-in (not discovered by default Surefire).
Use JDK 25 and a **disposable** PostgreSQL database initialized from
`server/scripts/init-db.sql`. It commits fixtures without cleaning up:

```bash
# Set TSM_IT_DATASOURCE_URL, TSM_IT_DATASOURCE_USERNAME and
# TSM_IT_DATASOURCE_PASSWORD privately for the disposable database only.
cd server
TSM_IT_DISPOSABLE_DB=true ./mvnw -Dtest=StudentTeamProvisioningIT test
```

Without the datasource URL and explicit disposable-database acknowledgement,
this suite is skipped. Check the executed/skipped counts.
