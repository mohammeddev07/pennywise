#!/usr/bin/env bash
# SessionStart: put the facts past sessions got wrong into context before the first prompt.
# Which checkout, which branch, what the remote has, whether the judge can run at all.
set -uo pipefail
cd "${CLAUDE_PROJECT_DIR:-.}" || exit 0

branch="$(git branch --show-current 2>/dev/null)"
upstream="$(git rev-parse --abbrev-ref --symbolic-full-name '@{u}' 2>/dev/null || echo none)"
counts="$(git rev-list --left-right --count 'HEAD...@{u}' 2>/dev/null || echo '? ?')"
dirty="$(git status --porcelain | wc -l | tr -d ' ')"

echo "## Workspace facts (from .claude/hooks/session-start.sh)"
echo "- Checkout: $(pwd)"
echo "- Branch: ${branch:-detached at $(git rev-parse --short HEAD)}, upstream ${upstream}, ahead/behind: ${counts}"
echo "- Uncommitted paths: ${dirty}"
echo "- Other worktrees of this repository:"
git worktree list | grep -v "^$(pwd) " | sed 's/^/  - /'
if docker info >/dev/null 2>&1; then
  echo "- Docker: up (the judge can run integration tests)"
else
  echo "- Docker: DOWN. The judge fails until Docker Desktop is running."
fi
command -v gh >/dev/null 2>&1 || echo "- gh CLI: not installed. You cannot open pull requests; say so, do not claim one exists."
