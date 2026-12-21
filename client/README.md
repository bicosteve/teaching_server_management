# TSM Server Operations Client

The client runs the privileged, OS-level half of Teaching Server Management on
the teaching server itself: it polls the API for approved operations, applies
them (Linux groups, student accounts, folders, firewall rules, submission
scans), and reports the result back.

* Interactive operator client: `python3 main.py --base-url http://SERVER:8080`
* Optional SSH-lockout recovery cron: `ssh_recovery_cron.py` (see below)

## F18 — optional SSH-lockout recovery cron (root)

After three failed SSH logins, `pam_faillock` locks a student out. This optional
cron detects those lockouts, asks the server to recover them, and — once the
server approves — unlocks the account and triggers a one-time set-password email
to the student. The student is **never** handed a usable password, only a link
they must act on, and the teacher sees every recovery in the F15 audit log.

**This cron is optional.** If you never install it, F18 does nothing and the
rest of the system is unaffected. To stop it later, just remove the crontab line.

### How it works (two halves, each a direct-root action — no sudo)

1. **Watcher** — reads `faillock`, finds students at/above the lockout threshold,
   and reports each to `POST /api/agent/ssh-lockouts`. The server validates the
   login, confirms it is a student, and (subject to idempotency + a 24h cooldown)
   creates an auto-approved recovery operation.
2. **Applier** — pulls approved recoveries from `GET /api/agent/recoveries`,
   unlocks each account with `faillock --user <login> --reset`, and posts the
   result to `POST /api/agent/recoveries/{id}/feedback`. On success the server
   issues the set-password token, emails the student the link, and audits it.

The cron authenticates as a dedicated **AGENT** service account. That role can
reach **only** `/api/agent/**` — never the broad `/api/admin/**` surface — so a
leaked cron token cannot drive the whole admin API.

### 1. Set the agent password on the server

Set `app.ssh-recovery.agent-password` (env `APP_SSH_RECOVERY_AGENT_PASSWORD`) to
a strong secret. The server seeds the `svc-ssh-recovery` AGENT user on startup.
If you leave the password blank, the server generates a random one and logs a
warning — the cron will not be able to log in until you set a known value.

Optional server knobs (safe defaults shown):

```
app.ssh-recovery.agent-username=svc-ssh-recovery
app.ssh-recovery.cooldown=PT24H     # ISO-8601 duration; caps repeat emails
```

### 2. Create the root-only agent config file

```
sudo install -d -m 700 /etc/tsm
sudo tee /etc/tsm/ssh-recovery.conf >/dev/null <<'CONF'
base_url = http://localhost:8080
username = svc-ssh-recovery
password = THE-SAME-SECRET-AS-THE-SERVER
CONF
sudo chmod 600 /etc/tsm/ssh-recovery.conf
sudo chown root:root /etc/tsm/ssh-recovery.conf
```

The `password` must match `app.ssh-recovery.agent-password` on the server.

> **Use loopback or TLS only.** The agent logs in with this password over
> `base_url`. Point it at `http://localhost:...` (same host as the server) or an
> `https://` URL. Never send the agent password to a non-loopback host over plain
> `http://` — it would travel in cleartext.

### 3. Add the crontab line (as root)

The cron runs **as root** — it unlocks accounts directly and must not prompt:

```
sudo crontab -e
```

```
*/2 * * * * /usr/bin/python3 /opt/tsm-client/ssh_recovery_cron.py --config /etc/tsm/ssh-recovery.conf
```

Adjust the interval and paths to your deployment. Each tick logs to stderr
(captured by cron/syslog); it exits non-zero on a failed login or unreachable
server, and never prints the agent password.

### Disabling

Remove the crontab line. Nothing else needs to change; existing data and other
operations are untouched.

## TSM-05 — team roster reconciliation (local Linux groups)

`IMPORT_TEAMS` now reconciles **only the named teams**: stale supplementary
members are removed with `gpasswd -d`, desired members are added with
`usermod -aG`, and a fresh lookup must prove the exact desired roster. An empty
roster clears that group's supplementary membership. Omitted team groups,
course/staff groups, accounts and primary groups are not modified.

### Prerequisites and rollout

- Stop old operations clients before rollout. Deploy the updated backend first,
  then the updated interactive client. An old client remains append-only; do
  not resume it. This code change does not deploy either component.
- The updated client requires `provisioning.group_scope` version 1 with a complete
  ownership check and exclusive, matching attestations for every target. It
  refuses older backends or incomplete/malformed attestations before mutations.
- Verify configured command paths on the teaching server, especially
  `/usr/bin/gpasswd`, and support for `getent -s files`. These operations support
  **dedicated local groups** in `/etc/group` and `/etc/gshadow`, not LDAP/NIS group
  administration. Do not use team groups as primary groups or alias their GIDs.
- Before execution, the operator must verify that each derived group is a
  dedicated TSM team group, not an unmanaged resource or an orphaned/renamed
  group's reused label. The backend cannot prove external host ownership.
- Use **one operations operator**, refetch the approved operation immediately
  before running it, and do not change course/team names, rosters, approvals or
  host group/account configuration during execution. Attestations are a poll-time
  snapshot, **not a distributed lease or concurrency guarantee**.

The backend checks current teams, all courses (including archived years), and
queued/failed/completed import claims against the legacy namespace. Team group
names still omit project and year. Normalization, truncation, course-group
names and cross-project/year aliases can therefore collide. A collision or an
unresolvable inventory claim blocks the entire batch **before group creation,
addition or removal**. Historical claims are intentionally conservative: a
failed OS action can outlive a database rollback. Only target attestations are
returned; other courses' names, IDs and rosters are not disclosed.

Resolve a collision through operator review and a separately approved naming /
resource migration; do not delete historical operations or rename/delete host
groups just to bypass the check. No automatic namespace migration is included.
Primary-group use, aliased GIDs, split/duplicate group entries, malformed local
records, lookup errors and timeouts also fail closed.

### Failure and recovery

Every target is preflighted before the first mutation. Each reconciled target is
reread and verified. Any failed addition, revocation or verification makes the
**whole batch report failure**, even if independent teams were reconciled for
diagnostics. The normal UI posts `success=false`, so the backend marks the
operation FAILED and does not replace its database rosters. Confirmed logins in
a failed result are diagnostic, not permission for a partial database import.

Linux commands and database feedback are **not one transaction**. Earlier OS
changes remain after a later failure, a lost feedback response, or a backend
conflict. A sudo authentication failure remains local-only and can also leave
partial changes. Stop, inspect local memberships and database rosters, and
explicitly reconcile the intended state. Submit a fresh import for retry after
the operator has resolved the cause; failed operations are not automatically
requeued. Do not automatically restore removed members: that could regrant
access that was deliberately revoked. Rolling back the client does not restore
membership, and resuming an older client would reintroduce this defect.

### What revocation does not guarantee

These changes update the **local account databases for new sessions**. Existing
processes can retain supplementary groups, open file descriptors, ownership,
ACLs or other independent access. No sessions are killed, accounts disabled,
primary groups changed or existing files deleted. If immediate revocation is
required, an operator must separately assess active sessions and other access
paths under an approved procedure. This feature is not an immediate-access
revocation guarantee.

### Tests (no privileged account commands)

From the repository root, using an isolated Python environment:

```sh
python -m pytest -q
```

The account/group subprocess boundary is mocked. Shared naming vectors in
`server/src/test/resources/linux-group-names.json` pin Java/Python compatibility.
The server's `TeamGroupScopeTest`, `LinuxGroupNamesTest` and existing
`TeamProvisioningViewTest` cover collision checks and target-only serialization;
`ServerOperationFeedbackTest` covers failed team feedback preventing DB imports.
Run server tests with the project's required JDK 25. Database integration tests
require the documented explicit disposable-database guard; never target a live
or shared database.
