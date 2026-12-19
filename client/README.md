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
