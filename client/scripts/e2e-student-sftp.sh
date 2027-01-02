#!/usr/bin/env bash
# End-to-end check of the student SFTP policy (PROV-05), using the REAL client handlers.
# It creates users and groups, writes files under /srv and edits sshd's config, so it only runs
# inside a throwaway container (podman sets /run/.containerenv).
#
#   podman run --rm -it -v "$PWD":/repo:ro,Z docker.io/library/ubuntu:24.04 \
#       bash /repo/client/scripts/e2e-student-sftp.sh
set -uo pipefail

REPO="${REPO:-/repo}"
FILES_ROOT="/srv/teaching-server-management"
PORT=2222
FAILED=0
export DEBIAN_FRONTEND=noninteractive

step() { printf '\n== %s\n' "$*"; }
ok()   { printf '  PASS  %s\n' "$*"; }
bad()  { printf '  FAIL  %s\n' "$*"; FAILED=$((FAILED + 1)); }
die()  { printf '  ABORT %s\n' "$*"; exit 2; }
expect_in() { # expect_in "description" "text that must appear" "<output>"
    if grep -qF -- "$2" <<<"$3"; then ok "$1"; else bad "$1  (got: $(tr '\n' ' ' <<<"$3" | cut -c1-110))"; fi
}

if [[ ! -e /run/.containerenv && ! -e /.dockerenv && -z "${I_KNOW_THIS_IS_A_THROWAWAY_MACHINE:-}" ]]; then
    die "this does not look like a container: refusing to create users and edit sshd here."
fi
[[ $EUID -eq 0 ]] || die "run as root (inside the container)."
[[ -d "$REPO/client/scripts" ]] || die "repo not found at $REPO (mount it with -v \"\$PWD\":/repo:ro,Z)."

step "Packages"
apt-get update -qq >/dev/null 2>&1
apt-get install -y -qq openssh-server openssh-client python3 >/dev/null 2>&1 || die "apt install failed (network?)"
ok "openssh and python3 installed"
# In a container nothing started sshd yet, so its runtime dir and host keys don't exist, and
# "sshd -t" (run by the setup script) would fail without them. A real server already has both.
mkdir -p /run/sshd && ssh-keygen -A >/dev/null 2>&1

# The client calls: sudo -S -k -- <command>. We are already root, so this stand-in just runs the command.
cat > /usr/local/bin/sudo <<'SH'
#!/bin/sh
while [ "$#" -gt 0 ]; do case "$1" in --) shift; break ;; -*) shift ;; *) break ;; esac; done
exec "$@"
SH
chmod +x /usr/local/bin/sudo

step "Server setup (client/scripts/setup-student-sftp.sh)"
out="$(bash "$REPO/client/scripts/setup-student-sftp.sh" --no-reload 2>&1)"; rc=$?
[[ $rc -eq 0 ]] && ok "setup script succeeded" || bad "setup script failed: $out"
getent group tsm-students >/dev/null && ok "group tsm-students exists" || bad "group tsm-students missing"
bash "$REPO/client/scripts/setup-student-sftp.sh" --no-reload >/dev/null 2>&1 && ok "setup script is idempotent (second run)" || bad "second run failed"

step "Real client handlers: course, students, folders"
PYTHONPATH="$REPO/client" python3 - <<'PY'
import sys
from operations.handlers.courses import CreateCourseHandler
from operations.handlers.students import StudentImportHandler
from operations.handlers.provisioning import ProvisionFoldersHandler
from operations.handlers.teams import TeamImportHandler
from operations.handlers.groups import team_group_name
import uuid

NAME, YEAR = "Operating Systems", "2026/2027"
people = [{"login": u, "first_name": u.title(), "last_name": "X"} for u in ("ann", "bob", "cleo")]
TEAM = "Alpha Team"  # ann and bob; cleo is a student of the course who is NOT in the team
steps = [
    ("create course", CreateCourseHandler(), {"name": NAME, "description": "e2e", "academic_year": YEAR}),
    ("provision students", StudentImportHandler(), {"provisioning": {"name": NAME, "academic_year": YEAR, "students": people}}),
    ("import team", TeamImportHandler(), {"provisioning": {
        "course_name": NAME, "academic_year": YEAR,
        "teams": [{"team_name": TEAM, "members": [{"login": "ann"}, {"login": "bob"}]}],
        "group_scope": {"version": 1, "complete": True, "target_project_id": str(uuid.uuid4()),
                        "targets": [{"team_name": TEAM, "group_name": team_group_name(NAME, YEAR, TEAM), "exclusive": True}]}}}),
    ("provision folders", ProvisionFoldersHandler(), {"provisioning": {
        "course_name": NAME, "academic_year": YEAR,
        "assignments": [{"name": "Lab 1", "logins": ["ann", "bob", "cleo"]}],
        "projects": [{"name": "Proj A", "teams": [{"team_name": TEAM, "logins": ["ann", "bob"]}]}]}}),
]
for label, handler, params in steps:
    handler.validate(params)
    result = handler.execute(params, sudo_password="unused")
    good = result.get("success", True)
    detail = {k: result[k] for k in ("provisioned_logins", "failed", "message") if k in result}
    print(f"  {'PASS' if good else 'FAIL'}  {label}: {detail}")
    if not good:
        sys.exit(1)
PY
[[ $? -eq 0 ]] || { bad "a client handler failed (see above)"; exit 1; }

step "Accounts created by the client"
for u in ann bob cleo; do
    info="$(id "$u" 2>&1)"
    expect_in "$u is in tsm-students" "tsm-students" "$info"
    expect_in "$u has a private group" "($u)" "$info"
    [[ "$(getent passwd "$u" | cut -d: -f7)" == "/usr/sbin/nologin" ]] && ok "$u has the nologin shell" || bad "$u shell is not nologin"
    [[ ! -d "/home/$u" ]] && ok "$u has no home directory" || bad "$u has a home directory"
done

step "Folder tree"
find "$FILES_ROOT" -mindepth 1 -type d -printf '  %M %u:%g %p\n' | sort -k3

step "Keys (client/scripts/install-student-key.sh)"
mkdir -p /tmp/e2e && cd /tmp/e2e
for u in ann bob cleo; do
    ssh-keygen -q -t ed25519 -N '' -f "/tmp/e2e/$u"
    bash "$REPO/client/scripts/install-student-key.sh" "$u" "/tmp/e2e/$u.pub" >/dev/null 2>&1 && ok "key installed for $u" || bad "key install failed for $u"
done
echo 'command="touch /tmp/e2e/pwned" ssh-ed25519 AAAAC3Nza evil' > /tmp/e2e/evil.pub
bash "$REPO/client/scripts/install-student-key.sh" ann /tmp/e2e/evil.pub >/dev/null 2>&1 && bad "a key with command= was accepted" || ok "a key with command= is rejected"

step "sshd with the real drop-in"
/usr/sbin/sshd -t || die "sshd -t failed"
/usr/sbin/sshd -D -e -p "$PORT" -o ListenAddress=127.0.0.1 -o PidFile=/tmp/e2e/sshd.pid >/tmp/e2e/sshd.log 2>&1 &
SSHD_PID=$!
trap 'kill $SSHD_PID 2>/dev/null' EXIT
sleep 1
kill -0 "$SSHD_PID" 2>/dev/null && ok "sshd is running on port $PORT" || die "sshd did not start: $(cat /tmp/e2e/sshd.log)"

SSH_OPTS=(-o StrictHostKeyChecking=no -o UserKnownHostsFile=/dev/null -o BatchMode=yes -o LogLevel=ERROR)
sftp_as() { local u="$1"; shift; printf '%s\n' "$@" | timeout 15 sftp "${SSH_OPTS[@]}" -i "/tmp/e2e/$u" -P "$PORT" -b - "$u@127.0.0.1" 2>&1 | tr -d '\r'; }

OWN_ANN="$(find "$FILES_ROOT" -mindepth 1 -type d -user ann | head -1)"; OWN_ANN="${OWN_ANN#$FILES_ROOT}"
OWN_BOB="$(find "$FILES_ROOT" -mindepth 1 -type d -user bob | head -1)"; OWN_BOB="${OWN_BOB#$FILES_ROOT}"
[[ -n "$OWN_ANN" && -n "$OWN_BOB" ]] || die "the folder provisioning created no private folders"
printf '  ann folder (inside the chroot): %s\n  bob folder (inside the chroot): %s\n' "$OWN_ANN" "$OWN_BOB"

step "What ann can and cannot do"
expect_in "no shell: commands are refused" "sftp connections only" "$(timeout 15 ssh "${SSH_OPTS[@]}" -i /tmp/e2e/ann -p "$PORT" ann@127.0.0.1 id 2>&1)"
echo "submission from ann" > /tmp/e2e/work.txt
sftp_as ann "put /tmp/e2e/work.txt $OWN_ANN/work.txt" >/dev/null
[[ "$(cat "$FILES_ROOT$OWN_ANN/work.txt" 2>/dev/null)" == "submission from ann" ]] && ok "upload into her own folder works" || bad "upload into her own folder failed"
sftp_as ann "get $OWN_ANN/work.txt /tmp/e2e/back.txt" >/dev/null
[[ "$(cat /tmp/e2e/back.txt 2>/dev/null)" == "submission from ann" ]] && ok "download from her own folder works" || bad "download failed"
expect_in "cannot open bob's folder" "Permission denied" "$(sftp_as ann "ls $OWN_BOB")"
expect_in "cannot write into bob's folder" "Permission denied" "$(sftp_as ann "put /tmp/e2e/work.txt $OWN_BOB/x.txt")"
expect_in "cannot see /etc/passwd (chroot)" "not found" "$(sftp_as ann "get /etc/passwd /tmp/e2e/pw")"
expect_in "cannot write at the files root" "Permission denied" "$(sftp_as ann "put /tmp/e2e/work.txt /oops.txt")"
COURSE_DIR_SFTP="${OWN_ANN%/assignments/*}"
expect_in "cannot create files at the course folder level" "Permission denied" "$(sftp_as ann "put /tmp/e2e/work.txt $COURSE_DIR_SFTP/oops.txt")"
[[ ! -e /tmp/e2e/pwned ]] && ok "the command= key option never ran" || bad "command= from a key was executed"

step "Team folders (2770) over SFTP"
TEAM_WS="$(find "$FILES_ROOT" -type d -name workspace -path '*alpha-team*' | head -1)"
TEAM_SUB="$(find "$FILES_ROOT" -type d -name submission -path '*alpha-team*' | head -1)"
[[ -n "$TEAM_WS" && -n "$TEAM_SUB" ]] || die "the team folders were not created"
WS="${TEAM_WS#$FILES_ROOT}"; SUB="${TEAM_SUB#$FILES_ROOT}"
printf '  team workspace (inside the chroot): %s\n  team submission: %s\n' "$WS" "$SUB"
TEAM_MODE="$(stat -c '%a' "$TEAM_WS")"; TEAM_GROUP="$(stat -c '%G' "$TEAM_WS")"
[[ "$TEAM_MODE" == 2770 && "$TEAM_GROUP" == c-*alpha-team* ]] && ok "workspace is 2770 and owned by the team group ($TEAM_GROUP)" || bad "workspace mode/group is $TEAM_MODE $TEAM_GROUP"
echo "from ann" > /tmp/e2e/team-note.txt
sftp_as ann "put /tmp/e2e/team-note.txt $WS/note.txt" >/dev/null
[[ "$(cat "$TEAM_WS/note.txt" 2>/dev/null)" == "from ann" ]] && ok "a team member uploads into the team workspace" || bad "team member upload failed"
sftp_as bob "get $WS/note.txt /tmp/e2e/team-back.txt" >/dev/null
[[ "$(cat /tmp/e2e/team-back.txt 2>/dev/null)" == "from ann" ]] && ok "another member can read it" || bad "teammate cannot read the file"
echo "from bob" > /tmp/e2e/team-edit.txt
expect_in "KNOWN LIMIT: a teammate cannot overwrite the file in place (SFTP creates it 0644)" "Permission denied" "$(sftp_as bob "put /tmp/e2e/team-edit.txt $WS/note.txt")"
sftp_as bob "rm $WS/note.txt" >/dev/null; sftp_as bob "put /tmp/e2e/team-edit.txt $WS/note.txt" >/dev/null
[[ "$(cat "$TEAM_WS/note.txt" 2>/dev/null)" == "from bob" ]] && ok "...but he can delete and upload it again" || bad "delete and re-upload failed"
sftp_as ann "put /tmp/e2e/team-note.txt $SUB/solution.txt" >/dev/null
[[ -f "$TEAM_SUB/solution.txt" ]] && ok "a member can put the deliverable in the team submission folder" || bad "submission upload failed"
expect_in "a student of the course who is not in the team cannot list the workspace" "Permission denied" "$(sftp_as cleo "ls $WS")"
expect_in "...cannot write into the team submission folder" "Permission denied" "$(sftp_as cleo "put /tmp/e2e/team-note.txt $SUB/x.txt")"
# a failed "get" prints no error as its last line, so check the real outcome: no file arrives
rm -f /tmp/e2e/stolen.txt
sftp_as cleo "get $SUB/solution.txt /tmp/e2e/stolen.txt" >/dev/null
[[ ! -e /tmp/e2e/stolen.txt ]] && ok "...cannot read the team's deliverable" || bad "a non-member downloaded the team's deliverable"

step "The policy as sshd applies it to a student"
EFFECTIVE="$(/usr/sbin/sshd -T -C user=ann,addr=127.0.0.1,host=localhost,laddr=127.0.0.1,lport=22 2>/dev/null)"
for setting in "forcecommand internal-sftp" "passwordauthentication no" "permittty no" "allowtcpforwarding no" "allowstreamlocalforwarding no" "usepam yes"; do
    grep -qx "$setting" <<<"$EFFECTIVE" && ok "sshd -T: $setting" || bad "sshd -T: $setting"
done

step "Archive, unarchive and delete, with the real handlers"
run_handler() { # run_handler <Class> <module> <login>
    PYTHONPATH="$REPO/client" python3 - "$@" <<'PY'
import importlib, sys
cls_name, module, login = sys.argv[1:4]
handler = getattr(importlib.import_module(module), cls_name)()
params = {"provisioning": {"logins": [login]}}
handler.validate(params)
result = handler.execute(params, sudo_password="unused")
print("    ", cls_name, {k: result[k] for k in ("provisioned_logins", "failed") if k in result})
sys.exit(0 if result.get("success", True) else 1)
PY
}
can_sftp() { sftp_as "$1" "ls /" | grep -q "2026-2027"; }

can_sftp bob && ok "bob can use SFTP before archiving" || bad "bob cannot use SFTP before archiving"
run_handler ArchiveCourseHandler operations.handlers.archive bob || bad "archive handler failed"
can_sftp bob && bad "an ARCHIVED student can still use SFTP with the key" || ok "an archived student is refused (account expiry, not just --lock)"
can_sftp ann && ok "other students are not affected by the archive" || bad "ann lost access"
run_handler UnarchiveCourseHandler operations.handlers.archive bob || bad "unarchive handler failed"
can_sftp bob && ok "unarchiving gives the access back" || bad "bob still refused after unarchive"

KEY_FILE="/etc/ssh/authorized_keys/bob"
[[ -f "$KEY_FILE" ]] || bad "precondition: bob's key file is missing"
run_handler StudentDeleteHandler operations.handlers.students bob || bad "delete handler failed"
getent passwd bob >/dev/null && bad "bob's account still exists" || ok "bob's account is gone"
[[ ! -e "$KEY_FILE" ]] && ok "bob's SSH key file was removed with the account" || bad "bob's key file is still there"
# a new student who happens to get the same login must not inherit the old key
useradd -M -U -s /usr/sbin/nologin -G tsm-students bob
can_sftp bob && bad "a recreated login can use the old key" || ok "a recreated login cannot use the old key"
userdel bob 2>/dev/null; groupdel bob 2>/dev/null

printf '\n'
if [[ $FAILED -eq 0 ]]; then echo "ALL CHECKS PASSED"; else echo "$FAILED CHECK(S) FAILED"; exit 1; fi
