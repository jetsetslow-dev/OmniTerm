#!/usr/bin/env bash
set -euo pipefail

ROOT="$(cd "$(dirname "$0")/.." && pwd)"
TMP_DIR="$(mktemp -d)"
trap 'rm -rf -- "$TMP_DIR"' EXIT

FAKE_GRADLEW="$TMP_DIR/gradlew"
INVOCATIONS="$TMP_DIR/invocations"

cat >"$FAKE_GRADLEW" <<'EOF'
#!/usr/bin/env bash
{
  printf '%s\n' '<invocation>'
  printf '%s\n' "$@"
  printf '%s\n' '</invocation>'
} >>"$OMNITERM_GRADLE_INVOCATIONS"
EOF
chmod +x "$FAKE_GRADLEW"

COMMON_EXPECTED="$TMP_DIR/common-expected"
cat >"$COMMON_EXPECTED" <<'EOF'
--no-daemon
--no-build-cache
--no-configuration-cache
--max-workers=4
-Dorg.gradle.jvmargs=-Xmx4g -Dfile.encoding=UTF-8
-Pkotlin.daemon.jvmargs=-Xmx4g
-Domniterm.publishScan=true
-Proborazzi.test.verify=true
EOF

assert_invocation_count() {
  local expected="$1"
  local actual
  actual="$(grep -c '^<invocation>$' "$INVOCATIONS")"
  [[ "$actual" == "$expected" ]] || {
    echo "expected $expected Gradle invocation(s), got $actual" >&2
    exit 1
  }
}

assert_common_args() {
  local invocation="$1"
  local actual="$TMP_DIR/common-actual-$invocation"
  awk -v wanted="$invocation" '
    /^<invocation>$/ { current++; next }
    /^<\/invocation>$/ { next }
    current == wanted && /^--no-daemon$/ { common = 1 }
    current == wanted && common { print }
  ' "$INVOCATIONS" >"$actual"
  diff -u "$COMMON_EXPECTED" "$actual"
}

export OMNITERM_GRADLEW="$FAKE_GRADLEW"
export OMNITERM_GRADLE_INVOCATIONS="$INVOCATIONS"

"$ROOT/scripts/ci-gradle-gate.sh" compile
assert_invocation_count 1
assert_common_args 1
tasks_of() { sed -n '/^<invocation>$/,/^--no-daemon$/p' "$INVOCATIONS" | sed '1d;$d'; }
diff -u <(printf '%s\n' :app:compileOpenSourceDebugJavaWithJavac :app:compilePlayStoreDebugJavaWithJavac \
  :app:compileOpenSourceDebugUnitTestKotlin :app:compilePlayStoreDebugUnitTestKotlin \
  :app:compileOpenSourceDebugAndroidTestKotlin :shared:compileAndroidHostTest) <(tasks_of)

: >"$INVOCATIONS"
"$ROOT/scripts/ci-gradle-gate.sh" test :app:testOpenSourceDebugUnitTest -Pomniterm.testShard=2/3
assert_invocation_count 1
assert_common_args 1
diff -u <(printf '%s\n' :app:testOpenSourceDebugUnitTest -Pomniterm.testShard=2/3 --continue) <(tasks_of)

# Only the classes named, in place of the part's share of all classes.
: >"$INVOCATIONS"
GATE_ONLY="com.example.ATest com.example.BTest" \
  "$ROOT/scripts/ci-gradle-gate.sh" test :app:testOpenSourceDebugUnitTest -Pomniterm.testShard=2/3
assert_invocation_count 1
assert_common_args 1
diff -u <(printf '%s\n' :app:testOpenSourceDebugUnitTest --tests com.example.ATest --tests com.example.BTest --continue) <(tasks_of)
: >"$INVOCATIONS"
if GATE_ONLY=com.example.ATest "$ROOT/scripts/ci-gradle-gate.sh" test :app:lintPlayStoreDebug 2>/dev/null; then
  echo "expected a lint run narrowed to test classes to fail" >&2
  exit 1
fi
[[ ! -s "$INVOCATIONS" ]] || { echo "a refused narrow run started Gradle" >&2; exit 1; }

# Nothing to run is an error, not a pass.
for arguments in "" test everything; do
  : >"$INVOCATIONS"
  # shellcheck disable=SC2086
  if "$ROOT/scripts/ci-gradle-gate.sh" $arguments 2>/dev/null; then
    echo "ci-gradle-gate.sh '$arguments' passed without running anything" >&2; exit 1
  fi
  [[ ! -s "$INVOCATIONS" ]] || { echo "ci-gradle-gate.sh '$arguments' ran Gradle" >&2; exit 1; }
done

grep -Fq './scripts/ci-gradle-gate.sh compile' "$ROOT/.github/workflows/codeql.yml"
grep -Fq '\.github/workflows/(codeql|test-gate)\.yml' "$ROOT/.github/workflows/codeql.yml"

grep -Fq './scripts/ci-gradle-gate.sh test ' "$ROOT/.github/workflows/test-gate.yml"

echo "CI Gradle gate tests passed"
