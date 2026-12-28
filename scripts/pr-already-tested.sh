#!/usr/bin/env bash
# Prints reuse=true when the pull request that became this main commit already passed the whole gate
# on exactly this code, reuse=false (and why, on stderr) in every other case, errors included.
#
#   scripts/pr-already-tested.sh <main commit>      needs GH_TOKEN and GITHUB_REPOSITORY
#
# main accepts only branches that are up to date with it, so the squashed commit normally holds the
# same files as the pull request's last commit. Git names a set of files by its tree id: the same
# tree id is the same code, byte for byte, workflows and build scripts included. Running the same
# tests on it again took main 50 minutes per merge and could say nothing new (2026-12-28). Only test
# results are reused. The signed files are always built from main itself, never taken from a pull
# request, whose build runs code nobody has reviewed yet.
set -euo pipefail

SHA="${1:?usage: pr-already-tested.sh <main commit>}"
GH="${OMNITERM_GH:-gh}"
REPO="repos/${GITHUB_REPOSITORY:?}"

no() { echo "Running the gate here: $1" >&2; echo "reuse=false"; exit 0; }
api() { "$GH" api "$@" 2>/dev/null; }

head="$(api "$REPO/commits/$SHA/pulls" --jq "[.[] | select(.merged_at != null and .merge_commit_sha == \"$SHA\" and .base.ref == \"main\")] | if length == 1 then .[0].head.sha else empty end")" ||
  no "GitHub did not say which pull request this commit came from"
[[ "$head" =~ ^[0-9a-f]{40}$ ]] || no "this commit is not one merged pull request"
main_tree="$(api "$REPO/git/commits/$SHA" --jq .tree.sha)" || no "GitHub did not give the commit's tree"
head_tree="$(api "$REPO/git/commits/$head" --jq .tree.sha)" || no "GitHub did not give the pull request's tree"
[[ "$main_tree" =~ ^[0-9a-f]{40}$ && "$main_tree" == "$head_tree" ]] ||
  no "main's files differ from the pull request's last commit"
checks="$(api --paginate "$REPO/commits/$head/check-runs?filter=latest&per_page=100" \
  --jq '.check_runs[] | select(.app.slug == "github-actions") | [.name, (.conclusion // "running")] | @tsv')" ||
  no "GitHub did not give the pull request's checks"

# A check that ran and passed: at least one success under that name, and nothing but success and the
# skipped twin that reports for changes with nothing to build.
passed() {
  awk -F '\t' -v name="$1" '
    $1 == name && $2 == "success" { ok = 1 }
    $1 == name && $2 != "success" && $2 != "skipped" { bad = 1 }
    END { exit !(ok && !bad) }' <<<"$checks"
}
for name in "Build & Test" "Validate Room migrations" "Validate release SBOM generation" "Analyze Java/Kotlin"; do
  passed "$name" || no "the pull request's '$name' did not pass"
done
# Build & Test also passes when nothing build-affecting changed. Then no test ran on this code, so
# every part of the gate must have passed under its own name.
parts="$(sed -n 's/^          - name: //p' "$(dirname "${BASH_SOURCE[0]}")/../.github/workflows/test-gate.yml")"
[[ -n "$parts" ]] || no "test-gate.yml names no parts"
while IFS= read -r part; do
  passed "Tests / $part" || no "the pull request did not run 'Tests / $part'"
done <<<"$parts"
echo "The pull request's commit $head has the same files (tree $main_tree) and passed the whole gate" >&2
echo "reuse=true"
