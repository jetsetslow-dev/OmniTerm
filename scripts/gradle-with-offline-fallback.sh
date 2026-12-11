#!/usr/bin/env bash
# Run Gradle, and when dependency/plugin resolution fails for network reasons (Maven
# Central or Plugin Portal rate-limiting/outages: 403/429, transport errors), retry
# once with --offline so the build rides on the dependencies the CI Gradle cache
# already holds instead of dying on resolution. Any other failure (compile, lint,
# tests) is never retried and keeps its own status; if the offline retry also
# fails, the original status is kept so logs show the real cause. Set
# OMNITERM_GRADLE_NO_OFFLINE_FALLBACK=1 to disable (debugging resolution failures).
#   scripts/gradle-with-offline-fallback.sh <gradle args...>
# The command's stderr is folded into its stdout, like scripts/retry-network.sh.
set -uo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
GRADLEW="${OMNITERM_GRADLEW:-$ROOT/gradlew}"

# Resolution/download failures only. Deliberately narrower than "did not succeed":
# a compile error or failing test must never be masked by an offline rerun.
PATTERN='status code 429|status code 403|Too Many Requests|Forbidden|Could not resolve|Could not GET|Could not HEAD|Could not download|Connection reset|Connection refused|Read timed out|Connect timed out|PKIX path building failed|Premature end of Content-Length|Repository .* is disabled due to earlier error'

log="$(mktemp)"
trap 'rm -f "$log"' EXIT

run() {
  "$GRADLEW" "$@" 2>&1 | tee "$log"
  return ${PIPESTATUS[0]}
}

run "$@"
status=$?
[[ $status -eq 0 ]] && exit 0

case " $* " in *" --offline "*) exit "$status" ;; esac
if [[ "${OMNITERM_GRADLE_NO_OFFLINE_FALLBACK:-}" == 1 ]] || ! grep -qE "$PATTERN" "$log"; then
  exit "$status"
fi

echo "gradle-with-offline-fallback: network resolution failure; retrying with --offline (cached dependencies)" >&2
run "$@" --offline
offline_status=$?
if [[ $offline_status -eq 0 ]]; then
  echo "gradle-with-offline-fallback: offline retry succeeded" >&2
  exit 0
fi
echo "gradle-with-offline-fallback: offline retry also failed (status $offline_status); keeping original status $status" >&2
exit "$status"
