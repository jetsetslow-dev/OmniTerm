#!/usr/bin/env bash
# Pins scripts/gradle-with-offline-fallback.sh: dependency/plugin resolution failures
# named in Gradle's "What went wrong" block retry once with --offline; other failures
# never retry -- in particular a failing test whose message contains network words
# (U7-1), and never when the invocation is a test task. A failed offline retry keeps
# the original status. The stub counts invocations so retry counts are asserted.
set -uo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
WORK="$(mktemp -d)"
trap 'rm -rf "$WORK"' EXIT
fail() { echo "test-gradle-offline-fallback: $*" >&2; exit 1; }

cat >"$WORK/gradlew" <<'EOF'
#!/usr/bin/env bash
echo "call $*" >>"$STUB_CALLS"
case " $* " in *" --offline "*) offline=1 ;; *) offline=0 ;; esac
case "$STUB_MODE" in
  flake429)
    if [[ $offline -eq 1 ]]; then echo "BUILD SUCCESSFUL (offline)"; exit 0; fi
    cat >&2 <<'OUT'
FAILURE: Build failed with an exception.
* What went wrong:
Could not resolve all files for configuration ':app:debugCompileClasspath'.
> Could not GET 'https://repo.maven.apache.org/maven2/x.pom'. Received status code 429 from server: Too Many Requests
OUT
    exit 1 ;;
  compile-error)
    echo "Compilation error: unresolved reference" >&2
    exit 7 ;;
  network-always)
    cat >&2 <<'OUT'
* What went wrong:
Could not resolve all files for configuration ':app:debugCompileClasspath'.
> Connection refused
OUT
    exit 1 ;;
  plugin-not-found)
    if [[ $offline -eq 1 ]]; then echo "BUILD SUCCESSFUL (offline)"; exit 0; fi
    cat >&2 <<'OUT'
* What went wrong:
Plugin [id: 'com.example.plugin', version: '1.0'] was not found in any of the following sources:
- Gradle Core Plugins (plugin is not in 'org.gradle' namespace)
OUT
    exit 1 ;;
  test-failure-network-words)
    # U7-1's case: a failing test's message carries "Connection refused". The offline
    # run would pass, so a retry here is exactly the masking being pinned out.
    if [[ $offline -eq 1 ]]; then echo "BUILD SUCCESSFUL (offline)"; exit 0; fi
    cat >&2 <<'OUT'
RouteChangeRecheckRobolectricTest > routeRechecksOnlineState FAILED
    java.lang.AssertionError: expected:<Online> but was:<SSH Error: Connection refused>
> Task :app:testOpenSourceDebugUnitTest FAILED
* What went wrong:
Execution failed for task ':app:testOpenSourceDebugUnitTest'.
> There were failing tests. See the report at: file:///build/test-results/
OUT
    exit 1 ;;
  network-words-outside-resolution)
    if [[ $offline -eq 1 ]]; then echo "BUILD SUCCESSFUL (offline)"; exit 0; fi
    cat >&2 <<'OUT'
* What went wrong:
Execution failed for task ':app:mergeDebugResources'.
> Connection refused writing the merged resources
OUT
    exit 1 ;;
  resolution-with-test-failure)
    if [[ $offline -eq 1 ]]; then echo "BUILD SUCCESSFUL (offline)"; exit 0; fi
    cat >&2 <<'OUT'
> Task :app:testOpenSourceDebugUnitTest FAILED
* What went wrong:
Could not resolve all files for configuration ':app:debugCompileClasspath'.
> There were failing tests. See the report at: file:///build/test-results/
OUT
    exit 1 ;;
  ok)
    echo "BUILD SUCCESSFUL"
    exit 0 ;;
esac
EOF
chmod +x "$WORK/gradlew"
export OMNITERM_GRADLEW="$WORK/gradlew" STUB_CALLS="$WORK/calls"
WRAP="$ROOT/scripts/gradle-with-offline-fallback.sh"

BUILD_TASK=":app:assembleOpenSourceDebug"
TEST_TASK=":app:testOpenSourceDebugUnitTest"

run_case() { # mode, expected_status, expected_calls, task (default: a build task)
  : >"$STUB_CALLS"
  STUB_MODE="$1" "$WRAP" "${4:-$BUILD_TASK}" >/dev/null 2>&1
  local rc=$? calls
  calls="$(grep -c '^call ' "$STUB_CALLS")"
  [[ $rc -eq "$2" ]] || fail "$1 (${4:-$BUILD_TASK}): expected status $2, got $rc"
  [[ $calls -eq "$3" ]] || fail "$1 (${4:-$BUILD_TASK}): expected $3 invocation(s), got $calls"
}

run_case ok 0 1
run_case compile-error 7 1
run_case flake429 0 2
run_case network-always 1 2
run_case plugin-not-found 0 2
# U7-1: a failing test is never rerun, whatever its message says; network words
# outside a resolution failure are not a resolution failure; a log that also
# reports failing tests is never retried, even beside a resolution line.
run_case test-failure-network-words 1 1 "$TEST_TASK"
run_case test-failure-network-words 1 1
run_case network-words-outside-resolution 1 1
run_case resolution-with-test-failure 1 1
# Never around test tasks: even a genuine resolution failure is reported as-is
# when Gradle was asked to run tests.
run_case flake429 1 1 "$TEST_TASK"
run_case flake429 1 1 "connectedOpenSourceDebugAndroidTest"

# The kill switch: a network failure is reported as-is, no offline retry.
: >"$STUB_CALLS"
STUB_MODE=flake429 OMNITERM_GRADLE_NO_OFFLINE_FALLBACK=1 "$WRAP" "$BUILD_TASK" >/dev/null 2>&1
rc=$?
[[ $rc -eq 1 ]] || fail "kill switch: expected status 1, got $rc"
[[ "$(grep -c '^call ' "$STUB_CALLS")" -eq 1 ]] || fail "kill switch: expected 1 invocation"

echo "test-gradle-offline-fallback: offline fallback checks passed"
