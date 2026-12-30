#!/usr/bin/env bash
# One-off repair for courses created before the course folder mode became 2750: the course
# group could still create and delete entries at course level. Safe to run again.
#
#   sudo ./tighten-course-dirs.sh            # dry run: only prints what it would change
#   sudo ./tighten-course-dirs.sh --apply    # changes the mode
#
# Only <FILES_ROOT>/<year>/<course> folders owned by root and by a course group (c-*) are touched,
# and only when their mode is exactly 2770. Anything unexpected is reported and left alone.
set -euo pipefail

FILES_ROOT="${FILES_ROOT:-/srv/teaching-server-management}"
apply=0
case "${1:-}" in
    "") ;;
    --apply) apply=1 ;;
    *) echo "Usage: $0 [--apply]" >&2; exit 2 ;;
esac
[[ $# -le 1 ]] || { echo "Usage: $0 [--apply]" >&2; exit 2; }
[[ -d "$FILES_ROOT" ]] || { echo "No such folder: $FILES_ROOT" >&2; exit 1; }
(( apply == 0 )) || [[ $EUID -eq 0 ]] || { echo "--apply needs root (sudo)." >&2; exit 1; }

changed=0 ok=0 skipped=0
for dir in "$FILES_ROOT"/*/*/; do
    dir="${dir%/}"
    [[ -d "$dir" && ! -L "$dir" ]] || continue
    owner="$(stat -c %U "$dir")"; group="$(stat -c %G "$dir")"; mode="$(stat -c %a "$dir")"
    if [[ "$owner" != "root" || "$group" != c-* ]]; then
        echo "SKIP   $dir  (owner/group $owner:$group is not root:c-*)"; skipped=$((skipped + 1)); continue
    fi
    case "$mode" in
        2750) echo "OK     $dir  (already 2750)"; ok=$((ok + 1)) ;;
        2770)
            if (( apply )); then chmod 2750 "$dir"; echo "FIXED  $dir  (2770 -> 2750)"
            else echo "WOULD  $dir  (2770 -> 2750)"; fi
            changed=$((changed + 1)) ;;
        *) echo "SKIP   $dir  (unexpected mode $mode)"; skipped=$((skipped + 1)) ;;
    esac
done
if (( apply )); then verb="changed"; else verb="to change"; fi
echo "Done: $changed $verb, $ok already fine, $skipped skipped."
