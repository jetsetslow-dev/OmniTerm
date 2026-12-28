#!/usr/bin/env bash
# Tests scripts/pr-already-tested.sh against a stand-in for gh: it reuses a result only when the
# same files passed every part of the gate.
set -euo pipefail
ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
work="$(mktemp -d)"
trap 'rm -rf "${work:?}"' EXIT
MAIN="$(printf 'a%.0s' {1..40})" HEAD_SHA="$(printf 'b%.0s' {1..40})" TREE="$(printf 'c%.0s' {1..40})"
cat > "$work/gh" <<'STUB'
#!/usr/bin/env bash
set -euo pipefail
for a in "$@"; do case "$a" in repos/*) path="$a" ;; esac; done
jq_filter="${!#}"
case "$path" in
  */pulls) file=pulls ;;
  */check-runs*) file=checks ;;
  */git/commits/a*) file=main ;;
  */git/commits/b*) file=head ;;
  *) exit 1 ;;
esac
[[ "$file" != "${NO_ANSWER:-}" ]] || exit 1
jq -r "$jq_filter" "$STATE/$file.json"
STUB
chmod +x "$work/gh"
reset() {
  STATE="$(mktemp -d "$work/state.XXXXXX")"
  export STATE NO_ANSWER=""
  jq -n --arg m "$MAIN" --arg h "$HEAD_SHA" '[{merged_at:"2026-12-28T00:00:00Z",merge_commit_sha:$m,base:{ref:"main"},head:{sha:$h}}]' > "$STATE/pulls.json"
  jq -n --arg t "$TREE" '{tree:{sha:$t}}' | tee "$STATE/main.json" > "$STATE/head.json"
  { printf '%s\n' "Build & Test" "Validate Room migrations" "Validate release SBOM generation" "Analyze Java/Kotlin"
    sed -n 's/^          - name: /Tests \/ /p' "$ROOT/.github/workflows/test-gate.yml"; } |
    jq -R '{name:., conclusion:"success", app:{slug:"github-actions"}}' |
    jq -s '{check_runs: (. + [{name:"Validate Room migrations", conclusion:"skipped", app:{slug:"github-actions"}}])}' > "$STATE/checks.json"
}
edit() { jq "$2" "$STATE/$1.json" > "$work/new"; mv "$work/new" "$STATE/$1.json"; }
cases=0
expect() { # expect <true|false> <what>
  local out
  out="$(OMNITERM_GH="$work/gh" GITHUB_REPOSITORY=o/r "$ROOT/scripts/pr-already-tested.sh" "$MAIN" 2>"$work/err")"
  [[ "$out" == "reuse=$1" ]] || { echo "test-pr-already-tested: $2: got '$out', wanted reuse=$1" >&2; cat "$work/err" >&2; exit 1; }
  cases=$((cases + 1))
}
reset; expect true "same files, everything passed"
reset; edit head '.tree.sha = "d" * 40'; expect false "other files"
reset; edit pulls '[]'; expect false "a commit without a pull request"
reset; edit pulls '.[0].merged_at = null'; expect false "a pull request that is not merged"
reset; edit pulls '.[0].base.ref = "other"'; expect false "a merge into another branch"
for file in pulls main head checks; do reset; NO_ANSWER="$file"; expect false "no answer for $file"; done
reset; count="$(jq '.check_runs | length' "$STATE/checks.json")"
for ((i = 0; i < count - 1; i++)); do
  for result in '"failure"' '"cancelled"' '"skipped"' null; do
    reset; edit checks ".check_runs[$i].conclusion = $result"; expect false "check $i is $result"
  done
  reset; edit checks "del(.check_runs[$i])"; expect false "check $i is missing"
  reset; edit checks ".check_runs[$i].app.slug = \"other\""; expect false "check $i is another app's"
done
reset; edit checks '.check_runs += [.check_runs[0] | .conclusion = "failure"]'; expect false "one success and one failure"
echo "test-pr-already-tested: $cases cases passed"
