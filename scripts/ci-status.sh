#!/usr/bin/env bash
# Prints the latest GitHub Actions run for a branch and, once it has finished,
# each job's result and its error annotations. Works without auth (public repo),
# but the anonymous API allows 60 requests/hour: poll every 2-3 minutes.
# Usage: scripts/ci-status.sh <branch> [sha]
set -euo pipefail
branch="${1:?branch}"
sha=$(git rev-parse "${2:-HEAD}")
tmp=$(mktemp -d)
trap 'rm -rf "$tmp"' EXIT
repo="lgg2generation/laivavedyste"
api="https://api.github.com/repos/$repo"
get() { curl -fsS -H 'Accept: application/vnd.github+json' "$1"; }

runs=$(get "$api/actions/runs?branch=$(printf %s "$branch" | sed 's#/#%2F#g')&head_sha=$sha&per_page=30")
python3 -I - "$sha" "$runs" <<'PY' > "$tmp/run.txt"
import json, sys
sha, data = sys.argv[1], json.loads(sys.argv[2])
runs = [r for r in data.get("workflow_runs", []) if r["head_sha"] == sha]
if not runs:
    print("none"); sys.exit()
r = runs[0]
print(r["id"], r["status"], r["conclusion"] or "-", r["html_url"])
PY
read -r run_id status conclusion url < "$tmp/run.txt" || true
if [ "${run_id:-none}" = "none" ]; then echo "NO RUN yet for $sha on $branch (looked for head_sha=$sha)"; exit 2; fi
echo "run $run_id: $status / $conclusion  $url"
[ "$status" != "completed" ] && exit 3

jobs=$(get "$api/actions/runs/$run_id/jobs")
python3 -I - "$jobs" <<'PY' > "$tmp/jobs.txt"
import json, sys
for j in json.loads(sys.argv[1])["jobs"]:
    print(j["id"], j["conclusion"] or "-", j["name"].replace(" ", "_"))
PY
while read -r job_id job_conclusion job_name; do
  echo "- ${job_name//_/ }: $job_conclusion"
  if [ "$job_conclusion" = "failure" ]; then
    get "$api/check-runs/$job_id/annotations" | python3 -I -c '
import json, sys
for a in json.load(sys.stdin)[:60]:
    print("    ", (a.get("path") or "") + ":" + str(a.get("start_line") or ""), a.get("message", "").replace("\n", "\n     "))'
  fi
done < "$tmp/jobs.txt"
[ "$conclusion" = "success" ] && exit 0 || exit 1
