#!/usr/bin/env bash
# Runs device suites against the repository's fixtures on ONE pinned device, from a clean install,
# and prints what ran. Units and dependency updates run it before they count as done (AGENTS.md,
# "Test at the source"); the push gate runs it for the suites a change needs. Which suites an area
# or a change needs is in scripts/device-suites.toml, read through scripts/change-scope.py.
#
#   ANDROID_SERIAL=<serial> scripts/device-sweep.sh [what] [options]
#   what:  --changed [--base REF]   the suites the branch's changes need (default; REF origin/main)
#          --area <area>...         an area's suites (tunnels, shares, discovery, ...)
#          --suite <name>...        named suites
#          --all                    every suite in the map
#   --list                 print the suites and stop
#   --prepare              only check the pinned device and keep it awake and unlocked (the push
#                          gate's device tests use this before they start)
#   --no-build             install the debug APKs already built (app/build/outputs) instead of
#                          building them first
#   --no-access-fixture    leave out suites that need the Cloudflare Access fixture library
#   --renew-fixtures       first renew expired short-lived fixture credentials with this
#                          worktree's test-hosts.sh (tailnet-phone, nebula), then recheck them;
#                          only from the worktree that owns the fixtures, under the machine lock
#                          (OMNITERM_RENEW_FIXTURES=1 is the same opt-in, for the push gate)
#   --results FILE         also write "<suite><TAB>passed|failed|not run" lines to FILE
#
# It never picks a device: ANDROID_SERIAL must name one that adb lists as ready, and every adb
# command it sends carries that serial. It never starts, stops or kills an emulator.
#
# Before the suites: uninstall and install the app and its test APK, keep the screen on
# (screen_off_timeout 2147483647; an emulator reports no AC power, so stay-awake does nothing),
# wake it, dismiss the keyguard and any system dialog that took focus, and allow the app past
# Doze. Suites that save their own host at the lab host's address run on that clean install; the
# lab host ("E2E Foreground Demo") is then provisioned once and trusted for the rest, so no suite
# meets a duplicate row, and the four E2E shares are seeded for the file suites when their fixture
# is up. Suites on the Access fixture library run next, on their own clean install;
# the normal app is rebuilt after them and checked for the fixture's seam. Script suites (such as
# scripts/crash-smoke.sh) run last, each on a clean install of the normal app, with ANDROID_SERIAL
# set; a script not on this branch yet is skipped, and the table says so.
#
# A suite runs again once only when its output shows a device-side setup failure (device-suites.toml,
# setup_failures), labelled in the table; any other failure stands, and a script suite never runs
# again (an ANR's "isn't responding" is what the crash smoke is there to catch). A suite that has not
# ended after OMNITERM_SUITE_LIMIT seconds (900; the longest takes under 300) is hung: it is
# stopped and failed, never run again, with the app's threads in its log folder. A suite that takes
# a short-lived fixture credential (the tailnet key, the Nebula lab's certificates: short_lived in
# the map) that ends before the sweep could finish is not run, and the table names the command that
# renews it: an expired credential is never reported as an app failure. With --renew-fixtures the
# sweep instead renews those credentials itself first (only the known tailnet-phone and nebula
# commands, and only when the caller opted in from the fixture-owning worktree under the machine
# lock; the sweep still takes no lock of its own), rechecks them, and only then decides. Exits 0
# when every suite
# passed or was skipped, 1 when one failed, 2 when none failed but some could not run (a fixture
# down, or its credentials expired).
set -uo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$ROOT"
SDK="${ANDROID_HOME:-${ANDROID_SDK_ROOT:-}}"
if [[ -z "$SDK" && -f "$ROOT/local.properties" ]]; then
  SDK="$(sed -n 's/^sdk\.dir=//p' "$ROOT/local.properties" | tail -1)"
fi
ADB="${OMNITERM_ADB:-$(command -v adb || echo "$SDK/platform-tools/adb")}"
TEST_HOSTS="${OMNITERM_TEST_HOSTS:-$ROOT/scripts/test-hosts.sh}"
GRADLEW="${OMNITERM_GRADLEW:-$ROOT/gradlew}"
SCOPE=(python3 -I -B "$ROOT/scripts/change-scope.py")
APP=com.jetsetslow.omniterm.app.oss
APP_APK=app/build/outputs/apk/openSource/debug/app-openSource-debug.apk
TEST_APK=app/build/outputs/apk/androidTest/openSource/debug/app-openSource-debug-androidTest.apk
SUITE_LIMIT="${OMNITERM_SUITE_LIMIT:-900}"
ACCESS_AAR="$ROOT/tunnel/build/fixture/omnitunnel-access-fixture.aar"
GRADLE_ARGS=(--no-daemon --no-configuration-cache -Pomniterm.lowResourceBuild=false -q)

usage() { sed -n '2,38p' "$0" | sed 's/^# \{0,1\}//' >&2; exit 2; }

SELECT=()
BASE="${OMNITERM_BASE_REF:-origin/main}"
LIST=false BUILD=true ACCESS=true RESULTS="" PREPARE=false
RENEW_FIXTURES=false
case "${OMNITERM_RENEW_FIXTURES:-}" in 1|true|yes) RENEW_FIXTURES=true ;; esac
while [[ $# -gt 0 ]]; do
  case "$1" in
    --changed) shift ;;
    --base) [[ $# -ge 2 ]] || usage; BASE="$2"; shift 2 ;;
    --area|--suite) [[ $# -ge 2 ]] || usage; SELECT+=("$1" "$2"); shift 2 ;;
    --all) SELECT+=(--all); shift ;;
    --list) LIST=true; shift ;;
    --prepare) PREPARE=true; shift ;;
    --no-build) BUILD=false; shift ;;
    --no-access-fixture) ACCESS=false; shift ;;
    --renew-fixtures) RENEW_FIXTURES=true; shift ;;
    --results) [[ $# -ge 2 ]] || usage; RESULTS="$2"; shift 2 ;;
    -h|--help) usage ;;
    *) echo "device-sweep: unknown option $1" >&2; usage ;;
  esac
done
[[ ${#SELECT[@]} -gt 0 ]] || SELECT=(--base "$BASE" --explain)

LINES=""
[[ "$PREPARE" == true ]] || LINES="$("${SCOPE[@]}" suites "${SELECT[@]}")" || exit 2
if [[ "$PREPARE" == false && -z "$LINES" ]]; then
  echo "device-sweep: no device suite covers this change."
  [[ -z "$RESULTS" ]] || : >"$RESULTS"
  exit 0
fi
if [[ "$LIST" == true ]]; then
  cut -f1,2,6 <<<"$LINES" | column -t -s $'\t'
  exit 0
fi

# The device: named, attached and ready, or nothing is touched.
if [[ -z "${ANDROID_SERIAL:-}" ]]; then
  echo "device-sweep: set ANDROID_SERIAL to the device to use; it never picks one, so it cannot land on another tool's emulator." >&2
  exit 2
fi
SERIAL="$ANDROID_SERIAL"
if ! "$ADB" devices | awk -v s="$SERIAL" 'NR > 1 && $1 == s && $2 == "device" { found = 1 } END { exit !found }'; then
  echo "device-sweep: $SERIAL is not attached and ready (adb devices)." >&2
  exit 2
fi
export ANDROID_SERIAL="$SERIAL" PATH="$(dirname "$ADB"):$PATH"
dev() { "$ADB" -s "$SERIAL" "$@"; }
source "$ROOT/scripts/adb-root.sh"  # be_root (U7-9)
ROOT_TRIED=false
ensure_root() {
  # `adb root` once per sweep, not in every prepare() (U7-9): adbd stays root until it
  # restarts, and this sweep never restarts the device. Best effort, as before: on a
  # physical device it is a harmless no-op failure.
  [[ "$ROOT_TRIED" == true ]] && return 0
  ROOT_TRIED=true
  be_root || true
}
API="$(dev shell getprop ro.build.version.sdk | tr -d '\r')"
ABI="$(dev shell getprop ro.product.cpu.abi | tr -d '\r')"
echo "device-sweep: $SERIAL, API $API, $ABI"

is_emulator() {
  case "$SERIAL" in emulator-*) return 0 ;; esac
  [[ "$(dev shell getprop ro.kernel.qemu 2>/dev/null | tr -d '\r')" == 1 ]] && return 0
  [[ "$(dev shell getprop ro.boot.qemu 2>/dev/null | tr -d '\r')" == 1 ]] && return 0
  return 1
}

prepare() {
  local i
  for ((i = 0; i < 90; i++)); do
    [[ "$(dev shell getprop sys.boot_completed 2>/dev/null | tr -d '\r')" == 1 ]] && break
    sleep 2
  done
  dev shell settings put system screen_off_timeout 2147483647 >/dev/null
  dev shell input keyevent KEYCODE_WAKEUP >/dev/null
  dev shell wm dismiss-keyguard >/dev/null 2>&1
  # A cold-booted emulator can report Wi-Fi enabled but never joined (AndroidWifi saved, not
  # connected); tunnel suites read the current network name and time out without it. Join it
  # only on an emulator (U7-7): on a physical phone that would save and join an open network
  # nobody chose, so report "not connected" instead and let the tunnel suites fail at once.
  if [[ "$(dev shell cmd wifi status 2>/dev/null)" != *"Wifi is connected"* ]]; then
    if is_emulator; then
      dev shell cmd wifi connect-network AndroidWifi open >/dev/null 2>&1
      for ((i = 0; i < 15; i++)); do
        [[ "$(dev shell cmd wifi status 2>/dev/null)" == *"Wifi is connected"* ]] && break
        sleep 2
      done
    else
      echo "device-sweep: $SERIAL is a physical device and Wi-Fi is not connected; not joining AndroidWifi (only emulators are joined automatically)" >&2
    fi
  fi
  # Fixture ports reach the emulator at 127.0.0.1 through adb reverse mappings (the lab host
  # and the port scans assume them). A cold-booted emulator starts with none, and mappings do
  # not survive emulator restarts — set them here rather than relying on leftovers from
  # earlier manual runs on a long-lived emulator. Ports below 1024 (FTP 21, SMB 445) need
  # adbd running as root to bind on the guest; on physical devices `adb root` is a harmless
  # no-op failure and those reverses simply stay unset.
  ensure_root
  "$TEST_HOSTS" android "$SERIAL" >/dev/null 2>&1 || true
  # A "System UI isn't responding" or similar dialog keeps window focus from the app's activity.
  dev shell am broadcast -a android.intent.action.CLOSE_SYSTEM_DIALOGS >/dev/null 2>&1
}

if [[ "$PREPARE" == true ]]; then
  prepare
  echo "device-sweep: $SERIAL is booted, awake and unlocked"
  exit 0
fi

mapfile -t SETUP_FAILURES < <("${SCOPE[@]}" setup-failures)
WORK="$(mktemp -d)"
trap 'rm -rf "$WORK"' EXIT
# Short-lived credentials that end before these suites could finish: arg, renew command, when.
read_expired() {
  "${SCOPE[@]}" expired $(cut -f1 <<<"$LINES") >"$WORK/expired" ||
    { echo "device-sweep: could not read when the fixtures' credentials end (scripts/change-scope.py expired)" >&2; exit 2; }
  mapfile -t EXPIRED <"$WORK/expired"
}
read_expired
validity() { [[ "$2" == missing || "$2" == unreadable ]] && echo "$1 $2" || echo "$1 valid until $2"; }
# Opt-in renewal, for a sweep run from the worktree that owns the fixtures while the caller holds
# the machine lock (the push gate does; a sweep run on its own is the caller's to cover). Only the
# two renewal commands the map uses are run, by name through test-hosts.sh, never by evaluating the
# map's string; then expiry is rechecked, so a failed or ineffective renewal still leaves the suite
# not run rather than met by an expired credential.
if [[ "$RENEW_FIXTURES" == true && ${#EXPIRED[@]} -gt 0 ]]; then
  : >"$WORK/fixture-renewal.log"
  declare -A RENEWAL_DONE=()
  for entry in "${EXPIRED[@]}"; do
    IFS=$'\t' read -r arg renew when <<<"$entry"
    [[ -n "${RENEWAL_DONE[$renew]:-}" ]] && continue
    RENEWAL_DONE[$renew]=1
    echo "device-sweep: renewing the expired $arg fixture credential with $renew"
    case "$renew" in
      "./scripts/test-hosts.sh tailnet-phone") renew_command=(tailnet-phone) ;;
      "./scripts/test-hosts.sh nebula") renew_command=(nebula) ;;
      *) echo "device-sweep: refusing unsupported fixture renewal command: $renew" >>"$WORK/fixture-renewal.log"; continue ;;
    esac
    if ! "$TEST_HOSTS" "${renew_command[@]}" >>"$WORK/fixture-renewal.log" 2>&1; then
      echo "device-sweep: renewing $arg with $renew failed; the end of its output:" >&2
      tail -n 40 "$WORK/fixture-renewal.log" >&2
    fi
  done
  read_expired
fi
for entry in ${EXPIRED[@]+"${EXPIRED[@]}"}; do
  IFS=$'\t' read -r arg renew when <<<"$entry"
  echo "device-sweep: fixture credentials expired ($(validity "$arg" "$when")); renew them with $renew, then run again."
done
LOGS="$ROOT/build/device-sweep/$(date +%Y%m%d-%H%M%S)"
mkdir -p "$LOGS"

build() { # build [extra Gradle arguments...]
  "$GRADLEW" :app:assembleOpenSourceDebug :app:assembleOpenSourceDebugAndroidTest "${GRADLE_ARGS[@]}" "$@" \
    >"$LOGS/build.log" 2>&1 || { echo "device-sweep: the debug build failed (log: $LOGS/build.log)" >&2; return 1; }
}

clean_install() {
  [[ -f "$APP_APK" && -f "$TEST_APK" ]] || { echo "device-sweep: no debug APKs; run without --no-build" >&2; return 1; }
  dev uninstall "$APP" >/dev/null 2>&1
  dev uninstall "$APP.test" >/dev/null 2>&1
  dev install -r -t "$APP_APK" >/dev/null && dev install -r -t "$TEST_APK" >/dev/null ||
    { echo "device-sweep: install failed" >&2; return 1; }
  dev shell dumpsys deviceidle whitelist "+$APP" >/dev/null 2>&1
  prepare
}

LAB_HOST=false
provision_lab_host() {
  "$TEST_HOSTS" suite 'E2eLabHostProvisioner#provisionLabHost' omniterm_e2e_provision_host=yes host port user pass \
    >"$LOGS/provision.log" 2>&1 &&
    "$TEST_HOSTS" suite 'E2eLabHostProvisioner#provisionSplitPersistentHost' omniterm_e2e_provision_persistent=yes host port user pass \
      >>"$LOGS/provision.log" 2>&1 &&
    "$TEST_HOSTS" suite 'E2eLabHostProvisioner#trustLabHostKey' omniterm_e2e_trust_host=yes \
      >>"$LOGS/provision.log" 2>&1 ||
    { echo "device-sweep: provisioning the lab host failed (log: $LOGS/provision.log)" >&2; return 1; }
  # The seeded shares the file suites await, only when their fixture is up (the suites themselves
  # are not run then, by their fixtures list); seeded rows are inert for every other suite.
  if grep -qx "omniterm-test-shares" <<<"$UP"; then
    "$TEST_HOSTS" suite 'E2eLabHostProvisioner#provisionLabShares' omniterm_e2e_provision_shares=yes network_host host port user pass \
      >>"$LOGS/provision.log" 2>&1 ||
      { echo "device-sweep: seeding the lab shares failed (log: $LOGS/provision.log)" >&2; return 1; }
  fi
  LAB_HOST=true
}

UP="$("$TEST_HOSTS" status 2>/dev/null | awk 'NR > 1 && $2 == "Up" { print $1 }')"
ROWS=()
FAILED=0 NOT_RUN=0
row() { # name, args, install, executed, skipped, failed, seconds, result
  local kind="not run"
  case "$8" in passed*) kind=passed ;; failed*) kind=failed ;; skipped*) kind=skipped ;; esac
  ROWS+=("| $1 | \`$2\` | $3 | $4 | $5 | $6 | $7 s | $8 |")
  printf '%s\t%s\n' "$1" "$kind" >>"$WORK/results"
}

biometric_enrolled() {
  # Enrolment decided outside the app (U7-6): on API 31+, `dumpsys fingerprint` prints JSON like
  # {"service":"Fingerprint Manager",...,"prints":[{"id":0,"count":1,...}]}, where "count" is
  # the enrolled templates per user. A miss is the safe direction -- the visual leg skips and
  # the suite is reported not run, never passed; a hit makes the leg assert canAuthenticate, so
  # a gate regression fails instead.
  dev shell dumpsys fingerprint 2>/dev/null |
    grep -qE '"count":[1-9]'
}

stop_hung_suite() { # name: the app's threads into its log folder, then the test off the device
  local dump="$LOGS/$1.threads.txt"
  ensure_root
  dev shell "for p in \$(pidof $APP); do kill -3 \$p; done; sleep 3; cat \"\$(ls -t /data/anr/* | head -1)\"" >"$dump" 2>&1
  dev shell am force-stop "$APP"
}

run_suite() { # name, run, args, install
  local name="$1" run="$2" args="$3" install="$4" out rc start hung total skipped failures label="" pattern attempt
  local -a argv
  if [[ "$name" == "biometric-prompt-visual" ]] && biometric_enrolled; then
    args="$args omniterm_e2e_biometric_enrolled=yes"
  fi
  read -r -a argv <<<"$args"
  for attempt in 1 2; do
    start=$(date +%s)
    hung=""
    out="$(timeout -k 10 "$SUITE_LIMIT" "$TEST_HOSTS" suite "$run" "${argv[@]}" 2>&1)"
    rc=$?
    printf '%s\n' "$out" >"$LOGS/$name.$attempt.log"
    if [[ $rc -eq 124 || $rc -eq 137 ]]; then
      stop_hung_suite "$name"
      hung=": hung, stopped after $SUITE_LIMIT s (threads: ${LOGS#"$ROOT"/}/$name.threads.txt)"
      break
    fi
    [[ $rc -eq 0 || $attempt -eq 2 ]] && break
    pattern=""
    for p in "${SETUP_FAILURES[@]}"; do grep -qF -- "$p" <<<"$out" && { pattern="$p"; break; }; done
    [[ -n "$pattern" ]] || break
    echo "device-sweep: $name met a setup failure (\"$pattern\"); waking the device and running it once more"
    label=", rerun once after a setup failure (\"$pattern\")"
    prepare
  done
  total="$(grep -oE '^OK \(([0-9]+) tests?\)' <<<"$out" | grep -oE '[0-9]+' | head -1)"
  failures=0
  if [[ -z "$total" ]]; then
    total="$(sed -nE 's/^Tests run: ([0-9]+),.*/\1/p' <<<"$out" | head -1)"
    failures="$(sed -nE 's/^Tests run: [0-9]+, +Failures: ([0-9]+).*/\1/p' <<<"$out" | head -1)"
  fi
  skipped="$(sed -nE 's/.*\(([0-9]+) skipped by their opt-in\).*/\1/p' <<<"$out" | tail -1)"
  total="${total:-0}" skipped="${skipped:-0}" failures="${failures:-0}"
  if [[ $rc -eq 0 && "$name" == "biometric-prompt-visual" && $skipped -gt 0 && "$args" != *"omniterm_e2e_biometric_enrolled=yes"* ]]; then
    # The visual leg skipped for want of an enrolled biometric (U7-6): the suite
    # did not exercise the prompt, so it is not run -- never passed.
    NOT_RUN=$((NOT_RUN + 1))
    row "$name" "$args" "$install" $((total - skipped)) "$skipped" 0 $(($(date +%s) - start)) \
      "not run: no enrolled biometric (visual leg skipped)"
  elif [[ $rc -eq 0 ]]; then
    row "$name" "$args" "$install" $((total - skipped)) "$skipped" 0 $(($(date +%s) - start)) "passed$label"
  else
    [[ "$failures" -gt 0 ]] || failures=1
    FAILED=$((FAILED + 1))
    row "$name" "$args" "$install" $((total - skipped)) "$skipped" "$failures" $(($(date +%s) - start)) \
      "failed$label$hung (log: ${LOGS#"$ROOT"/}/$name.$attempt.log)"
  fi
}

run_script() { # name, script: on its own, never again; its log's end is shown when it fails
  local name="$1" script="$2" start rc
  start=$(date +%s)
  ANDROID_SERIAL="$SERIAL" "$ROOT/$script" >"$LOGS/$name.1.log" 2>&1
  rc=$?
  if [[ $rc -eq 0 ]]; then
    row "$name" "" "clean, no lab host" 1 0 0 $(($(date +%s) - start)) passed
  else
    FAILED=$((FAILED + 1))
    echo "device-sweep: $script failed (exit $rc); the end of its log:" >&2
    tail -n 40 "$LOGS/$name.1.log" >&2
    row "$name" "" "clean, no lab host" 1 0 1 $(($(date +%s) - start)) "failed (log: ${LOGS#"$ROOT"/}/$name.1.log)"
  fi
}

# One group per install: suites without the lab host, then with it, then the Access fixture's, then
# scripts.
declare -a GROUP_NONE=() GROUP_LAB=() GROUP_ACCESS=() GROUP_SCRIPT=()
while IFS=$'\t' read -r name run lab library fixtures args; do
  missing=""
  [[ "$args" == - ]] && args=""
  if [[ "$run" == scripts/*.sh ]]; then
    if [[ -f "$ROOT/$run" ]]; then
      GROUP_SCRIPT+=("$name"$'\t'"$run")
    else
      echo "device-sweep: $run is not on this branch yet; $name is skipped."
      row "$name" "" "-" 0 0 0 0 "skipped: $run is not on this branch yet"
    fi
    continue
  fi
  for f in ${fixtures//,/ }; do [[ "$f" == - ]] || grep -qx -- "$f" <<<"$UP" || missing+=" $f"; done
  if [[ -n "$missing" ]]; then
    NOT_RUN=$((NOT_RUN + 1))
    row "$name" "$args" "-" 0 0 0 0 "not run: fixture down:$missing"
    continue
  fi
  stale=""
  for entry in ${EXPIRED[@]+"${EXPIRED[@]}"}; do
    IFS=$'\t' read -r arg renew when <<<"$entry"
    [[ " $args " == *" $arg "* ]] && stale+="${stale:+; }run $renew ($(validity "$arg" "$when"))"
  done
  if [[ -n "$stale" ]]; then
    NOT_RUN=$((NOT_RUN + 1))
    row "$name" "$args" "-" 0 0 0 0 "not run: fixture credentials expired — $stale"
    continue
  fi
  if [[ "$library" != - ]]; then
    if [[ "$ACCESS" == false ]]; then
      NOT_RUN=$((NOT_RUN + 1))
      row "$name" "$args" "-" 0 0 0 0 "not run: --no-access-fixture"
      continue
    fi
    GROUP_ACCESS+=("$name"$'\t'"$run"$'\t'"$args")
  elif [[ "$lab" == 1 ]]; then
    GROUP_LAB+=("$name"$'\t'"$run"$'\t'"$args")
  else
    GROUP_NONE+=("$name"$'\t'"$run"$'\t'"$args")
  fi
done <<<"$LINES"

run_group() { # install label, then entries
  local install="$1" entry
  shift
  for entry in "$@"; do
    IFS=$'\t' read -r name run args <<<"$entry"
    run_suite "$name" "$run" "$args" "$install"
  done
}

setup_failed() { # a step before the suites failed: every suite left is not run
  local why="$1" entry
  shift
  for entry in "$@"; do
    IFS=$'\t' read -r name run args <<<"$entry"
    NOT_RUN=$((NOT_RUN + 1))
    row "$name" "$args" "-" 0 0 0 0 "not run: $why"
  done
}

if [[ "$BUILD" == true && $((${#GROUP_NONE[@]} + ${#GROUP_LAB[@]} + ${#GROUP_SCRIPT[@]})) -gt 0 ]]; then
  echo "device-sweep: building the debug app and its tests"
  build || {
    setup_failed "the build failed" ${GROUP_NONE[@]+"${GROUP_NONE[@]}"} ${GROUP_LAB[@]+"${GROUP_LAB[@]}"} \
      ${GROUP_ACCESS[@]+"${GROUP_ACCESS[@]}"} ${GROUP_SCRIPT[@]+"${GROUP_SCRIPT[@]}"}
    GROUP_NONE=() GROUP_LAB=() GROUP_ACCESS=() GROUP_SCRIPT=()
  }
fi
if [[ $((${#GROUP_NONE[@]} + ${#GROUP_LAB[@]})) -gt 0 ]]; then
  if clean_install; then
    run_group "clean, no lab host" ${GROUP_NONE[@]+"${GROUP_NONE[@]}"}
    if [[ ${#GROUP_LAB[@]} -gt 0 ]]; then
      if provision_lab_host; then
        run_group "clean, lab host" "${GROUP_LAB[@]}"
      else
        setup_failed "the lab host could not be provisioned" "${GROUP_LAB[@]}"
      fi
    fi
  else
    setup_failed "the install failed" ${GROUP_NONE[@]+"${GROUP_NONE[@]}"} ${GROUP_LAB[@]+"${GROUP_LAB[@]}"}
  fi
fi
if [[ ${#GROUP_ACCESS[@]} -gt 0 ]]; then
  case "$ABI" in
    x86_64) target=android/amd64 ;;
    arm64-v8a) target=android/arm64 ;;
    *) target=android/arm ;;
  esac
  echo "device-sweep: building the Cloudflare Access fixture library ($target) and an app on it"
  if OMNITUNNEL_TARGETS="$target" "$ROOT/scripts/build-tunnel.sh" --access-fixture "$ACCESS_AAR" >"$LOGS/access-build.log" 2>&1 &&
    build "-Pomniterm.tunnelAar=$ACCESS_AAR" && clean_install && provision_lab_host; then
    run_group "clean, Access fixture library, lab host" "${GROUP_ACCESS[@]}"
  else
    setup_failed "the Access fixture app could not be built or installed (logs: ${LOGS#"$ROOT"/})" "${GROUP_ACCESS[@]}"
  fi
  # The fixture app must not stay in app/build/outputs: build the normal one again and check it.
  echo "device-sweep: building the normal app again and checking it holds no fixture seam"
  if ! build || ! python3 -I -B "$ROOT/scripts/check-tunnel-seam.py" --built >"$LOGS/seam.log" 2>&1; then
    echo "device-sweep: the normal app was not rebuilt cleanly after the Access suite (logs: ${LOGS#"$ROOT"/})" >&2
    FAILED=$((FAILED + 1))
  fi
fi
for entry in ${GROUP_SCRIPT[@]+"${GROUP_SCRIPT[@]}"}; do
  IFS=$'\t' read -r name run <<<"$entry"
  if clean_install; then
    run_script "$name" "$run"
  else
    setup_failed "the install failed" "$entry"
  fi
done

echo
echo "Device sweep on $SERIAL (API $API), $(date '+%Y-%m-%d %H:%M'), logs in ${LOGS#"$ROOT"/}:"
echo
echo "| Suite | Arguments | Install | Executed | Skipped | Failed | Time | Result |"
echo "| --- | --- | --- | --- | --- | --- | --- | --- |"
printf '%s\n' "${ROWS[@]}"
[[ -z "$RESULTS" ]] || cp "$WORK/results" "$RESULTS" 2>/dev/null || : >"$RESULTS"
if [[ $FAILED -gt 0 ]]; then
  echo "device-sweep: $FAILED failed." >&2
  exit 1
fi
if [[ $NOT_RUN -gt 0 ]]; then
  echo "device-sweep: $NOT_RUN could not run; none failed." >&2
  exit 2
fi
SKIPPED="$(grep -c $'\tskipped$' "$WORK/results" 2>/dev/null || true)"
if [[ "${SKIPPED:-0}" -gt 0 ]]; then
  echo "device-sweep: $((${#ROWS[@]} - SKIPPED)) passed, $SKIPPED skipped (not on this branch yet)."
else
  echo "device-sweep: all ${#ROWS[@]} passed."
fi
