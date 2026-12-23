#!/usr/bin/env bash
# Stop: an agent may not end its turn on a tree the full judge rejects.
# Blocks once with the failing checks. If the agent stops again while still failing, the stop is
# allowed (no infinite loop) and the failure stays on record for the human and the loop runner.
set -uo pipefail
cd "${CLAUDE_PROJECT_DIR:-.}" || exit 0

input="$(cat)"
base="$(git merge-base HEAD origin/develop 2>/dev/null)" || exit 0
if git diff --quiet "$base" && [[ -z "$(git ls-files --others --exclude-standard)" ]]; then
  exit 0
fi

out="$(.claude/judge/judge.sh full --base "$base" 2>&1)"
verdict="$(grep '^JUDGE' <<<"$out")"
mkdir -p build/judge
printf '%s\t%s\n' "$(date +%Y-%m-%dT%H:%M:%S)" "$verdict" >>build/judge/stop-verdicts.tsv

if grep -q $'^JUDGE\tpass' <<<"$verdict"; then
  exit 0
fi
if [[ "$(jq -r '.stop_hook_active // false' <<<"$input")" == true ]]; then
  echo "Judge still failing at stop; recorded in build/judge/stop-verdicts.tsv" >&2
  exit 0
fi
jq -n --arg r "The judge rejects this tree. Do not report the task as done. Fix these, then stop:
$(grep -E '^(CHECK.*fail|JUDGE)' <<<"$out")" '{decision: "block", reason: $r}'
