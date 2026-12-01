#!/usr/bin/env bash
# Lists active OpenSpec changes and the next backlog item at session start.
cd "${CLAUDE_PROJECT_DIR:-.}" 2>/dev/null || exit 0
found=0
for d in openspec/changes/*/; do
  [ -d "$d" ] || continue
  c=$(basename "$d"); [ "$c" = "archive" ] && continue
  [ $found -eq 0 ] && echo "Active OpenSpec changes:" && found=1
  open=0; [ -f "$d/tasks.md" ] && open=$(grep -c '^- \[ \]' "$d/tasks.md")
  echo "- $c (${open:-0} open tasks)"
done
[ $found -eq 0 ] && echo "No active changes. Next: first 'Todo' row in docs/learn/backlog.md -> /propose-change."
exit 0
