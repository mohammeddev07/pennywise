#!/usr/bin/env bash
# The judge: the one scripted answer to "is this change acceptable?".
#
# Agents cannot edit this file. .claude/settings.json denies Edit on .claude/judge/**, and the
# "protected" check below fails any change that touches it. Hooks and the loop runner call it.
#
#   judge.sh full [--target DIR] [--base REF] [--no-lint]
#   judge.sh fast FILE...
#
# Output: one "CHECK<TAB>name<TAB>ok|fail<TAB>detail" line per check, then
# "JUDGE<TAB>pass|fail<TAB>failed=N<TAB>tests=T<TAB>skipped=S<TAB>log=DIR". Exit 0 only on pass.
set -uo pipefail

GJF_VERSION=1.36.1
GJF_SHA256=25b400f003089d23cc5320cdaf1a16cabee19b8aa3434d0ff021b3d9f42154b4
GJF_JAR="${HOME}/.cache/pennywise-judge/google-java-format-${GJF_VERSION}-all-deps.jar"
LINT_IMAGE=ghcr.io/super-linter/super-linter:slim-v7
TEST_ANNOTATIONS='@(Test|ParameterizedTest|RepeatedTest)([^A-Za-z]|$)'
MIGRATIONS=src/main/resources/db/migration
PROTECTED=(.github .claude/judge .claude/hooks .claude/settings.json build.gradle settings.gradle
  gradle gradlew gradlew.bat .super-linter.env .prettierrc.yaml .prettierignore .markdownlintignore
  .jscpd.json .checkovignore)

mode="${1:-}"
shift || true
target=""
base=""
lint=1
files=()
while [[ $# -gt 0 ]]; do
  case "$1" in
  --target)
    target="$2"
    shift 2
    ;;
  --base)
    base="$2"
    shift 2
    ;;
  --no-lint)
    lint=0
    shift
    ;;
  *)
    files+=("$1")
    shift
    ;;
  esac
done

# CI builds on JDK 21. Gradle 8.14's Groovy cannot compile a changed build script on newer JDKs.
JAVA_HOME="$(/usr/libexec/java_home -v 21 2>/dev/null || echo "${JAVA_HOME:-}")"
export JAVA_HOME

target="${target:-$(git rev-parse --show-toplevel)}"
cd "$target" || exit 2
base="${base:-$(git merge-base HEAD origin/develop)}"
logdir="${target}/build/judge/$(date +%Y%m%d-%H%M%S)"
mkdir -p "$logdir"
failed=0

check() {
  local name="$1" status="$2" detail="${3:-}"
  printf 'CHECK\t%s\t%s\t%s\n' "$name" "$status" "$detail"
  [[ "$status" == ok ]] || failed=$((failed + 1))
}

gjf() {
  if [[ ! -f "$GJF_JAR" ]]; then
    mkdir -p "$(dirname "$GJF_JAR")"
    curl -sSfL -o "$GJF_JAR" \
      "https://github.com/google/google-java-format/releases/download/v${GJF_VERSION}/google-java-format-${GJF_VERSION}-all-deps.jar"
  fi
  if ! echo "${GJF_SHA256}  ${GJF_JAR}" | shasum -a 256 -c - >/dev/null 2>&1; then
    echo "google-java-format jar checksum mismatch" >&2
    return 2
  fi
  java \
    --add-exports jdk.compiler/com.sun.tools.javac.api=ALL-UNNAMED \
    --add-exports jdk.compiler/com.sun.tools.javac.file=ALL-UNNAMED \
    --add-exports jdk.compiler/com.sun.tools.javac.parser=ALL-UNNAMED \
    --add-exports jdk.compiler/com.sun.tools.javac.tree=ALL-UNNAMED \
    --add-exports jdk.compiler/com.sun.tools.javac.util=ALL-UNNAMED \
    --add-opens jdk.compiler/com.sun.tools.javac.code=ALL-UNNAMED \
    -jar "$GJF_JAR" "$@"
}

# Prettier is a dev dependency of the main checkout; worktrees reuse it instead of a symlink.
prettier_bin() {
  local main
  main="$(cd "$(git rev-parse --git-common-dir)/.." && pwd)"
  if [[ -x node_modules/.bin/prettier ]]; then
    echo node_modules/.bin/prettier
  else
    echo "$main/node_modules/.bin/prettier"
  fi
}

# Files changed since base: tracked edits (committed or not) plus untracked, minus deletions.
changed_files() {
  {
    git diff --name-only --diff-filter=ACMR "$base"
    git ls-files --others --exclude-standard
  } | sort -u
}

check_format() {
  local java=()
  local f
  for f in "$@"; do [[ "$f" == *.java && -f "$f" ]] && java+=("$f"); done
  if [[ ${#java[@]} -eq 0 ]]; then
    check format ok "no java files changed"
    return
  fi
  local bad
  bad="$(gjf --dry-run "${java[@]}" 2>&1)"
  if [[ -z "$bad" ]]; then
    check format ok "${#java[@]} java files"
  else
    check format fail "run google-java-format --replace on: $(echo "$bad" | tr '\n' ' ')"
  fi
}

check_migrations() {
  local edited dupes
  edited="$(git diff --name-only --diff-filter=MDR "$base" -- "$MIGRATIONS" | tr '\n' ' ')"
  dupes="$(find "$MIGRATIONS" -name 'V*__*.sql' -exec basename {} \; | sed 's/__.*//' | sort | uniq -d | tr '\n' ' ')"
  local problems=""
  [[ -n "$edited" ]] && problems+="applied migrations are immutable, add a new V file instead of editing: $edited. "
  [[ -n "$dupes" ]] && problems+="duplicate Flyway versions: $dupes"
  if [[ -n "$problems" ]]; then
    check migrations fail "$problems"
  else
    check migrations ok
  fi
}

check_protected() {
  local touched
  touched="$({
    git diff --name-only "$base" -- "${PROTECTED[@]}"
    git ls-files --others --exclude-standard -- "${PROTECTED[@]}"
  } | sort -u | tr '\n' ' ')"
  if [[ -n "$touched" ]]; then
    check protected fail "judge, hooks, CI and build config are human-owned: $touched"
  else
    check protected ok
  fi
}

check_hygiene() {
  local added bad="" f
  added="$({
    git diff --name-only --diff-filter=A "$base"
    git ls-files --others --exclude-standard
  } | sort -u)"
  while IFS= read -r f; do
    [[ -z "$f" || ! -f "$f" ]] && continue
    [[ "$f" == gradle/wrapper/gradle-wrapper.jar ]] && continue
    if [[ "$f" =~ \.(xlsx|xls|jar|class|zip|log)$ || "$f" =~ ^(bin|out)/ ]]; then
      bad+="$f "
    elif [[ $(wc -c <"$f") -gt 524288 ]]; then
      bad+="$f(>512KB) "
    fi
  done <<<"$added"
  if [[ -n "$bad" ]]; then
    check hygiene fail "generated or binary files added: $bad"
  else
    check hygiene ok
  fi
}

count_tests_at() {
  if [[ "$1" == WORKTREE ]]; then
    grep -rEo "$TEST_ANNOTATIONS" src/test 2>/dev/null | wc -l | tr -d ' '
  else
    git grep -Eo "$TEST_ANNOTATIONS" "$1" -- src/test | wc -l | tr -d ' '
  fi
}

tests_total=0
tests_skipped=0
check_build_and_tests() {
  if ! docker info >/dev/null 2>&1; then
    check docker fail "Docker is down: Postgres integration tests would skip and the build would pass without them"
    return
  fi
  check docker ok
  rm -rf build/test-results/test
  # --rerun-tasks: an UP-TO-DATE test task is a cached verdict, not a judgment of this tree.
  if ./gradlew build --rerun-tasks >"$logdir/gradle.log" 2>&1; then
    check build ok
  else
    check build fail "see $logdir/gradle.log: $(grep -E 'FAILED|error:' "$logdir/gradle.log" | head -5 | tr '\n' ' ')"
  fi
  local fails=0 errs=0 xml
  for xml in build/test-results/test/*.xml; do
    [[ -f "$xml" ]] || continue
    local head
    head="$(grep -m1 '<testsuite ' "$xml")"
    tests_total=$((tests_total + $(sed -E 's/.* tests="([0-9]+)".*/\1/' <<<"$head")))
    tests_skipped=$((tests_skipped + $(sed -E 's/.* skipped="([0-9]+)".*/\1/' <<<"$head")))
    fails=$((fails + $(sed -E 's/.* failures="([0-9]+)".*/\1/' <<<"$head")))
    errs=$((errs + $(sed -E 's/.* errors="([0-9]+)".*/\1/' <<<"$head")))
  done
  if [[ $tests_total -eq 0 ]]; then
    check tests fail "no test results found"
  elif [[ $((fails + errs)) -gt 0 ]]; then
    check tests fail "failures=$fails errors=$errs of $tests_total"
  elif [[ $tests_skipped -gt 0 ]]; then
    check tests fail "$tests_skipped skipped tests: a skipped test is an unverified test"
  else
    check tests ok "$tests_total passed"
  fi
  local before now deleted
  before="$(count_tests_at "$base")"
  now="$(count_tests_at WORKTREE)"
  deleted="$(git diff --name-only --diff-filter=D "$base" -- src/test | tr '\n' ' ')"
  if [[ -n "$deleted" ]]; then
    check test-count fail "test files deleted: $deleted"
  elif [[ $now -lt $before ]]; then
    check test-count fail "test annotations dropped from $before to $now"
  else
    check test-count ok "$before -> $now"
  fi
}

check_lint() {
  local envfile="$logdir/lint.env"
  # The linter set and options come from the CI workflow itself, so this cannot drift from CI.
  awk '
    /uses: super-linter\/super-linter/ { in_step = 1; next }
    in_step && /^ *env:/ { in_env = 1; match($0, /^ */); ind = RLENGTH; next }
    in_env && /^ *#/ { next }
    in_env && /^ *$/ { next }
    in_env { match($0, /^ */); if (RLENGTH <= ind) exit }
    in_env && /\$\{\{/ { next }
    in_env {
      line = $0; sub(/^ */, "", line); split(line, kv, ": ")
      v = kv[2]; gsub(/"/, "", v); print kv[1] "=" v
    }
  ' .github/workflows/super-linter.yml >"$envfile"
  printf 'RUN_LOCAL=true\nDEFAULT_BRANCH=develop\nVALIDATE_ALL_CODEBASE=true\n' >>"$envfile"
  # Super-Linter lists files through git, so untracked files would escape it. Lint a throwaway
  # snapshot commit of the whole tree (tracked + untracked, minus ignored) in a scratch worktree.
  local index snap tree gitdir
  index="$(mktemp)"
  snap="$(mktemp -d)/snapshot"
  cp "$(git rev-parse --git-dir)/index" "$index"
  GIT_INDEX_FILE="$index" git add -A
  tree="$(GIT_INDEX_FILE="$index" git write-tree)"
  rm -f "$index"
  git worktree add -q --detach "$snap" "$(git commit-tree "$tree" -p HEAD -m judge-snapshot)"
  # A worktree's .git is a pointer into the main checkout's .git, so mount that at its own path.
  gitdir="$(cd "$(git rev-parse --git-common-dir)" && pwd)"
  if docker run --rm --platform linux/amd64 --env-file "$envfile" -v "$snap":/tmp/lint \
    -v "$gitdir":"$gitdir":ro "$LINT_IMAGE" >"$logdir/lint.log" 2>&1; then
    check lint ok "Super-Linter, whole codebase, CI env"
  else
    check lint fail "see $logdir/lint.log: $(grep -o 'Errors found in [A-Z_]*' "$logdir/lint.log" | sort -u | tr '\n' ' ')"
  fi
  git worktree remove --force "$snap"
}

case "$mode" in
full)
  changed=()
  while IFS= read -r f; do changed+=("$f"); done < <(changed_files)
  check_protected
  check_migrations
  check_hygiene
  check_format ${changed[@]+"${changed[@]}"}
  check_build_and_tests
  [[ $lint -eq 1 ]] && check_lint
  ;;
fast)
  for f in ${files[@]+"${files[@]}"}; do
    rel="${f#"$target"/}"
    for p in "${PROTECTED[@]}"; do
      [[ "$rel" == "$p" || "$rel" == "$p"/* ]] && check protected fail "$rel is human-owned"
    done
    case "$rel" in
    *.java) check_format "$rel" ;;
    "$MIGRATIONS"/*) check_migrations ;;
    *.md | *.yml | *.yaml | *.json)
      if "$(prettier_bin)" --check "$rel" >"$logdir/prettier.log" 2>&1; then
        check prettier ok "$rel"
      else
        check prettier fail "run $(prettier_bin) --write $rel"
      fi
      ;;
    esac
  done
  if printf '%s\n' ${files[@]+"${files[@]}"} | grep -q '\.java$'; then
    if ./gradlew compileJava compileTestJava -q >"$logdir/compile.log" 2>&1; then
      check compile ok
    else
      check compile fail "$(grep -E 'error:' "$logdir/compile.log" | head -5 | tr '\n' ' ')"
    fi
  fi
  ;;
*)
  echo "usage: judge.sh full [--target DIR] [--base REF] [--no-lint] | judge.sh fast FILE..." >&2
  exit 2
  ;;
esac

verdict=pass
[[ $failed -gt 0 ]] && verdict=fail
printf 'JUDGE\t%s\tfailed=%d\ttests=%d\tskipped=%d\tlog=%s\n' \
  "$verdict" "$failed" "$tests_total" "$tests_skipped" "$logdir"
[[ $verdict == pass ]]
