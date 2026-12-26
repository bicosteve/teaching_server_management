#!/usr/bin/env bash
# Installs a student's SSH public key where the sshd policy looks for it. Students have no home
# directory, so keys live in a root-owned folder the student can't change.
#
#   sudo ./install-student-key.sh <login> <public-key-file>
set -euo pipefail

STUDENT_GROUP="${STUDENT_GROUP:-tsm-students}"
KEYS_DIR="${KEYS_DIR:-/etc/ssh/authorized_keys}"
login="${1:-}"
keyfile="${2:-}"

[[ $EUID -eq 0 ]] || { echo "Run as root (sudo)." >&2; exit 1; }
[[ "$login" =~ ^[a-z_][a-z0-9_-]{0,31}$ ]] || { echo "Invalid login." >&2; exit 2; }
[[ -f "$keyfile" ]] || { echo "Key file not found: $keyfile" >&2; exit 2; }
getent passwd "$login" >/dev/null || { echo "No such user: $login" >&2; exit 1; }
id -nG "$login" | tr ' ' '\n' | grep -qx "$STUDENT_GROUP" \
    || { echo "$login is not in the $STUDENT_GROUP group (was the student provisioned?)." >&2; exit 1; }

# Keep only "<type> <key>" from the first line: no options such as command= can sneak in.
read -r keytype keydata _ < "$keyfile" || true
[[ "$keytype" =~ ^(ssh-ed25519|ssh-rsa|ecdsa-sha2-nistp(256|384|521))$ ]] \
    || { echo "Unsupported or invalid key type (expected ssh-ed25519, ssh-rsa or ecdsa)." >&2; exit 1; }
tmp="$(mktemp)"
trap 'rm -f "$tmp"' EXIT
printf '%s %s\n' "$keytype" "$keydata" > "$tmp"
ssh-keygen -l -f "$tmp" >/dev/null 2>&1 || { echo "That is not a valid public key." >&2; exit 1; }

install -d -m 755 -o root -g root "$KEYS_DIR"
install -m 644 -o root -g root "$tmp" "$KEYS_DIR/$login"
echo "Key installed for $login ($(ssh-keygen -l -f "$tmp" | cut -d' ' -f1-2))."
