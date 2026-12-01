#!/usr/bin/env bash
# Runs a CI command, keeping its output in the job log, and on failure turns the
# last lines of that output into one ::error:: annotation (readable by
# scripts/ci-status.sh without auth). Exits with the command's exit code.
# Usage: scripts/annotated.sh "<title>" <command> [args...]
set -uo pipefail
title="${1:?title}"
shift
log="$(mktemp)"
"$@" 2>&1 | tee "$log"
rc=${PIPESTATUS[0]}
if [ "$rc" -ne 0 ]; then
  python3 "$(dirname "$0")/junit_annotations.py" --log "$log" --title "$title" || true
fi
rm -f "$log"
exit "$rc"
