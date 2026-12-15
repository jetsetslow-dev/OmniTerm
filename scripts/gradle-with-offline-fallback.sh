#!/usr/bin/env bash
# Run Gradle, and when dependency/plugin resolution fails (Maven Central or Plugin
# Portal rate-limiting/outages), retry once with --offline so the build rides on the
# dependencies the CI Gradle cache already holds instead of dying on resolution.
#
# The retry is deliberately narrow (U7-1): it fires only when Gradle's own
# "* What went wrong:" block names a resolution failure (see RESOLUTION_PATTERN).
# Network words anywhere else in the log -- a failing test's message and stack trace
# are in that log (testLogging.exceptionFormat = FULL) -- never qualify, a log that
# reports failing tests is never retried, and an invocation that runs tests is never
# retried at all: a repeat must never get a second chance. Any other failure
# (compile, lint, tests) keeps its own status; if the offline retry also fails, the
# original status is kept so logs show the real cause. Set
# OMNITERM_GRADLE_NO_OFFLINE_FALLBACK=1 to disable (debugging resolution failures).
#   scripts/gradle-with-offline-fallback.sh <gradle args...>
# The command's stderr is folded into its stdout, like scripts/retry-network.sh.
set -uo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
GRADLEW="${OMNITERM_GRADLEW:-$ROOT/gradlew}"

# Resolution failures as Gradle names them in its "What went wrong" block. Matched
# against that block only, never the whole log: the same words in a test failure's
# message ("Connection refused", "Forbidden", ...) must not qualify.
RESOLUTION_PATTERN='Could not resolve all (files|dependencies|artifacts) for configuration|Plugin \[id: [^]]*\] was not found|Could not resolve plugin artifact|Could not (download|GET|HEAD) '

# A log reporting failing tests is a test result, never a resolution failure to
# ride out offline -- even beside a resolution line.
TEST_FAILURE_PATTERN='There were failing tests|> Task :[^[:space:]]*(test|Test)[^[:space:]]* FAILED'

log="$(mktemp)"
trap 'rm -f "$log"' EXIT

run() {
  "$GRADLEW" "$@" 2>&1 | tee "$log"
  return ${PIPESTATUS[0]}
}

# True when any argument names a task that executes tests (unit, host or connected).
# Compiling test sources (:app:compile...UnitTestSources) is not executing them.
is_test_task_arg() {
  local arg="$1"
  [[ "$arg" =~ (^|:)test([A-Z0-9]|$) ]] && return 0
  [[ "$arg" =~ (UnitTest|AndroidTest)$ ]] && return 0
  return 1
}

run "$@"
status=$?
[[ $status -eq 0 ]] && exit 0

case " $* " in *" --offline "*) exit "$status" ;; esac
[[ "${OMNITERM_GRADLE_NO_OFFLINE_FALLBACK:-}" == 1 ]] && exit "$status"

for arg in "$@"; do
  if is_test_task_arg "$arg"; then
    echo "gradle-with-offline-fallback: test task '$arg'; not retrying offline" >&2
    exit "$status"
  fi
done

if grep -qE "$TEST_FAILURE_PATTERN" "$log"; then
  exit "$status"
fi

# Only Gradle's "What went wrong" block decides: from its heading to the next
# "* ..." heading (Try / Get more help / Run with). No block, no retry.
block="$(awk '/^\* What went wrong:/ { in_block = 1; next } in_block && /^\* / { exit } in_block { print }' "$log")"
if [[ -z "$block" ]] || ! grep -qE "$RESOLUTION_PATTERN" <<<"$block"; then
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
