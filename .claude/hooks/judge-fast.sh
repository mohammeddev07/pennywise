#!/usr/bin/env bash
# PostToolUse on file edits: run the fast judge on the edited file (format, prettier, compile,
# migration rules, protected paths). A failure goes back to the agent as a blocking reason.
set -uo pipefail
cd "${CLAUDE_PROJECT_DIR:-.}" || exit 0

file="$(jq -r '.tool_input.file_path // .tool_input.notebook_path // empty')"
[[ -z "$file" ]] && exit 0

if out="$(.claude/judge/judge.sh fast "$file" 2>&1)"; then
  exit 0
fi
jq -n --arg r "Fast judge failed on ${file}. Fix this before continuing:
$(grep -E '^(CHECK.*fail|JUDGE)' <<<"$out")" '{decision: "block", reason: $r}'
