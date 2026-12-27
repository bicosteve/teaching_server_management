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
| Authentication | SSH public key, kept in `/etc/ssh/authorized_keys/<login>` (root-owned) |
| Forwarding / TTY | All disabled |
| Which accounts? | Members of the `tsm-students` group (`STUDENT_LOGIN_GROUP` in `client/config`) |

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
configuration, the previous state is restored, so a mistake cannot lock the administrator out. Run it
again after changing `FILES_ROOT` (`FILES_ROOT=/other/path sudo -E client/scripts/setup-student-sftp.sh`).
It needs to run **before** the first student is provisioned: the client expects the group to exist.

## Giving a student access

1. The student creates a key and sends the **public** part (`.pub`) to the teacher:
   `ssh-keygen -t ed25519`.
2. An administrator installs it:
   `sudo client/scripts/install-student-key.sh <login> student.pub`.
   The script checks the student is provisioned and in the group, accepts only a plain
   `ssh-ed25519`, `ssh-rsa` or `ecdsa` key and drops any options or comment, so a key cannot carry
   a `command=`.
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

## Tested

On a throwaway Ubuntu machine with OpenSSH_9.6p1 Ubuntu-3ubuntu13.20: the setup script (twice, and with a failing `sshd -t`), the
key script (valid key, key with `command=`, user outside the group), a student created with the same
`useradd`/`usermod` flags as the client, and an SFTP session with upload, download, another student's folder
and `/etc/passwd`. Not tested: a real course tree created by the client, `DELETE_STUDENTS`, and other OpenSSH
versions.

## Limits and open decisions

- **Credentials.** SFTP is the transport. Students still need a credential to authenticate: today an SSH
  public key installed by an administrator (`install-student-key.sh`). A Linux password would work the same
  way with SFTP. How credentials reach students (e-mail over SMTP, web-app key upload, or by hand) is a
  separate step, planned last.
- **Shared team folders:** files uploaded over SFTP get mode `0644`. A teammate cannot overwrite them, but
  can delete and re-upload them (`internal-sftp -u 007` does not solve this because a umask can only remove
  permissions).
- **Deleting a student** removes the account but not `/etc/ssh/authorized_keys/<login>`: delete that file by hand.
- Students can list the names of folders they cannot open (the parent folders are readable). Their content is protected.
- Account recovery and the F18 SSH-lockout cron are unrelated to this policy: students never get a shell.
