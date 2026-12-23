#!/usr/bin/env bash
# Seven days after a loop result lands on develop, count what had to be undone or redone.
#
#   week-check.sh <merged-commit>...
#
# For each merged commit: "reverted" if a later develop commit says "This reverts commit <sha>",
# and "rework" for each later commit within 7 days whose subject starts with fix and that touches
# a file the merged commit touched. Prints one TSV row per commit; paste them into results.tsv
# notes, or compare across arms.
set -uo pipefail
git fetch -q origin develop
printf 'commit\tmerged\treverted\trework_commits\trework_subjects\n'
for sha in "$@"; do
  full="$(git rev-parse --verify -q "$sha^{commit}")" || {
    printf '%s\tunknown commit\t-\t-\t-\n' "$sha"
    continue
  }
  when="$(git show -s --format=%cI "$full")"
  until="$(date -j -v+7d -f '%Y-%m-%dT%H:%M:%S' "${when%[+-]*}" +%Y-%m-%dT%H:%M:%S 2>/dev/null || echo now)"
  reverted=no
  subject="$(git show -s --format=%s "$full")"
  # Match the SHA, or the subject: a rebase changes the SHA a revert message names.
  git log origin/develop --since="$when" --until="$until" --format='%h %B' |
    grep -qF -e "This reverts commit $full" -e "Revert \"$subject\"" && reverted=yes
  files=()
  while IFS= read -r f; do files+=("$f"); done < <(git show --name-only --format= "$full")
  rework="$(git log origin/develop --since="$when" --until="$until" --format='%h %s' -- ${files[@]+"${files[@]}"} |
    grep -E '^[0-9a-f]+ fix' | grep -v "^${full:0:7}")"
  count="$(grep -c . <<<"$rework")"
  printf '%s\t%s\t%s\t%s\t%s\n' "${full:0:7}" "${when%T*}" "$reverted" "$count" "$(tr '\n' ';' <<<"$rework")"
done
