#!/usr/bin/env bash
set -euo pipefail

ROOT="$(cd "$(dirname "$0")/.." && pwd)"
GRADLEW="${OMNITERM_GRADLEW:-$ROOT/gradlew}"

# CodeQL instrumentation and Compose/Kotlin compilation need more compiler headroom than the
# environment-neutral defaults in gradle.properties. Keep these limits CI-local: 4 GiB for Gradle
# and the Kotlin daemon still leaves ample space for CodeQL on a standard 16 GiB hosted runner.
#
# --max-workers matches the runner's vCPU count. This repository is public, and since 2023-12-01
# GitHub's standard Linux runners for public repositories are 4 vCPU / 16 GiB (private repos stay
# at 2 vCPU / 8 GiB). The previous value of 2 predated that change and left half the CPU idle.
# scripts/test-ci-gradle-gate.sh asserts this exact argument list, and scripts/local-pr-check.sh
# mirrors it — change all three together.
COMMON_ARGS=(
  --no-daemon
  --no-build-cache
  --no-configuration-cache
  --max-workers=4
  "-Dorg.gradle.jvmargs=-Xmx4g -Dfile.encoding=UTF-8"
  -Pkotlin.daemon.jvmargs=-Xmx4g
  -Domniterm.publishScan=true
  -Proborazzi.test.verify=true
)

run_gradle() {
  # Offline fallback on dependency-resolution failures (Maven Central / Plugin Portal
  # rate-limit waves): retry once from the restored Gradle cache instead of dying.
  # Build tasks only -- never around test tasks (U7-1): the test/lint gate below runs
  # Gradle directly, so a failing test can never be masked by an offline rerun.
  "$ROOT/scripts/gradle-with-offline-fallback.sh" "$@" "${COMMON_ARGS[@]}"
}

run_gradle_direct() {
  "$GRADLEW" "$@" "${COMMON_ARGS[@]}"
}

case "${1:-}" in
  compile)
    # Deliberately identical on pull requests and main. CodeQL needs uncached compiler execution
    # for both variants so its extractor observes all sources. The tests' too: alert 39 sat in test
    # code on main for six days, because only main's run compiled the tests. Packaging the APKs adds
    # nothing for the extractor; test-gate.yml does it.
    run_gradle \
      :app:compileOpenSourceDebugJavaWithJavac \
      :app:compilePlayStoreDebugJavaWithJavac \
      :app:compileOpenSourceDebugUnitTestKotlin \
      :app:compilePlayStoreDebugUnitTestKotlin \
      :app:compileOpenSourceDebugAndroidTestKotlin \
      :shared:compileAndroidHostTest
    ;;
  test)
    # The unit tests and lint, in the parts .github/workflows/test-gate.yml hands out.
    shift
    [[ $# -gt 0 ]] || { echo "ci-gradle-gate.sh test: name the tasks to run" >&2; exit 2; }
    # GATE_ONLY names the only test classes this part has to run (scripts/already-passed.py): they
    # replace its share of all classes, which may not hold them.
    if [[ -n "${GATE_ONLY:-}" ]]; then
      [[ "$1" == :app:test*UnitTest && $# -eq 2 && "$2" == -Pomniterm.testShard=* ]] ||
        { echo "ci-gradle-gate.sh test: GATE_ONLY is for one part of the unit tests" >&2; exit 2; }
      set -- "$1"
      for class in $GATE_ONLY; do set -- "$@" --tests "$class"; done
    fi
    # A failure does not hold back the part's other tasks: one run shows everything that is wrong.
    run_gradle_direct "$@" --continue
    ;;
  *)
    echo "usage: ci-gradle-gate.sh compile | test <gradle task or argument>..." >&2
    exit 2
    ;;
esac
