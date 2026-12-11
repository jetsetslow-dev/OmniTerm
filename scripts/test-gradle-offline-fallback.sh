#!/usr/bin/env bash
# Pins scripts/gradle-with-offline-fallback.sh: network resolution failures retry once
# with --offline; other failures never retry; a failed offline retry keeps the
# original status. The stub counts invocations so retry counts are asserted, not assumed.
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
    echo "Could not GET 'https://repo.maven.apache.org/maven2/x.pom'. Received status code 429 from server: Too Many Requests" >&2
    exit 1 ;;
  compile-error)
    echo "Compilation error: unresolved reference" >&2
    exit 7 ;;
  network-always)
    echo "Could not resolve all files for configuration ':app:debugCompileClasspath'." >&2
    exit 1 ;;
  ok)
    echo "BUILD SUCCESSFUL"
    exit 0 ;;
esac
EOF
chmod +x "$WORK/gradlew"
export OMNITERM_GRADLEW="$WORK/gradlew" STUB_CALLS="$WORK/calls"
WRAP="$ROOT/scripts/gradle-with-offline-fallback.sh"

run_case() { # mode, expected_status, expected_calls
  : >"$STUB_CALLS"
  STUB_MODE="$1" "$WRAP" testTask >/dev/null 2>&1
  local rc=$? calls
  calls="$(grep -c '^call ' "$STUB_CALLS")"
  [[ $rc -eq "$2" ]] || fail "$1: expected status $2, got $rc"
  [[ $calls -eq "$3" ]] || fail "$1: expected $3 invocation(s), got $calls"
}

run_case ok 0 1
run_case compile-error 7 1
run_case flake429 0 2
run_case network-always 1 2

# The kill switch: a network failure is reported as-is, no offline retry.
: >"$STUB_CALLS"
STUB_MODE=flake429 OMNITERM_GRADLE_NO_OFFLINE_FALLBACK=1 "$WRAP" testTask >/dev/null 2>&1
rc=$?
[[ $rc -eq 1 ]] || fail "kill switch: expected status 1, got $rc"
[[ "$(grep -c '^call ' "$STUB_CALLS")" -eq 1 ]] || fail "kill switch: expected 1 invocation"

echo "test-gradle-offline-fallback: offline fallback checks passed"
