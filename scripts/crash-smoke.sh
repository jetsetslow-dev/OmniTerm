#!/usr/bin/env bash
# The crash smoke: the debug app on one pinned device, driven hard for at most ten minutes, with no
# lab host. It fails on any FATAL exception or ANR in the app and ends its output with the phase,
# the monkey seed and the trace, so the end of the log says what broke and how to replay it.
#
#   ANDROID_SERIAL=<serial> scripts/crash-smoke.sh
#
# Needs the debug app and its test app installed: scripts/device-sweep.sh does a clean install of
# both before it runs this; by hand, `./gradlew :app:installOpenSourceDebug
# :app:installOpenSourceDebugAndroidTest`. It takes no arguments and never picks a device.
# Exit 0: no crash and no ANR. 1: a crash, an ANR or a phase that failed or ran out of time (the
# details are at the end). 2: it could not start (no device, app missing). Nothing is run twice.
#
# Every phase starts from cleared app data:
#   1. E2eAppSurfaceStressTest's no-host walk at font scale 2.0: every screen, subtab and theme,
#      rotation, then a back gesture, cancelled and completed, on every screen and on the dialogs
#      the app opens by itself; with E2ePredictiveBackPopupTest, which checks that the device sends
#      predictive back gestures (a pop-up closing during one crashed v0.9.300).
#   2. monkey with fixed seeds, each under its own device setup (below), then process death: Home,
#      `am kill`, and the app reopened from the launcher so it restores its saved state.
# The device settings it changes (gesture navigation, predictive back, font scale, dark mode,
# rotation, "Don't keep activities") are put back as they were when it ends. On API 35 predictive
# back for an app that has not opted in needs a debug property that Android reads only as it
# starts, so on a rootable device (an emulator) without it the smoke restarts the device once
# (about a minute); a phone's user build runs the back gestures as plain back.
#
# Negative control: CRASH_SMOKE_PLANT=1 makes Android end the app (`am crash`) part way into the
# first seed; the smoke must then fail and name that seed.
set -uo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
SDK="${ANDROID_HOME:-${ANDROID_SDK_ROOT:-}}"
if [[ -z "$SDK" && -f "$ROOT/local.properties" ]]; then
  SDK="$(sed -n 's/^sdk\.dir=//p' "$ROOT/local.properties" | tail -1)"
fi
ADB="${OMNITERM_ADB:-$(command -v adb || echo "$SDK/platform-tools/adb")}"
APP=com.jetsetslow.omniterm.app.oss
ACTIVITY=com.jetsetslow.omniterm.MainActivity
RUNNER="$APP.test/androidx.test.runner.AndroidJUnitRunner"
WALK=com.jetsetslow.omniterm.E2eAppSurfaceStressTest#withNoHostEveryScreenSurvivesNavigationThemesRotationAndBackGestures
POPUP=com.jetsetslow.omniterm.E2ePredictiveBackPopupTest
BUDGET_S=600
EVENTS="${CRASH_SMOKE_EVENTS:-2000}"
# seed|what it runs under (font scale, night mode, Don't keep activities, rotation events %)
SEEDS=(
  "1201|portrait, light, font 1.0|1.0|no|0|0"
  "4242|dark, font scale 2.0|2.0|yes|0|0"
  "777|Don't keep activities|1.0|no|1|0"
  "31337|rotation events, dark|1.0|yes|0|4"
  "90210|font scale 2.0, Don't keep activities, rotation events|2.0|no|1|3"
)

if [[ $# -gt 0 ]]; then
  echo "crash-smoke: takes no arguments (set ANDROID_SERIAL)" >&2
  exit 2
fi
if [[ -z "${ANDROID_SERIAL:-}" ]]; then
  echo "crash-smoke: set ANDROID_SERIAL to the device to use; it never picks one." >&2
  exit 2
fi
SERIAL="$ANDROID_SERIAL"
dev() { "$ADB" -s "$SERIAL" "$@"; }
ds() { dev shell "$@" 2>/dev/null | tr -d '\r'; }
if ! "$ADB" devices | awk -v s="$SERIAL" 'NR > 1 && $1 == s && $2 == "device" { found = 1 } END { exit !found }'; then
  echo "crash-smoke: $SERIAL is not attached and ready (adb devices)." >&2
  exit 2
fi
for pkg in "$APP" "$APP.test"; do
  if ! ds pm path "$pkg" | grep -q '^package:'; then
    echo "crash-smoke: $pkg is not installed on $SERIAL; install the debug app and its tests first." >&2
    exit 2
  fi
done

START=$(date +%s)
LOGS="$ROOT/build/crash-smoke/$(date +%Y%m%d-%H%M%S)"
mkdir -p "$LOGS"
API="$(ds getprop ro.build.version.sdk)"
echo "crash-smoke: $SERIAL, API $API, logs in ${LOGS#"$ROOT"/}"
elapsed() { echo $(($(date +%s) - START)); }
left() { echo $((BUDGET_S - $(elapsed))); }

FAILURES=()   # one line each: phase and seed, then what happened
TRACES="$LOGS/traces.txt"
: >"$TRACES"

# ---- the device, and putting it back -------------------------------------------------------------
WAS_FONT="$(ds settings get system font_scale)"
WAS_FINISH="$(ds settings get global always_finish_activities)"
WAS_AUTOROTATE="$(ds settings get system accelerometer_rotation)"
WAS_ROTATION="$(ds settings get system user_rotation)"
WAS_NIGHT="$(ds cmd uimode night | sed -n 's/^Night mode: //p')"
WAS_NAV="$(ds settings get secure navigation_mode)"
WAS_PREDICTIVE=""
ROOTED=false

restore() {
  ds settings put system font_scale "${WAS_FONT/null/1.0}" >/dev/null
  ds settings put global always_finish_activities "${WAS_FINISH/null/0}" >/dev/null
  ds settings put system accelerometer_rotation "${WAS_AUTOROTATE/null/0}" >/dev/null
  ds settings put system user_rotation "${WAS_ROTATION/null/0}" >/dev/null
  [[ -n "$WAS_NIGHT" ]] && ds cmd uimode night "$WAS_NIGHT" >/dev/null
  if [[ "$WAS_NAV" == 0 ]]; then
    ds cmd overlay enable-exclusive --category com.android.internal.systemui.navbar.threebutton >/dev/null
  elif [[ "$WAS_NAV" == 1 ]]; then
    ds cmd overlay enable-exclusive --category com.android.internal.systemui.navbar.twobutton >/dev/null
  fi
  if [[ "$ROOTED" == true ]]; then
    dev root >/dev/null 2>&1 && dev wait-for-device
    ds setprop persist.wm.debug.predictive_back_always_enforce "${WAS_PREDICTIVE:-0}" >/dev/null
  fi
}
trap restore EXIT

awake() {
  ds settings put system screen_off_timeout 2147483647 >/dev/null
  ds input keyevent KEYCODE_WAKEUP >/dev/null
  ds wm dismiss-keyguard >/dev/null
  ds am broadcast -a android.intent.action.CLOSE_SYSTEM_DIALOGS >/dev/null
}

# Gesture navigation, and predictive back for this app (API 35 needs the debug property, which
# needs root; an emulator's google_apis image allows it, a phone's user build does not).
if dev root >/dev/null 2>&1; then
  dev wait-for-device
  for _ in $(seq 1 30); do [[ "$(ds getprop sys.boot_completed)" == 1 ]] && break; sleep 1; done
  [[ "$(ds id -u)" == 0 ]] && ROOTED=true
fi
booted() { # true once Android has finished starting again
  for _ in $(seq 1 120); do [[ "$(ds getprop sys.boot_completed)" == 1 ]] && return 0; sleep 1; done
  return 1
}
PREDICTIVE=no
if [[ "$ROOTED" == true ]]; then
  WAS_PREDICTIVE="$(ds getprop persist.wm.debug.predictive_back_always_enforce)"
  if [[ "$WAS_PREDICTIVE" != 1 ]]; then
    ds setprop persist.wm.debug.predictive_back_always_enforce 1 >/dev/null
    echo "crash-smoke: restarting $SERIAL once so that predictive back takes effect"
    dev reboot
    dev wait-for-device
    if ! booted; then
      echo "crash-smoke: $SERIAL did not finish starting again after the restart." >&2
      exit 2
    fi
  fi
  PREDICTIVE=yes
elif [[ "$API" -ge 36 ]]; then
  PREDICTIVE=yes
else
  echo "crash-smoke: no root on $SERIAL, so predictive back is not forced on; back gestures run as plain back."
fi
ds cmd overlay enable-exclusive --category com.android.internal.systemui.navbar.gestural >/dev/null
for _ in $(seq 1 20); do [[ "$(ds settings get secure navigation_mode)" == 2 ]] && break; sleep 0.5; done
awake

fresh_app() { # cleared data, notifications allowed, nothing of the last phase in the crash buffers
  ds am force-stop "$APP" >/dev/null
  ds pm clear "$APP" >/dev/null
  ds pm grant "$APP" android.permission.POST_NOTIFICATIONS >/dev/null
  ds dumpsys deviceidle whitelist "+$APP" >/dev/null
  dev logcat -b all -c >/dev/null 2>&1
}

# Every FATAL exception and ANR the app had since the buffers were cleared, into the traces file;
# true when there was one. $1 names the phase and seed for the summary.
found_crashes() {
  local where="$1" crash anr
  crash="$(dev logcat -b crash -d 2>/dev/null | tr -d '\r' | awk -v app="$APP" '
    /FATAL EXCEPTION/ { if (block != "" && keep) print block; block = $0; keep = 0; next }
    block != "" { block = block "\n" $0; if (index($0, "Process: " app ",") > 0) keep = 1 }
    END { if (block != "" && keep) print block }')"
  anr="$(dev logcat -b events -d 2>/dev/null | tr -d '\r' | grep -E "am_anr.*[[,]$APP[],]" || true)"
  if [[ -z "$anr" ]]; then
    anr="$(dev logcat -b main -d 2>/dev/null | tr -d '\r' | grep -E "ANR in $APP( |$)" -A 6 || true)"
  fi
  [[ -z "$crash$anr" ]] && return 1
  {
    echo "=== $where"
    [[ -n "$crash" ]] && printf '%s\n' "$crash"
    [[ -n "$anr" ]] && printf 'ANR:\n%s\n' "$anr"
  } >>"$TRACES"
  [[ -n "$crash" ]] && FAILURES+=("$where: FATAL exception in $APP")
  [[ -n "$anr" ]] && FAILURES+=("$where: ANR in $APP")
  return 0
}

# ---- 1. the no-host walk with back gestures ---------------------------------------------------------
fresh_app
ds settings put system font_scale 2.0 >/dev/null
awake
echo "crash-smoke: [$(elapsed) s] the screen walk with back gestures (font scale 2.0, predictive back: $PREDICTIVE)"
# Predictive back's own check only where it is on; a plain back would fail it.
CLASSES="$WALK" TESTS=1
[[ "$PREDICTIVE" == yes ]] && CLASSES="$WALK,$POPUP" TESTS=2
timeout 270 "$ADB" -s "$SERIAL" shell am instrument -w -r \
  -e omniterm_e2e_crash_smoke yes -e omniterm_e2e_predictive_back "$PREDICTIVE" \
  -e class "$CLASSES" "$RUNNER" >"$LOGS/walk.log" 2>&1
rc=$?
tr -d '\r' <"$LOGS/walk.log" >"$LOGS/walk.txt"
if ! found_crashes "screen walk (font scale 2.0)"; then
  if [[ $rc -eq 124 ]]; then
    FAILURES+=("screen walk: did not finish in 270 s (log: ${LOGS#"$ROOT"/}/walk.txt)")
  elif ! grep -qE "^OK \($TESTS tests?\)" "$LOGS/walk.txt" || grep -q 'INSTRUMENTATION_STATUS_CODE: -4' "$LOGS/walk.txt"; then
    FAILURES+=("screen walk: $(grep -m1 -E '^(java|junit|org\.junit|kotlin)\.[A-Za-z.]*(Error|Exception)|shortMsg=|Process crashed' "$LOGS/walk.txt" || echo "did not pass") (log: ${LOGS#"$ROOT"/}/walk.txt)")
    sed -n '/^INSTRUMENTATION_STATUS: stack=/,/^INSTRUMENTATION_STATUS_CODE/p' "$LOGS/walk.txt" | head -40 >>"$TRACES"
  fi
fi
ds settings put system font_scale 1.0 >/dev/null

# ---- 2. monkey seeds, each followed by process death ------------------------------------------------
PLANTED=false
for entry in "${SEEDS[@]}"; do
  IFS='|' read -r seed what font night finish rotation <<<"$entry"
  if [[ $(left) -lt 75 ]]; then
    FAILURES+=("seed $seed ($what): not run, the ten minutes ran out")
    continue
  fi
  fresh_app
  ds settings put system font_scale "$font" >/dev/null
  ds cmd uimode night "$night" >/dev/null
  ds settings put global always_finish_activities "$finish" >/dev/null
  ds settings put system accelerometer_rotation 0 >/dev/null
  ds settings put system user_rotation 0 >/dev/null
  awake
  ds am start -W -a android.intent.action.MAIN -c android.intent.category.LAUNCHER -n "$APP/$ACTIVITY" >/dev/null
  sleep 2
  echo "crash-smoke: [$(elapsed) s] monkey seed $seed, $EVENTS events ($what)"
  if [[ "${CRASH_SMOKE_PLANT:-}" == 1 && "$PLANTED" == false ]]; then
    PLANTED=true
    (sleep 8; dev shell am crash "$APP" >/dev/null 2>&1) &
  fi
  # No system keys (Home or power would leave the app for the rest of the run); app switches bring
  # it back to its launcher screen now and then.
  timeout $(( $(left) - 20 )) "$ADB" -s "$SERIAL" shell monkey -p "$APP" -s "$seed" --throttle 50 \
    --pct-syskeys 0 --pct-appswitch 2 --pct-rotation "$rotation" -v "$EVENTS" >"$LOGS/monkey-$seed.log" 2>&1
  rc=$?
  tr -d '\r' <"$LOGS/monkey-$seed.log" >"$LOGS/monkey-$seed.txt"
  wait 2>/dev/null
  if found_crashes "seed $seed ($what)"; then
    continue
  fi
  if grep -qE '^// (CRASH|NOT RESPONDING): '"$APP"'\b' "$LOGS/monkey-$seed.txt"; then
    FAILURES+=("seed $seed ($what): $(grep -m1 -E '^// (CRASH|NOT RESPONDING): ' "$LOGS/monkey-$seed.txt")")
    grep -A 30 -E '^// (CRASH|NOT RESPONDING): ' "$LOGS/monkey-$seed.txt" | sed "1i === seed $seed (monkey)" >>"$TRACES"
    continue
  fi
  if [[ $rc -eq 124 ]]; then
    FAILURES+=("seed $seed ($what): monkey did not finish in time (log: ${LOGS#"$ROOT"/}/monkey-$seed.txt)")
    continue
  fi
  if ! grep -q '^// Monkey finished' "$LOGS/monkey-$seed.txt"; then
    FAILURES+=("seed $seed ($what): monkey stopped early: $(tail -n 1 "$LOGS/monkey-$seed.txt") (log: ${LOGS#"$ROOT"/}/monkey-$seed.txt)")
    continue
  fi
  # Process death where the monkey left the app: Home, kill, reopen; it restores its saved state.
  ds input keyevent KEYCODE_HOME >/dev/null
  sleep 1
  ds am kill "$APP" >/dev/null
  sleep 1
  ds am start -W -a android.intent.action.MAIN -c android.intent.category.LAUNCHER -n "$APP/$ACTIVITY" >/dev/null
  sleep 4
  found_crashes "seed $seed, reopened after process death" && continue
  if [[ -z "$(ds pidof "$APP")" ]]; then
    FAILURES+=("seed $seed: the app was not running after it was reopened following process death")
  fi
done
ds am force-stop "$APP" >/dev/null

# ---- the result ---------------------------------------------------------------------------------
echo
if [[ ${#FAILURES[@]} -eq 0 ]]; then
  echo "crash-smoke: passed on $SERIAL (API $API) in $(elapsed) s: the screen walk with back gestures and seeds" \
    "$(printf '%s ' "${SEEDS[@]%%|*}")with $EVENTS events each; no FATAL exception and no ANR."
  exit 0
fi
echo "crash-smoke: FAILED on $SERIAL (API $API) after $(elapsed) s (logs: ${LOGS#"$ROOT"/}):"
printf '  %s\n' "${FAILURES[@]}"
echo "Replay a seed: adb shell monkey -p $APP -s <seed> --throttle 50 --pct-syskeys 0 --pct-appswitch 2 -v $EVENTS"
if [[ -s "$TRACES" ]]; then
  echo "First trace:"
  awk '/^=== / { n++ } n == 1' "$TRACES" | head -n 30
fi
exit 1
