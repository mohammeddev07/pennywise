#!/usr/bin/env bash
# Run one backlog task in isolated worktrees and log every attempt to results.tsv.
#
#   run-task.sh --task <name> --arm bare|setup [--budget-min 25] [--max-attempts 3]
#
# Arms differ only in the workspace. Both get the same prompt (.claude/loop/tasks/<name>.md),
# the same model, the same permission mode, and the same wall-clock budget for the whole task.
#   bare:  a checkout of origin/develop as it is today. One attempt. No judge in the loop.
#   setup: origin/develop plus this checkout's .claude/ and CLAUDE.md (hooks, judge, skills,
#          program). Attempts repeat inside the budget; each starts from the best kept tree and
#          is told which judge checks failed last time.
# Both arms are scored identically, after the agent exits, by this checkout's judge (not the
# worktree's copy) plus the task's acceptance drive. An attempt is kept only if the judge passes
# or fails fewer checks than the best attempt so far; anything else is reverted.
set -uo pipefail

repo="$(cd "$(dirname "$0")/../.." && pwd)"
loop_root="${LOOP_ROOT:-$(dirname "$repo")/pennywise-loop}"
results="$loop_root/results.tsv"
task=""
arm=""
budget_min=25
max_attempts=3
while [[ $# -gt 0 ]]; do
  case "$1" in
  --task)
    task="$2"
    shift 2
    ;;
  --arm)
    arm="$2"
    shift 2
    ;;
  --budget-min)
    budget_min="$2"
    shift 2
    ;;
  --max-attempts)
    max_attempts="$2"
    shift 2
    ;;
  *)
    sed -n '2,4p' "$0"
    exit 2
    ;;
  esac
done
prompt_file="$repo/.claude/loop/tasks/$task.md"
[[ -f "$prompt_file" && ( "$arm" == bare || "$arm" == setup ) ]] || {
  sed -n '2,4p' "$0"
  exit 2
}

# Which verify.sh drive proves each task (held out: always this checkout's copy).
acceptance_feature() {
  case "$1" in
  swagger-spec) echo swagger ;;
  currency-codes) echo currency ;;
  alltime-summary) echo alltime ;;
  esac
}

mkdir -p "$loop_root"
[[ -f "$results" ]] || cp "$repo/.claude/loop/results.template.tsv" "$results"

git -C "$repo" fetch -q origin develop
develop="$(git -C "$repo" rev-parse origin/develop)"
if [[ "$arm" == bare ]]; then
  base="$develop"
  max_attempts=1
else
  # Snapshot origin/develop + this checkout's workspace files as a commit object. No branch moves,
  # the main checkout's index and files are untouched.
  index="$(mktemp)"
  GIT_INDEX_FILE="$index" git -C "$repo" read-tree "$develop"
  GIT_INDEX_FILE="$index" git -C "$repo" add -f .claude CLAUDE.md
  GIT_INDEX_FILE="$index" git -C "$repo" rm -rq --cached .claude/loop
  tree="$(GIT_INDEX_FILE="$index" git -C "$repo" write-tree)"
  rm -f "$index"
  base="$(git -C "$repo" commit-tree "$tree" -p "$develop" -m "loop: workspace snapshot")"
fi

# The setup arm's sandbox needs Gradle's cache and a local port; see the settings patch in
# docs/agent-workspace.md. Passed here until .claude/settings.json carries it.
setup_settings='{"sandbox":{"filesystem":{"allowWrite":["~/.gradle","~/.cache/pennywise-judge"]},"network":{"allowLocalBinding":true}}}'

deadline=$(($(date +%s) + budget_min * 60))
start="$base"
best_failed=999
feedback=""
green=0
for attempt in $(seq 1 "$max_attempts"); do
  remaining=$((deadline - $(date +%s)))
  [[ $remaining -lt 180 ]] && break
  wt="$loop_root/$task-$arm-$(date +%H%M%S)-$attempt"
  logs="$wt.logs"
  mkdir -p "$logs"
  git -C "$repo" worktree add -q --detach "$wt" "$start"

  prompt="$(cat "$prompt_file")"
  [[ -n "$feedback" ]] && prompt+="

A previous attempt at this task was rejected by the project's judge (.claude/judge/judge.sh full).
Its tree is checked out here. Failing checks:
$feedback"
  flags=(-p "$prompt" --output-format json --model opus --permission-mode auto
    --max-budget-usd 25 --disallowedTools "Bash(git push *)" "Bash(git -C * push *)")
  [[ "$arm" == setup ]] && flags+=(--settings "$setup_settings")

  t0=$(date +%s)
  (cd "$wt" && JUDGE_BASE="$base" timeout "$remaining" "${CLAUDE_BIN:-claude}" "${flags[@]}" >"$logs/claude.json" 2>"$logs/claude.err")
  rc=$?
  wall=$(($(date +%s) - t0))
  timed_out=no
  [[ $rc -eq 124 ]] && timed_out=yes

  if [[ -n "$(git -C "$wt" status --porcelain)" ]]; then
    git -C "$wt" add -A
    git -C "$wt" -c user.name=loop -c user.email=loop@localhost commit -qm "loop: $task $arm attempt $attempt"
  fi
  head="$(git -C "$wt" rev-parse HEAD)"
  change="$(git -C "$wt" diff --shortstat "$base" HEAD | sed 's/^ //')"

  lock="/tmp/pennywise-judge.lock"
  while ! mkdir "$lock" 2>/dev/null; do sleep 2; done
  trap 'rmdir "$lock" 2>/dev/null || true' EXIT

  "$repo/.claude/judge/judge.sh" full --target "$wt" --base "$base" >"$logs/judge.txt" 2>&1
  verdict="$(awk -F'\t' '/^JUDGE/ {print $2}' "$logs/judge.txt")"
  failed="$(awk -F'\t' '/^JUDGE/ {sub("failed=", "", $3); print $3}' "$logs/judge.txt")"
  tests="$(awk -F'\t' '/^JUDGE/ {sub("tests=", "", $4); print $4}' "$logs/judge.txt")"
  failed_names="$(awk -F'\t' '$1 == "CHECK" && $3 == "fail" {printf "%s ", $2}' "$logs/judge.txt")"

  feature="$(acceptance_feature "$task")"
  accept=skipped
  if [[ -n "$feature" ]]; then
    v="$repo/.claude/skills/verify-pennywise/verify.sh"
    accept=fail
    (cd "$wt" && "$v" launch >"$logs/accept.txt" 2>&1 && "$v" drive "$feature" >>"$logs/accept.txt" 2>&1 &&
      "$v" drive ledger >>"$logs/accept.txt" 2>&1) && accept=pass
    (cd "$wt" && "$v" cleanup >>"$logs/accept.txt" 2>&1)
  fi

  rmdir "$lock" 2>/dev/null || true
  trap - EXIT
  score=$((failed + $([[ $accept == pass ]] && echo 0 || echo 1)))

  if [[ "$head" == "$start" ]]; then
    kept=reverted # no change is never progress
  elif [[ "$verdict" == pass && "$accept" == pass ]]; then
    kept=kept
    green=1
  elif [[ $score -lt $best_failed ]]; then
    kept="kept-improved"
  else
    kept="reverted"
  fi
  if [[ "$kept" != reverted ]]; then
    best_failed=$score
    start="$head"
    git -C "$repo" update-ref "refs/loop/$task/$arm" "$head"
  fi
  feedback="$(grep -E '^CHECK.*fail' "$logs/judge.txt")"
  [[ "$accept" == fail ]] && feedback+="
acceptance: the task's done criteria are not met on the running app"

  cost="$(jq -r '.total_cost_usd // empty' "$logs/claude.json" 2>/dev/null)"
  turns="$(jq -r '.num_turns // empty' "$logs/claude.json" 2>/dev/null)"
  denials="$(jq -r '(.permission_denials // []) | length' "$logs/claude.json" 2>/dev/null)"
  interventions=0
  [[ $green -eq 0 && ($attempt -eq $max_attempts || $timed_out == yes) ]] && interventions=1
  printf '%s\t%s\t%s\t%s\t%s\t%s\t%s\t%s\t%s\t%s\t%s\t%s\t%s\t%s\t%s\t%s\t%s\t%s\n' \
    "$(date +%Y-%m-%dT%H:%M:%S)" "$task" "$arm" "$attempt" "${base:0:7}" "${head:0:7}" \
    "${change:-no change}" "${verdict:-error}" "${failed_names:-none}" "${tests:-0}" "$accept" \
    "$kept" "$wall" "$timed_out" "${cost:-?}" "${turns:-?}" "${denials:-?}" "$interventions" >>"$results"

  if [[ "$kept" == reverted ]]; then
    git -C "$repo" worktree remove --force "$wt"
  fi
  [[ $green -eq 1 ]] && break
done
# A run that never went green needs a human: make sure the last row says so.
if [[ $green -eq 0 ]] && tail -1 "$results" | awk -F'\t' -v t="$task" -v a="$arm" '$2 == t && $3 == a && $18 == 0 {f = 1} END {exit !f}'; then
  sed -i '' '$ s/\t0$/\t1/' "$results"
fi
tail -n "$attempt" "$results"
