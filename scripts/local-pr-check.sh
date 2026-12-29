#!/usr/bin/env bash
# The local gate before a push. CI on GitHub runs lint, the unit tests, their repeats, the API 29
# migration test, the release SBOMs, the scans and CodeQL on every pull request; this runs what CI
# cannot, cheapest first, and only what the change touches (AGENTS.md, "Validate before publishing"):
#
#   ./scripts/local-pr-check.sh [--base REF] [--fresh] [--no-suites] [--plan]
#     1. secrets   git diff --check, the secret scan and its self-test            always
#        docs      relative links in the Markdown pages                           always
#        scripts   the repository scripts' self-tests and the workflow guards
#        allowlist the Actions allowlist (repository settings, read live)         always
#        duplicates  a new copied block in the app
#        tunnel    the Go tunnel library's tests and the Go modules' licences
#     2. vulnerabilities  GitHub's advisories on both release graphs, the Go modules and packages
#                  and the Actions, then govulncheck; blocking                    always
#     3. updates   what Dependabot would propose; REPORT ONLY, written for the
#                  dependency lane, never a failure                                always
#     4. device    compile, then every instrumentation test on the API 34+ device ANDROID_SERIAL
#                  names (CI runs only the data-layer tests, on API 29)
#     5. suites    the fixture suites the changed paths need (scripts/device-suites.toml), through
#                  scripts/device-sweep.sh on the same device
#        crash-smoke  scripts/crash-smoke.sh on the same device when the change touches an area
#                  with screens: fixed monkey seeds, rotation, font scale, process death; fails on
#                  any FATAL exception or ANR. Last, so that nothing it or monkey does to the device
#                  can reach another suite. Skipped, with a note, until the script is on the branch
#   Steps marked "always" run every time. Each other step runs only when its inputs differ from the
#   merge base with REF (default origin/main) and have changed since it last passed here, so after
#   a passing run a fix reruns only what it touches; a suite reruns only when a path it covers, or
#   the build, changed since it passed. Anything that builds the app (Gradle files, the version
#   catalog, tunnel/go.mod and go.sum) is an input of every step that builds. The record of passes
#   lives in $(git rev-parse --git-path omniterm-gate), never committed. Nothing can skip step 2.
#   --fresh ignores earlier passes; --no-suites leaves step 5 out (say so in the pull request);
#   --plan prints what would run and why, and runs nothing.
#   On a machine several people or agents share, OMNITERM_MACHINE_LOCK (a lock command: `status`
#   prints "held by <owner> for ..." first while held, `try <owner>` exits 0 once the lock is the
#   owner's, `release <owner>` gives it back) and OMNITERM_MACHINE_LOCK_OWNER make the gate run under
#   that lock: one the owner already holds is used and left held; a free one is taken before the
#   first step and released when the gate ends, however it ends; a busy one stops it before anything.
#
#   ./scripts/local-pr-check.sh --full
#     everything, nothing skipped: the update check first and blocking, the checks above, the unit
#     tests and lint, the changed test classes five more times on one processor, the forced-refresh
#     dependency verification, the release build CI's release workflow makes, and CodeQL. For main,
#     a release, or anyone who wants it; no longer needed for each push.
set -euo pipefail

# A signal ignored on entry cannot be trapped, so under nohup the SIGHUP trap below would never
# run: stop here and say so instead.
if [[ "$(trap -p HUP)" == "trap -- '' SIGHUP" ]]; then
  echo "SIGHUP is ignored (nohup does that), so it cannot be trapped: run under setsid instead." >&2
  exit 2
fi

ROOT="$(cd "$(dirname "$0")/.." && pwd)"
cd "$ROOT"

# GitHub's runners use the C.UTF-8 locale. A desktop locale such as en_US.UTF-8 sorts and compares
# text differently, which once let a check pass here and fail in CI, so the gate runs in CI's.
export LC_ALL=C.UTF-8

usage() { sed -n '2,42p' "$0" | sed 's/^# \{0,1\}//' >&2; exit 2; }
MODE=push PLAN=false FRESH=false SUITES=true
BASE="${OMNITERM_BASE_REF:-origin/main}"
while [[ $# -gt 0 ]]; do
  case "$1" in
    --full) MODE=full; shift ;;
    --plan) PLAN=true; shift ;;
    --fresh) FRESH=true; shift ;;
    --no-suites) SUITES=false; shift ;;
    --base) [[ $# -ge 2 ]] || usage; BASE="$2"; shift 2 ;;
    --quick)
      echo "--quick is gone: the default run is now the lean push gate (see --help)." >&2
      exit 2 ;;
    -h|--help) usage ;;
    *) usage ;;
  esac
done

# The steps, in order. ALWAYS lists the ones no record, flag or unchanged input may skip; the
# vulnerability scans are among them (scripts/test-local-pr-check.sh fails if they are not).
STEPS=(secrets docs scripts allowlist duplicates tunnel vulnerabilities updates device suites crash-smoke)
ALWAYS=(secrets docs allowlist vulnerabilities updates)
FULL_STEPS=(updates secrets docs scripts allowlist duplicates tunnel unit-lint repeats metadata
  vulnerabilities device suites crash-smoke release codeql)
# The crash smoke: a script suite in scripts/device-suites.toml that every area with screens lists.
CRASH_SMOKE=scripts/crash-smoke.sh CRASH_SUITE=crash-smoke

# What builds the app. Every step that builds or installs it takes these as inputs too.
BUILD_LOGIC='gradle/** *.gradle.kts **/*.gradle.kts gradle.properties gradlew gradlew.bat app/proguard-rules.pro tunnel/go.mod tunnel/go.sum'
declare -A INPUTS=(
  [scripts]='scripts/** .github/** app/src/androidTest/** gradle/libs.versions.toml *.gradle.kts **/*.gradle.kts'
  [duplicates]='app/src/main/java/** app/src/playStore/java/** app/src/openSource/java/** benchmark/src/** scripts/check-duplicates.py scripts/duplicate-code-baseline.json'
  [tunnel]='tunnel/** scripts/test-tunnel.sh scripts/go-toolchain.sh scripts/retry-network.sh scripts/check-licenses.py .github/workflows/dependency-review.yml'
  [device]="app/** !app/src/test/** !app/src/testOpenSource/** !app/src/testPlayStore/** tunnel/** !tunnel/tools/** scripts/build-tunnel.sh scripts/go-toolchain.sh scripts/check-tunnel-seam.py $BUILD_LOGIC"
  [sboms]="$BUILD_LOGIC scripts/generate-release-sboms.sh scripts/verify-native-sbom-baselines.py"
)

GIT_STATE="$(git rev-parse --git-path omniterm-gate)"
STATE="${OMNITERM_GATE_STATE:-$GIT_STATE}"
mkdir -p "$STATE"
UPDATES_REPORT="$STATE/dependency-updates.txt"
SCOPE=(python3 -I -B "$ROOT/scripts/change-scope.py")
export OMNITERM_GATE_SNAPSHOT="$STATE/run-snapshot.json"
rm -f "$OMNITERM_GATE_SNAPSHOT"
"${SCOPE[@]}" snapshot "$OMNITERM_GATE_SNAPSHOT"
FROM="$(git merge-base "$BASE" HEAD 2>/dev/null || git rev-parse --verify "$BASE^{commit}")"

GRADLE_ARGS=(
  --no-daemon
  --no-configuration-cache
  -Pomniterm.lowResourceBuild=false
  # Screenshot tests compare against their committed pictures, as PR Check does; without it they
  # draw and check nothing (scripts/test-workflow-guards.sh keeps both sides passing it).
  -Proborazzi.test.verify=true
)
OS_NAME="$(uname -s)" ARCH_NAME="$(uname -m)"
if [[ "$OS_NAME" == Linux && ( "$ARCH_NAME" == aarch64 || "$ARCH_NAME" == arm64 ) ]]; then
  # A Raspberry Pi-class host's memory. build.gradle.kts excludes the Robolectric classes whose
  # native runtime Linux ARM64 lacks; x86_64 CI runs them.
  GRADLE_ARGS+=(--max-workers=2 "-Dorg.gradle.jvmargs=-Xmx2g -Dfile.encoding=UTF-8")
else
  # The hosted runners' shape (scripts/ci-gradle-gate.sh): 4 workers and 4 GiB.
  GRADLE_ARGS+=(--max-workers=4 "-Dorg.gradle.jvmargs=-Xmx4g -Dfile.encoding=UTF-8")
fi

is_always() { [[ " ${ALWAYS[*]} " == *" $1 "* ]]; }
globs() { local -a g; read -r -a g <<<"${INPUTS[$1]}"; printf '%s\n' "${g[@]}"; }
decide() { # decide <step>: "run<TAB>why" or "skip<TAB>why"
  local -a g fresh=()
  mapfile -t g < <(globs "$1")
  [[ "$FRESH" == false ]] || fresh=(--fresh)
  "${SCOPE[@]}" step decide "$1" --state "$STATE" --base "$BASE" ${fresh[@]+"${fresh[@]}"} -- "${g[@]}"
}
record() {
  local -a g
  mapfile -t g < <(globs "$1")
  "${SCOPE[@]}" step record "$1" --state "$STATE" -- "${g[@]}"
}

# The debug keystore: the repository's stable one when it has it, so the test device keeps one
# signature across runs; android-pr-check.yml always makes a throwaway one, as CI runs untrusted
# code and never reinstalls on a device.
CREATED_THROWAWAY_KEYSTORE=false
ensure_keystore() {
  [[ -f "$ROOT/debug.keystore" ]] && return
  umask 077
  if [[ -f "$ROOT/debug.keystore.base64" ]]; then
    base64 -d "$ROOT/debug.keystore.base64" >"$ROOT/debug.keystore"
  else
    keytool -genkeypair -keystore "$ROOT/debug.keystore" -storepass android -keypass android \
      -alias androiddebugkey -dname CN=Android-Debug -keyalg RSA -keysize 2048 -validity 1 >/dev/null 2>&1
    CREATED_THROWAWAY_KEYSTORE=true
  fi
}

# --- Steps. Each runs as a plain command under set -e, so any command that fails stops the gate
# there and the summary marks the step FAILED. A step that cannot run here (no device) sets NOT_RUN
# and returns; it is not recorded as passed. One with nothing to do sets SKIPPED. NOTE is what the
# summary says about it.
NOTE="" NOT_RUN=false SKIPPED=false

step_secrets() {
  git diff --check "$FROM"
  ./scripts/test-secret-scan.sh
  ./scripts/secret-scan.sh
}

step_docs() {
  python3 -I -B ./scripts/check-doc-links.py
}

step_scripts() {
  ./scripts/test-check-duplicates.sh
  ./scripts/test-repeat-changed-tests.sh
  python3 -B ./scripts/test-check-dependency-updates.py
  python3 -I -B ./scripts/test-check-licenses.py
  # The vulnerability checks' rules: unrated advisories fail, low ones warn, govulncheck fails only on
  # code the library can call, and the exceptions file's rules (each shown failing).
  python3 -I -B ./scripts/test-vulnerability-checks.py
  python3 -I -B ./scripts/test-check-dependency-advisories.py
  python3 -I -B ./scripts/test-check-go-vulnerabilities.py
  # Scorecard's Dockerfile rule: base images pinned by digest, one digest per image.
  python3 -I -B ./scripts/test-check-pinned-images.py
  python3 -I -B ./scripts/check-pinned-images.py
  # Workflow wiring that only shows on GitHub, and this gate's own: step 2 always runs.
  ./scripts/test-workflow-guards.sh
  ./scripts/test-local-pr-check.sh
  ./scripts/test-change-detectors.sh
  ./scripts/test-release-version.sh
  ./scripts/test-ci-gradle-gate.sh
  python3 -I -B ./scripts/test-already-passed.py
  python3 -I -B ./scripts/test-app-changed.py
  python3 -I -B ./scripts/test-restart-unstarted-jobs.py
  ./scripts/test-pr-already-tested.sh
  ./scripts/test-retry-network.sh
  ./scripts/test-wait-for-rekor.sh
  ./scripts/test-ensure-ndk.sh
  ./scripts/test-gradle-offline-fallback.sh
  ./scripts/test-generate-release-sboms.sh
  python3 -I -B ./scripts/test-check-tunnel-seam.py
  python3 -I -B ./scripts/test-verify-release-apks.py
  python3 -I -B ./scripts/test-verify-new-checksums.py
  python3 -I -B ./scripts/test-check-doc-links.py
  # The path-to-suite map: its own rules, and the suites and libraries it names.
  python3 -I -B ./scripts/test-change-scope.py
  python3 -I -B ./scripts/change-scope.py check
  ./scripts/test-device-sweep.sh
}

step_allowlist() {
  # A third-party action outside the repository's Actions allowlist makes GitHub refuse to start the
  # workflow: no check run exists and a required check never reports. CI's token cannot read that
  # setting, so only this can; it fails as "not checked" when it cannot ask unless explicitly
  # opted out (OMNITERM_ACTIONS_ALLOWLIST_OPT_OUT=not-checked).
  python3 ./scripts/check-actions-allowlist.py
}

step_duplicates() {
  # A copy-pasted block is extracted into shared code instead; CI runs the same check.
  python3 ./scripts/check-duplicates.py --baseline scripts/duplicate-code-baseline.json \
    app/src/main/java app/src/playStore/java app/src/openSource/java benchmark/src
}

step_tunnel() {
  # gofmt, vet and the handshake tests (PR Check runs them too), the network retry the tunnel build
  # uses, and Dependency review's licence policy on both Go modules.
  ./scripts/test-tunnel.sh
  (eval "$(./scripts/go-toolchain.sh)" && python3 -I ./scripts/check-licenses.py &&
    python3 -I ./scripts/check-licenses.py --module tunnel/tools)
}

# The release graphs' SBOMs live in build/, which every gate run shares whatever its state and which
# a clean removes. So the files they were built from are recorded next to them, in SBOM_STATE, and
# they are reused only when that record shows what resolves them unchanged since. With no record
# they are rebuilt, even when nothing differs from the base: files on disk may come from other ones.
SBOM_STATE="$ROOT/build/omniterm-gate-sboms"
decide_sboms() {
  local -a g fresh=()
  mapfile -t g < <(globs sboms)
  [[ "$FRESH" == false ]] || fresh=(--fresh)
  "${SCOPE[@]}" step decide sboms --state "$SBOM_STATE" ${fresh[@]+"${fresh[@]}"} -- "${g[@]}"
}
record_sboms() {
  local -a g
  mapfile -t g < <(globs sboms)
  "${SCOPE[@]}" step record sboms --state "$SBOM_STATE" -- "${g[@]}"
}
BOMS_BUILT=false
step_vulnerabilities() {
  # The SBOMs are rebuilt only when what resolves them changed since they were built (above); the
  # scans themselves run on every gate, as advisories are published every day.
  local decision why
  IFS=$'\t' read -r decision why < <(decide_sboms)
  if [[ "$BOMS_BUILT" == false && ( "$decision" == run ||
        ! -s build/reports/cyclonedx/playStoreReleaseRuntimeClasspath.bom.json ||
        ! -s build/reports/cyclonedx/openSourceReleaseRuntimeClasspath.bom.json ) ]]; then
    ./scripts/generate-release-sboms.sh "${GRADLE_ARGS[@]}"
    record_sboms
    NOTE="release graphs built"
  else
    NOTE="release graphs reused ($why)"
  fi
  # GitHub's advisory database on both release graphs, the Go modules and the packages the tunnel
  # library compiles in, and the pinned Actions; then govulncheck on what the library can call.
  # Moderate and above fail, and so do unrated advisories; low ones warn. Only an entry in
  # .github/vulnerability-exceptions.toml, under its rules, lets a finding pass.
  (eval "$(./scripts/go-toolchain.sh)" &&
    python3 -I ./scripts/check-dependency-advisories.py \
      --cyclonedx build/reports/cyclonedx/playStoreReleaseRuntimeClasspath.bom.json \
      --cyclonedx build/reports/cyclonedx/openSourceReleaseRuntimeClasspath.bom.json \
      --go-mod tunnel/go.mod \
      --go-package tunnel \
      --actions .github &&
    python3 -I ./scripts/check-go-vulnerabilities.py)
}

# The update check needs only the network, so the push gate starts it at once and reads it at its
# step. It reports: the list goes to the dependency lane (UPDATES_REPORT), and nothing fails.
UPDATES_LOG="$STATE/updates.log"
UPDATES_PID=""
start_update_report() {
  python3 ./scripts/check-dependency-updates.py --report "$UPDATES_REPORT" >"$UPDATES_LOG" 2>&1 &
  UPDATES_PID=$!
}
step_updates() {
  if [[ "$MODE" == full ]]; then
    # --full keeps the old rule: an update Dependabot would propose fails it, in seconds.
    python3 ./scripts/check-dependency-updates.py
    return
  fi
  if [[ -n "$UPDATES_PID" ]] && wait "$UPDATES_PID"; then
    cat "$UPDATES_LOG"
    NOTE="report: $(grep -vc '^#' "$UPDATES_REPORT" || true) update(s), in ${UPDATES_REPORT#"$ROOT"/}"
  else
    cat "$UPDATES_LOG" 2>/dev/null || true
    echo "warning: the update check did not finish; it only reports, so the gate goes on." >&2
    NOTE="report: the check did not finish (see above)"
  fi
  return 0
}

DEVICE_BUILT=false DEVICE_OK=false
device_ready() { # DEVICE_OK=true: ANDROID_SERIAL names a ready API 34+ device. Fails when it names
  # none, or none is named while devices are attached; NOT_RUN when there is no device at all.
  DEVICE_OK=false
  if ! command -v adb >/dev/null 2>&1; then
    NOTE="no adb here; PR CI runs only the API 29 data-layer tests" NOT_RUN=true
    return 0
  fi
  local ready api
  ready="$(adb devices | awk 'NR > 1 && $2 == "device" { print $1 }')"
  if [[ -z "${ANDROID_SERIAL:-}" ]]; then
    if [[ -z "$ready" ]]; then
      NOTE="no device attached; PR CI runs only the API 29 data-layer tests" NOT_RUN=true
      return 0
    fi
    echo "Set ANDROID_SERIAL to the device the gate may use; it never picks one (attached: $(echo $ready))." >&2
    return 1
  fi
  if ! grep -qx -- "$ANDROID_SERIAL" <<<"$ready"; then
    echo "ANDROID_SERIAL=$ANDROID_SERIAL is not attached and ready (adb devices)." >&2
    return 1
  fi
  api="$(adb -s "$ANDROID_SERIAL" shell getprop ro.build.version.sdk | tr -d '\r')"
  if [[ ! "$api" =~ ^[0-9]+$ || "$api" -lt 34 ]]; then
    echo "$ANDROID_SERIAL runs API $api; the gate's device tests need API 34 or later (35 is the target)." >&2
    return 1
  fi
  DEVICE_API="$api"
  ./scripts/device-sweep.sh --prepare >/dev/null
  DEVICE_OK=true
}

step_device() {
  local rc=0
  device_ready
  [[ "$DEVICE_OK" == true ]] || return 0
  ensure_keystore
  # Every instrumentation test, not just the data layer: a screen that crashes on first open passes
  # every JVM test. The E2e suites skip themselves here (no opt-in); step 5 runs the ones needed.
  # ANDROID_SERIAL alone picks the device: AGP 9.5's --serial option fails on a device it matches
  # (UnsupportedOperationException: it removes the serial from Gradle's read-only list).
  ANDROID_SERIAL="$ANDROID_SERIAL" ./gradlew connectedOpenSourceDebugAndroidTest "${GRADLE_ARGS[@]}" || rc=$?
  DEVICE_BUILT=true
  # Report the counts whenever the XMLs exist, failed or not (U7-14): a failed device
  # step's summary must still say how many tests ran and failed.
  if [[ -d app/build/outputs/androidTest-results/connected ]] &&
    find app/build/outputs/androidTest-results/connected -name 'TEST-*.xml' -type f | grep -q .; then
    NOTE="$ANDROID_SERIAL, API $DEVICE_API: $(python3 -I - <<'PY'
import pathlib, xml.etree.ElementTree as ET
tests = skipped = failed = 0
for f in pathlib.Path("app/build/outputs/androidTest-results/connected").rglob("TEST-*.xml"):
    r = ET.parse(f).getroot()
    tests += int(r.get("tests", 0)); skipped += int(r.get("skipped", 0))
    failed += int(r.get("failures", 0)) + int(r.get("errors", 0))
print(f"{tests} tests, {tests - skipped - failed} passed, {skipped} skipped (E2e suites without their opt-in), {failed} failed")
PY
)"
  fi
  [[ $rc -eq 0 ]] || return 1
  # A Gradle exit code of 0 is not proof tests ran: fail loudly when no result XML exists.
  ./scripts/check-connected-test-results.sh app/build/outputs/androidTest-results/connected
  # The tunnel library and the apps just built: none holds the Access fixture's seam.
  python3 -I -B ./scripts/check-tunnel-seam.py --built
}

needed_suites() { # the suites the change needs (change-scope.py suites lines); --full ignores passes
  if [[ "$MODE" == full ]]; then
    "${SCOPE[@]}" suites --base "$BASE" "$@"
  else
    "${SCOPE[@]}" suites --base "$BASE" --state "$STATE" "$@"
  fi
}

step_crash-smoke() {
  # A screen that crashes on a rotation, a font scale or a process death passes every test above.
  # The crash smoke is a script suite every area with screens lists; it runs last of the device
  # steps (monkey once turned airplane mode on and cut the network for the suites after it), on its
  # own clean install of the app the device step built, and any failure fails the gate.
  if [[ ! -f "$CRASH_SMOKE" ]]; then
    echo "note: $CRASH_SMOKE is not on this branch yet; the crash smoke is skipped."
    NOTE="$CRASH_SMOKE is not on this branch yet" SKIPPED=true
    return 0
  fi
  local needed
  local -a build=(--no-build)
  needed="$(needed_suites | cut -f1)"
  if ! grep -qx "$CRASH_SUITE" <<<"$needed"; then
    NOTE="no area with screens changed, or none since it passed" SKIPPED=true
    return 0
  fi
  device_ready
  [[ "$DEVICE_OK" == true ]] || return 0
  [[ "$DEVICE_BUILT" == true ]] || build=()
  : >"$STATE/crash-smoke.tsv"
  ANDROID_SERIAL="$ANDROID_SERIAL" ./scripts/device-sweep.sh --suite "$CRASH_SUITE" "${build[@]}" \
    --results "$STATE/crash-smoke.tsv"
  DEVICE_BUILT=true
  # A sweep that ended without a passing result for the smoke has not shown that it passed.
  if ! grep -qxF "$CRASH_SUITE"$'\tpassed' "$STATE/crash-smoke.tsv" 2>/dev/null; then
    echo "The device sweep left no passing result for $CRASH_SUITE. The crash smoke has not passed." >&2
    return 1
  fi
  "${SCOPE[@]}" step record-suites --state "$STATE" "$CRASH_SUITE"
  NOTE="$ANDROID_SERIAL: no FATAL exception or ANR"
}

step_suites() {
  local lines rc=0 renew unproven
  local -a pick=() build=(--no-build)
  if [[ "$SUITES" == false ]]; then
    NOTE="left out with --no-suites" NOT_RUN=true
    return 0
  fi
  # The crash smoke has its own step, after this one.
  lines="$(needed_suites --explain)"
  lines="$(grep -v "^$CRASH_SUITE"$'\t' <<<"$lines" || true)"
  if [[ -z "$lines" ]]; then
    NOTE="no suite needed" SKIPPED=true
    return 0
  fi
  device_ready
  [[ "$DEVICE_OK" == true ]] || return 0
  while IFS=$'\t' read -r name _; do pick+=(--suite "$name"); done <<<"$lines"
  [[ "$DEVICE_BUILT" == true ]] || build=()
  # Results from an earlier run never count for this one.
  : >"$STATE/suites.tsv"
  ./scripts/device-sweep.sh "${pick[@]}" "${build[@]}" --results "$STATE/suites.tsv" || rc=$?
  mapfile -t passed < <(awk -F'\t' '$2 == "passed" { print $1 }' "$STATE/suites.tsv" 2>/dev/null)
  [[ ${#passed[@]} -eq 0 ]] || "${SCOPE[@]}" step record-suites --state "$STATE" "${passed[@]}"
  NOTE="$((${#pick[@]} / 2)) suite(s): $(awk -F'\t' '{ n[$2]++ } END { for (k in n) printf "%s %d, ", k, n[k] }' "$STATE/suites.tsv" | sed 's/, $//')"
  # A suite the sweep left no result for has not passed, even when the sweep says it did.
  unproven="$(cut -f1 <<<"$lines" | grep -vxF -f <(awk -F'\t' '$2 == "passed" || $2 == "skipped" { print $1 }' "$STATE/suites.tsv") || true)"
  if [[ $rc -eq 0 && -n "$unproven" ]]; then
    NOTE="$NOTE; no result for $(paste -sd' ' <<<"$unproven")"
    echo "The device sweep left no passing result for: $(paste -sd' ' <<<"$unproven"). The suites have not passed." >&2
    return 1
  fi
  case $rc in
    0) return 0 ;;
    2) # A suite whose fixture credentials ran out (they last a day) was not run: say which command
       # renews them, and stop as "not run", not as a failure of the app.
       renew="$("${SCOPE[@]}" expired $(cut -f1 <<<"$lines") | cut -f2 | sort -u | paste -sd ';' | sed 's/;/ and /g')"
       if [[ -n "$renew" ]]; then
         NOTE="$NOTE; fixture credentials expired — run $renew" STOP_RESULT="not run"
         echo "Fixture credentials expired (they last a day): run $renew, then run the gate again." >&2
       else
         echo "Some suites could not run (a fixture is down?): start them with ./scripts/test-hosts.sh, or push with --no-suites and say so in the pull request." >&2
       fi
       return 1 ;;
    *) return 1 ;;
  esac
}

# --- --full only.
step_unit-lint() {
  ensure_keystore
  ./gradlew testOpenSourceDebugUnitTest testPlayStoreDebugUnitTest :shared:testAndroidHostTest lintOpenSourceDebug lintPlayStoreDebug \
    :app:lintVitalOpenSourceRelease :app:lintVitalPlayStoreRelease \
    "${GRADLE_ARGS[@]}"
}

step_repeats() {
  # As PR Check does, on one processor: a test racing a thread it starts can win every time on a
  # desktop and lose on a CI runner (PR #147's tunnel test failed 3 of 13 runs on one processor).
  ./scripts/repeat-changed-tests.sh --base "$BASE" --worktree --runs 5 --cpus 1 -- "${GRADLE_ARGS[@]}"
}

step_metadata() {
  # Forced-refresh dependency verification; it also builds both release graphs' SBOMs.
  if [[ "$OS_NAME" == Linux && ( "$ARCH_NAME" == aarch64 || "$ARCH_NAME" == arm64 ) ]]; then
    OMNITERM_DEPENDENCY_JVMARGS="-Xmx2g -Dfile.encoding=UTF-8" ./scripts/refresh-verification-metadata.sh --verify
  else
    ./scripts/refresh-verification-metadata.sh --verify
  fi
  BOMS_BUILT=true
  record_sboms
}

step_release() {
  # The release build only main's release workflow made before: R8 on both flavors, the Play bundle
  # and one open-source APK per architecture plus the universal one, collected and checked as the
  # workflow does before it uploads. Debug key, the dry run's AdMob placeholders, version 0.0.0-dev.
  ensure_keystore
  KEYSTORE_PATH="$ROOT/debug.keystore" STORE_PASSWORD=android KEY_ALIAS=androiddebugkey KEY_PASSWORD=android \
    ADMOB_APP_ID="ca-app-pub-0000000000000000~0000000000" ADMOB_BANNER_UNIT_ID="ca-app-pub-0000000000000000/0000000000" \
    VERSION_NAME=0.0.0-dev VERSION_CODE=1 \
    ./gradlew :app:bundlePlayStoreRelease :app:assembleOpenSourceRelease -Pomniterm.abiSplits=true "${GRADLE_ARGS[@]}"
  local apks
  apks="$(mktemp -d)"
  ./scripts/collect-release-apks.sh v0.0.0-dev "$apks"
  python3 -I ./scripts/verify-release-apks.py --label v0.0.0-dev --version-code 1 --apks "$apks" \
    --bundle app/build/outputs/bundle/playStoreRelease/app-playStore-release.aab
  rm -rf "$apks"
  python3 -I -B ./scripts/check-tunnel-seam.py --built
}

step_codeql() {
  # Last: it cleans the build to compile everything under the extractor.
  ./scripts/local-codeql.sh
}

# --- The machine lock (optional; see the header). Without OMNITERM_MACHINE_LOCK the gate takes no
# lock, and whoever runs it on a shared machine must hold one. device-sweep.sh takes none either: the
# gate's lock covers the sweeps it runs, and a sweep run on its own is its caller's to cover.
LOCKED=false
take_machine_lock() {
  [[ -n "${OMNITERM_MACHINE_LOCK:-}" ]] || return 0
  if [[ -z "${OMNITERM_MACHINE_LOCK_OWNER:-}" ]]; then
    echo "OMNITERM_MACHINE_LOCK is set but OMNITERM_MACHINE_LOCK_OWNER is not: whose lock is it?" >&2
    exit 2
  fi
  # Already the owner's: the caller holds it across several jobs. Run under it and leave it held, so
  # no one else can take it between the gate and the caller's next job. Only a lock taken here is
  # released at the end.
  local held
  held="$("$OMNITERM_MACHINE_LOCK" status 2>/dev/null | head -n 1)" || true
  if [[ "$held" == "held by $OMNITERM_MACHINE_LOCK_OWNER for "* ]]; then
    echo "The machine lock is already $OMNITERM_MACHINE_LOCK_OWNER's: the gate runs under it and leaves it held."
    return 0
  fi
  if ! "$OMNITERM_MACHINE_LOCK" try "$OMNITERM_MACHINE_LOCK_OWNER"; then
    echo "The machine lock is busy (above): nothing ran. Run the gate again once it is free." >&2
    exit 1
  fi
  LOCKED=true
}
release_machine_lock() {
  [[ "$LOCKED" == true ]] || return 0
  LOCKED=false
  "$OMNITERM_MACHINE_LOCK" release "$OMNITERM_MACHINE_LOCK_OWNER" || true
}

# --- The run.
SUMMARY=()
# STOP_RESULT: what the step that stopped the gate is called in the summary (FAILED unless it set
# "not run": its suites could not start, as with expired fixture credentials).
CURRENT_STEP="" STEP_START=0 STOP_RESULT=FAILED STOPPED_BY=""
GATE_START=$(date +%s)
fmt() { local s=$1; ((s >= 60)) && printf '%dm %02ds' $((s / 60)) $((s % 60)) || printf '%ds' "$s"; }
summary() {
  local rc=$? total=$(($(date +%s) - GATE_START)) line result=passed
  local -a not_run=()
  release_machine_lock
  [[ "$PLAN" == true ]] && return
  # A gate that a signal stopped (a timeout, Ctrl-C, a closed terminal), or that ended inside a step,
  # has not passed, whatever its last command returned: bash runs this with that command's status,
  # and a gate a timeout killed in its last step once said "total | passed".
  if [[ -n "$STOPPED_BY" ]]; then
    NOTE="${NOTE:+$NOTE; }stopped by $STOPPED_BY" STOP_RESULT=FAILED
  fi
  if [[ -n "$CURRENT_STEP" ]]; then
    [[ $rc -ne 0 ]] || rc=1
    SUMMARY+=("| $CURRENT_STEP | $STOP_RESULT | $(fmt $(($(date +%s) - STEP_START))) | $NOTE |")
  fi
  # A step that was not run is never counted as passed.
  for line in "${SUMMARY[@]}"; do
    [[ "$line" == *" | not run | "* ]] || continue
    line="${line#| }"
    not_run+=("${line%% |*}")
  done
  if [[ $rc -ne 0 ]]; then
    result="$STOP_RESULT"
  elif [[ ${#not_run[@]} -gt 0 ]]; then
    result="not run: ${not_run[*]}; the rest passed"
  fi
  if [[ "$CREATED_THROWAWAY_KEYSTORE" == true ]]; then rm -f "$ROOT/debug.keystore"; fi
  [[ -z "$UPDATES_PID" ]] || kill "$UPDATES_PID" 2>/dev/null || true
  {
    echo
    echo "Gate ($MODE, base $BASE at ${FROM:0:9}, HEAD $(git rev-parse --short HEAD)$(git diff --quiet HEAD 2>/dev/null || echo ' + uncommitted changes')):"
    echo "| Step | Result | Time | Note |"
    echo "| --- | --- | --- | --- |"
    for line in "${SUMMARY[@]}"; do echo "$line"; done
    echo "| total | $result | $(fmt $total) | |"
  } | tee "$STATE/last-run.md"
  exit "$rc"
}
# The lock first: a busy lock stops the gate before the summary trap, so nothing is reported as run.
[[ "$PLAN" == true ]] || take_machine_lock
trap summary EXIT
trap 'STOPPED_BY=SIGINT; exit 130' INT
trap 'STOPPED_BY=SIGTERM; exit 143' TERM
trap 'STOPPED_BY=SIGHUP; exit 129' HUP

run_step() {
  local step=$1 decision=run why took needed
  if is_always "$step"; then
    why="always runs"
  elif [[ "$MODE" == full ]]; then
    why="--full runs everything"
  elif [[ -n "${INPUTS[$step]:-}" ]]; then
    IFS=$'\t' read -r decision why < <(decide "$step")
  else
    why="decides inside the step"
  fi
  if [[ "$PLAN" == true ]]; then
    if [[ "$step" == suites || "$step" == crash-smoke ]]; then
      needed="$(needed_suites 2>/dev/null | cut -f1)"
    fi
    if [[ "$step" == suites ]]; then
      why="$(grep -vx "$CRASH_SUITE" <<<"$needed" | paste -sd' ' - || true)"
      [[ -n "$why" ]] || decision=skip why="no suite needed"
    elif [[ "$step" == crash-smoke ]]; then
      if [[ ! -f "$CRASH_SMOKE" ]]; then
        decision=skip why="$CRASH_SMOKE is not on this branch yet"
      elif grep -qx "$CRASH_SUITE" <<<"$needed"; then
        why="an area with screens changed"
      else
        decision=skip why="no area with screens changed, or none since it passed"
      fi
    fi
    printf '%s\t%s\t%s\n' "$step" "$decision" "$why"
    return 0
  fi
  if [[ "$decision" == skip ]]; then
    SUMMARY+=("| $step | skipped | 0s | $why |")
    return 0
  fi
  echo
  echo "== $step ($why)"
  NOTE="$why" NOT_RUN=false SKIPPED=false CURRENT_STEP="$step" STEP_START=$(date +%s)
  "step_$step"
  CURRENT_STEP=""
  took=$(($(date +%s) - STEP_START))
  if [[ "$NOT_RUN" == true ]]; then
    SUMMARY+=("| $step | not run | $(fmt $took) | $NOTE |")
    return 0
  fi
  if [[ "$SKIPPED" == true ]]; then
    SUMMARY+=("| $step | skipped | $(fmt $took) | $NOTE |")
    return 0
  fi
  SUMMARY+=("| $step | passed | $(fmt $took) | $NOTE |")
  if ! is_always "$step" && [[ -n "${INPUTS[$step]:-}" ]]; then record "$step"; fi
}

echo "Preflight host: $OS_NAME/$ARCH_NAME; base $BASE (${FROM:0:9}); state ${STATE#"$ROOT"/}"
if [[ "$MODE" == full ]]; then
  for step in "${FULL_STEPS[@]}"; do run_step "$step"; done
else
  [[ "$PLAN" == true ]] || start_update_report
  for step in "${STEPS[@]}"; do run_step "$step"; done
fi
[[ "$PLAN" == true ]] || echo "Local PR preflight passed ($MODE)."
