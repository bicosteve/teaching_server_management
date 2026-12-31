#!/usr/bin/env bash
# Installs a student's SSH public key where the sshd policy looks for it. Students have no home
# directory, so keys live in a root-owned folder the student can't change.
#
#   sudo ./install-student-key.sh <login> <public-key-file>
#
# Settings (environment), same names and meaning as in setup-student-sftp.sh:
#   STUDENT_LOGIN_GROUP (default tsm-students), STUDENT_KEYS_DIR (default /etc/ssh/authorized_keys)
set -euo pipefail

STUDENT_LOGIN_GROUP="${STUDENT_LOGIN_GROUP:-tsm-students}"
STUDENT_KEYS_DIR="${STUDENT_KEYS_DIR:-/etc/ssh/authorized_keys}"
MIN_RSA_BITS=3072

[[ $# -eq 2 ]] || { echo "Usage: $0 <login> <public-key-file>" >&2; exit 2; }
login="$1"
keyfile="$2"

[[ "$login" =~ ^[a-z_][a-z0-9_-]{0,31}$ ]] || { echo "Invalid login." >&2; exit 2; }
[[ -f "$keyfile" ]] || { echo "Key file not found: $keyfile" >&2; exit 2; }
[[ $EUID -eq 0 ]] || { echo "Run as root (sudo)." >&2; exit 1; }
getent passwd "$login" >/dev/null || { echo "No such user: $login" >&2; exit 1; }
id -nG "$login" | tr ' ' '\n' | grep -qx "$STUDENT_LOGIN_GROUP" \
    || { echo "$login is not in the $STUDENT_LOGIN_GROUP group (was the student provisioned?)." >&2; exit 1; }

# Keep only "<type> <key>" from the first line: no options such as command= can sneak in.
read -r keytype keydata _ < "$keyfile" || true
[[ "$keytype" =~ ^(ssh-ed25519|ssh-rsa|ecdsa-sha2-nistp(256|384|521))$ ]] \
    || { echo "Unsupported or invalid key type (expected ssh-ed25519, ssh-rsa or ecdsa)." >&2; exit 1; }
tmp="$(mktemp)"
trap 'rm -f "$tmp"' EXIT
printf '%s %s\n' "$keytype" "$keydata" > "$tmp"
fingerprint="$(ssh-keygen -l -f "$tmp" 2>/dev/null)" || { echo "That is not a valid public key." >&2; exit 1; }

# RSA is legacy: accept it only when it is long enough. ed25519 and ecdsa have no such issue.
bits="${fingerprint%% *}"
if [[ "$keytype" == ssh-rsa ]] && (( bits < MIN_RSA_BITS )); then
    echo "RSA key too short ($bits bits, need at least $MIN_RSA_BITS). Ask for an ed25519 key." >&2; exit 1
fi

install -d -m 755 -o root -g root "$STUDENT_KEYS_DIR"
install -m 644 -o root -g root "$tmp" "$STUDENT_KEYS_DIR/$login"
echo "Key installed for $login ($(cut -d' ' -f1,4 <<<"$fingerprint"))."
