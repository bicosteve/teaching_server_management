#!/usr/bin/env bash
# One-time server setup for the student login policy (PROV-05): students may only use SFTP,
# confined to the teaching files root. Safe to run again.
#
#   sudo ./setup-student-sftp.sh              # apply and reload sshd
#   sudo ./setup-student-sftp.sh --no-reload  # apply, only check the config (no reload)
#
# Settings (environment): FILES_ROOT (default /srv/teaching-server-management), STUDENT_GROUP (default tsm-students).
set -euo pipefail

FILES_ROOT="${FILES_ROOT:-/srv/teaching-server-management}"
STUDENT_GROUP="${STUDENT_GROUP:-tsm-students}"
DROPIN="${SSHD_DROPIN:-/etc/ssh/sshd_config.d/50-tsm-students.conf}"
KEYS_DIR="${KEYS_DIR:-/etc/ssh/authorized_keys}"
reload=1
[[ "${1:-}" == "--no-reload" ]] && reload=0

[[ $EUID -eq 0 ]] || { echo "Run as root (sudo)." >&2; exit 1; }
command -v sshd >/dev/null || [[ -x /usr/sbin/sshd ]] || { echo "sshd is not installed (apt install openssh-server)." >&2; exit 1; }
SSHD="$(command -v sshd || echo /usr/sbin/sshd)"
[[ "$STUDENT_GROUP" =~ ^[a-z_][a-z0-9_-]{0,31}$ ]] || { echo "Invalid group name: $STUDENT_GROUP" >&2; exit 2; }

# sshd refuses a chroot that is not owned by root or that anyone else can write to
install -d -m 755 -o root -g root "$FILES_ROOT"
install -d -m 755 -o root -g root "$KEYS_DIR"
groupadd -f "$STUDENT_GROUP"

previous=""
[[ -f "$DROPIN" ]] && previous="$(cat "$DROPIN")"
cat > "$DROPIN" <<CONF
# Managed by Teaching Server Management (client/scripts/setup-student-sftp.sh). Do not edit by hand.
# Students can only use SFTP, locked into the files root, with keys installed by an administrator.
Match Group $STUDENT_GROUP
    ChrootDirectory $FILES_ROOT
    ForceCommand internal-sftp
    AuthorizedKeysFile $KEYS_DIR/%u
    PermitTTY no
    AllowTcpForwarding no
    X11Forwarding no
    AllowAgentForwarding no
CONF
chmod 644 "$DROPIN"

# Never leave sshd with a broken config: that would lock everybody out of the server.
if ! "$SSHD" -t; then
    echo "sshd rejected the new configuration, restoring the previous state." >&2
    if [[ -n "$previous" ]]; then printf '%s\n' "$previous" > "$DROPIN"; else rm -f "$DROPIN"; fi
    exit 1
fi

if (( reload )); then
    systemctl reload ssh 2>/dev/null || systemctl reload sshd
    echo "sshd reloaded."
fi
echo "Student SFTP policy installed: group=$STUDENT_GROUP root=$FILES_ROOT config=$DROPIN"
