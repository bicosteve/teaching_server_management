# Student login policy (PROV-05)

Students can only use **SFTP**, locked into the teaching files root. They get no shell, no home
directory and no way to open a port forward. This page is what the administrator needs to set it up
and what is still open.

## What the policy is

| Question | Decision |
|---|---|
| How do students deliver files? | SFTP only (`internal-sftp`) |
| Shell | None: the account shell is `/usr/sbin/nologin` and sshd forces `internal-sftp` |
| Home directory | None (`useradd -M`) |
| Where can they go? | Only inside `FILES_ROOT` (`/srv/teaching-server-management`) through `ChrootDirectory` |
| Authentication | SSH public key only, kept in `/etc/ssh/authorized_keys/<login>` (root-owned). Password login is off for these accounts (`PasswordAuthentication no`); they have no Linux password anyway |
| Forwarding / TTY | All disabled |
| Which accounts? | Members of the `tsm-students` group (`STUDENT_LOGIN_GROUP` in `client/config`) |
| Privileges | None added. SFTP runs as the student's own user, so ordinary Linux permissions decide what they can read and write. The group only selects *which* accounts get the SFTP-only rules (it is what lets a `nologin` account use SFTP at all) |

The client already creates accounts this way (`students.py`): `useradd -M -U -s /usr/sbin/nologin <login>`
and then `usermod -aG <course-group>,tsm-students <login>`. `-U` guarantees the private group
`<login>:<login>` that the folder provisioning assumes when it runs `chown <login>:<login>`.
Existing accounts get the new group on the next provisioning run.

## Server setup (once, as root)

```bash
sudo client/scripts/setup-student-sftp.sh
```

It creates the group, makes sure the files root is owned by root (sshd refuses a chroot that is not),
writes `/etc/ssh/sshd_config.d/50-tsm-students.conf`, checks it with `sshd -t` and reloads sshd. If sshd rejects the
configuration, or if the run is interrupted before sshd accepted it, the previous state is restored, so a mistake cannot lock
the administrator out. It needs to run **before** the first student is provisioned: the client checks that the group exists
and stops before creating any account if it does not.

The scripts and `client/config/__init__.py` must agree on three values. The client never reads environment variables, so
overriding one for the scripts only is a mistake and the setup script prints a warning when it sees a difference:

| Script setting (environment) | `client/config/__init__.py` | Default |
|---|---|---|
| `FILES_ROOT` | `FILES_ROOT` | `/srv/teaching-server-management` |
| `STUDENT_LOGIN_GROUP` | `STUDENT_LOGIN_GROUP` | `tsm-students` |
| `STUDENT_KEYS_DIR` | `STUDENT_KEYS_DIR` | `/etc/ssh/authorized_keys` |

To change one, edit the client config and run the setup script with the same value (`sudo -E`).
`STUDENT_PASSWORD_AUTH=yes` also allows password login for students, but nothing sets a Linux password yet.

The drop-in only holds a `Match Group` block, which ends with the file, so settings that come later in the main
`sshd_config` (`UsePAM`, `Subsystem`) stay global. Do not close it with `Match all`.

**Prerequisite: the course folder must be `2750`.** Students are in the course group and walk through the course folder to
reach their own. With the old `2770` they could also create and delete entries there over SFTP. New courses get `2750`; for
existing ones run `client/scripts/tighten-course-dirs.sh` (see `student-provisioning.md`).

## Giving a student access

1. The student creates a key and sends the **public** part (`.pub`) to the teacher:
   `ssh-keygen -t ed25519`.
2. An administrator installs it:
   `sudo client/scripts/install-student-key.sh <login> student.pub`.
   The script checks the student is provisioned and in the group, accepts only a plain
   `ssh-ed25519`, `ssh-rsa` (at least 3072 bits) or `ecdsa` key and drops any options or comment, so a key
   cannot carry a `command=`.
3. The student connects: `sftp -i ~/.ssh/id_ed25519 <login>@<server>`. Paths start at the files root,
   for example `/<year>/<course>/...`.

## Checks after setup

```bash
sudo sshd -T -C user=<login>,addr=127.0.0.1,host=localhost,laddr=127.0.0.1,lport=22 | grep -E 'chrootdirectory|forcecommand'
ssh -i key <login>@server id          # -> "This service allows sftp connections only."
sftp -i key <login>@server            # ls, put and get inside the own folder work
```

Expected: a student can read and write only where Linux permissions allow it (own `0700` folder, team
`2770` folders of the teams they belong to), gets `Permission denied` in other students' folders and cannot see
anything outside the files root (`/etc/passwd` does not exist for them).

## Archived and deleted students

- **Archiving** a course locks the accounts and also sets their **expiry date** (`usermod --expiredate 1`). The expiry is what
  matters: students have no password hash, so `usermod --lock` changes nothing for them and, on its own, does **not** stop a
  student from using SFTP with a key (checked). Sshd asks PAM whether the account is valid and PAM refuses an expired one
  (`Access denied for user ... by PAM account configuration`). **This relies on `UsePAM yes`**, which is the default on Ubuntu
  and Debian. Unarchiving clears the expiry.
- **Deleting** a student removes the account and `/etc/ssh/authorized_keys/<login>`, also when the account was already gone, so a
  new student who gets the same login can never inherit an old key. If the key file cannot be removed, the login is reported as
  failed and offered again.

## Tested

On Ubuntu 24.04 (OpenSSH_9.6p1 Ubuntu-3ubuntu13.20, `UsePAM yes`), in a throwaway container:

- `client/scripts/e2e-student-sftp.sh` runs the real client handlers (create course, provision students, provision folders,
  archive, unarchive, delete) and then checks over SFTP what a student can and cannot do, including the archive and the key
  removal. Run it with `podman run --rm -it -v "$PWD":/repo:ro,Z docker.io/library/ubuntu:24.04 bash /repo/client/scripts/e2e-student-sftp.sh`.
- `client/tests/test_student_scripts.py` tests both scripts (arguments, the written policy, idempotence, rollback after an
  sshd error and after an interruption, key validation). Most of it needs root and is skipped otherwise.

Not tested: team folders (`2770`) over SFTP, other OpenSSH versions, other distributions. **SELinux** systems (Fedora, RHEL
and relatives) were not tried: `ChrootDirectory` with `internal-sftp` may need extra SELinux settings there. With `UsePAM no`
the account expiry used for archiving is not enforced.

## Limits and open decisions

- **Credentials.** SFTP is the transport. Students still need a credential to authenticate: today an SSH
  public key installed by an administrator (`install-student-key.sh`). A Linux password would work the same
  way with SFTP. How credentials reach students (e-mail over SMTP, web-app key upload, or by hand) is a
  separate step, planned last.
- **Shared team folders:** files uploaded over SFTP get mode `0644`. A teammate cannot overwrite them, but
  can delete and re-upload them (`internal-sftp -u 007` does not solve this because a umask can only remove
  permissions).
- Students can list the names of folders they cannot open (the parent folders are readable). Their content is protected.
- Account recovery and the F18 SSH-lockout cron are unrelated to this policy: students never get a shell.
