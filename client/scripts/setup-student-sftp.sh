#!/usr/bin/env bash
# One-time server setup for the student login policy (PROV-05): students may only use SFTP,
# confined to the teaching files root, with SSH keys. Safe to run again.
#
#   sudo ./setup-student-sftp.sh              # apply and reload sshd
#   sudo ./setup-student-sftp.sh --no-reload  # apply and only check the config (no reload)
#
# Settings (environment). They must match client/config/__init__.py, the client does not read them:
#   FILES_ROOT            default /srv/teaching-server-management
#   STUDENT_LOGIN_GROUP   default tsm-students
#   STUDENT_KEYS_DIR      default /etc/ssh/authorized_keys
#   STUDENT_PASSWORD_AUTH default no. "yes" also lets students log in with a Linux password
#                         (there is no step that sets one yet; keys are the supported way)
set -euo pipefail

usage() { echo "Usage: $0 [--no-reload]" >&2; }

reload=1
case "${1:-}" in
    "") ;;
    --no-reload) reload=0 ;;
    -h|--help) usage; exit 0 ;;
    *) echo "Unknown argument: $1" >&2; usage; exit 2 ;;
esac
[[ $# -le 1 ]] || { usage; exit 2; }

FILES_ROOT="${FILES_ROOT:-/srv/teaching-server-management}"
STUDENT_LOGIN_GROUP="${STUDENT_LOGIN_GROUP:-tsm-students}"
STUDENT_KEYS_DIR="${STUDENT_KEYS_DIR:-/etc/ssh/authorized_keys}"
STUDENT_PASSWORD_AUTH="${STUDENT_PASSWORD_AUTH:-no}"
DROPIN="${SSHD_DROPIN:-/etc/ssh/sshd_config.d/50-tsm-students.conf}"   # SSHD_DROPIN: for tests only

[[ $EUID -eq 0 ]] || { echo "Run as root (sudo)." >&2; exit 1; }
SSHD="$(command -v sshd || true)"
[[ -n "$SSHD" ]] || SSHD=/usr/sbin/sshd
[[ -x "$SSHD" ]] || { echo "sshd is not installed (apt install openssh-server)." >&2; exit 1; }
[[ "$STUDENT_LOGIN_GROUP" =~ ^[a-z_][a-z0-9_-]{0,31}$ ]] || { echo "Invalid group name: $STUDENT_LOGIN_GROUP" >&2; exit 2; }
[[ "$STUDENT_PASSWORD_AUTH" =~ ^(yes|no)$ ]] || { echo "STUDENT_PASSWORD_AUTH must be yes or no." >&2; exit 2; }
[[ "$FILES_ROOT" == /* && "$STUDENT_KEYS_DIR" == /* ]] || { echo "FILES_ROOT and STUDENT_KEYS_DIR must be absolute paths." >&2; exit 2; }

# The client reads these values from its own config; warn when an override would drift from it.
CONFIG_FILE="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)/../config/__init__.py"
warn_if_different() {   # name, value used here
    local theirs
    theirs="$(sed -n "s/^$1 = \"\(.*\)\"\$/\1/p" "$CONFIG_FILE" 2>/dev/null | head -1)"
    if [[ -n "$theirs" && "$theirs" != "$2" ]]; then
        echo "WARNING: $1 is '$2' here but '$theirs' in client/config/__init__.py. Change both together." >&2
    fi
}
warn_if_different FILES_ROOT "$FILES_ROOT"
warn_if_different STUDENT_LOGIN_GROUP "$STUDENT_LOGIN_GROUP"
warn_if_different STUDENT_KEYS_DIR "$STUDENT_KEYS_DIR"

# sshd refuses a chroot that is not owned by root or that anyone else can write to
install -d -m 755 -o root -g root "$FILES_ROOT"
install -d -m 755 -o root -g root "$STUDENT_KEYS_DIR"
groupadd -f "$STUDENT_LOGIN_GROUP"

# Write the new file next to the real one and move it into place in one step. If anything goes
# wrong or the script is interrupted before sshd accepted the result, the trap puts the previous
# state back, so a config that was never validated cannot stay on disk.
dropin_dir="$(dirname "$DROPIN")"
mkdir -p "$dropin_dir"
tmp="$(mktemp "$dropin_dir/.tsm-students.XXXXXX")"
backup=""
committed=0
rollback() {
    if (( ! committed )); then
        if [[ -n "$backup" ]]; then mv -f "$backup" "$DROPIN"; else rm -f "$DROPIN"; fi
    else
        [[ -z "$backup" ]] || rm -f "$backup"
    fi
    rm -f "$tmp"
}
trap rollback EXIT
trap 'exit 130' INT
trap 'exit 143' TERM

if [[ -f "$DROPIN" ]]; then
    backup="$(mktemp "$dropin_dir/.tsm-students.old.XXXXXX")"
    cp -p "$DROPIN" "$backup"
fi

cat > "$tmp" <<CONF
# Managed by Teaching Server Management (client/scripts/setup-student-sftp.sh). Do not edit by hand.
# Students can only use SFTP, locked into the files root, with keys installed by an administrator.
Match Group $STUDENT_LOGIN_GROUP
    ChrootDirectory $FILES_ROOT
    ForceCommand internal-sftp
    AuthorizedKeysFile $STUDENT_KEYS_DIR/%u
    PasswordAuthentication $STUDENT_PASSWORD_AUTH
    KbdInteractiveAuthentication $STUDENT_PASSWORD_AUTH
    PermitTTY no
    PermitTunnel no
    PermitOpen none
    GatewayPorts no
    AllowTcpForwarding no
    AllowStreamLocalForwarding no
    AllowAgentForwarding no
    X11Forwarding no
CONF
chmod 644 "$tmp"
mv -f "$tmp" "$DROPIN"

# Never leave sshd with a broken config: that would lock everybody out of the server.
if ! "$SSHD" -t; then
    echo "sshd rejected the new configuration, restoring the previous state." >&2
    exit 1
fi
committed=1

if (( reload )); then
    systemctl reload ssh 2>/dev/null || systemctl reload sshd
    echo "sshd reloaded."
fi
echo "Student SFTP policy installed: group=$STUDENT_LOGIN_GROUP root=$FILES_ROOT config=$DROPIN"
