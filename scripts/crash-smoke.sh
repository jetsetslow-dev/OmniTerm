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
# details are at the end). 2: it could not start (no device, app missing). 3: no crash, but a
# device setting it changed did not go back (listed at the end). Nothing is run twice.
#
# Every phase starts from cleared app data:
#   1. E2eAppSurfaceStressTest's no-host walk at font scale 2.0: every screen, subtab and theme,
#      rotation, then a back gesture, cancelled and completed, on every screen and on the dialogs
#      the app opens by itself; with E2ePredictiveBackPopupTest, which checks that the device sends
#      predictive back gestures (a pop-up closing during one crashed v0.9.300).
#   2. monkey with fixed seeds, each under its own device setup (below), then process death: Home,
#      `am kill`, and the app reopened from the launcher so it restores its saved state.
# It notes the device's settings first (the radios, airplane mode, location, Do Not Disturb,
# gesture navigation, predictive back, font scale, dark mode, rotation, brightness, screen timeout,
# animation scales, "Don't keep activities"), keeps the notification shade shut while it runs, and
# puts them all back when it ends, however it ends; one that does not go back fails it. On API 35
# predictive back for an app that has not opted in needs a debug property that Android reads only
# as it starts, so on a rootable device (an emulator) without it the smoke restarts the device once
# (about a minute); a phone's user build runs the back gestures as plain back.
#
# During each monkey seed a perfetto trace runs on the device (when it has perfetto). If the app
# has an ANR, the smoke still FAILS, and it also saves what is needed to classify it, into
# <logs>/anr-<seed>/: the trace, SurfaceFlinger and composer stacks, the whole logcat, the ANR
# files and the host's load. When the app's threads show the ViewRootImpl deadlock of Android 15's
# first builds (docs/agents/device-validation.md), it prints a hint that names it.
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
MONKEY_FLAGS="--throttle 50 --pct-syskeys 0 --pct-appswitch 2 --ignore-crashes --ignore-timeouts"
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
# Every device command has a time limit: one that never returned once held a gate for two hours.
dev() {
  local limit=60
  [[ "$1" == wait-for-device || "$1" == reboot ]] && limit=180
  timeout "$limit" "$ADB" -s "$SERIAL" "$@"
}
ds() { dev shell "$@" 2>/dev/null | tr -d '\r'; }
source "$ROOT/scripts/adb-root.sh"  # be_root (U7-9)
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
# Everything the smoke or monkey can change on the device is noted here and put back when the smoke
# ends, however it ends, then read again: a setting that did not go back fails the smoke (exit 3
# when nothing else failed), since a device left in another state misleads every test after it.
# Monkey once opened the quick settings and turned on airplane mode and Do Not Disturb and the
# brightness down, which cut the network for every suite that ran after the smoke.
PLAIN_SETTINGS=(
  "system font_scale" "global always_finish_activities" "system accelerometer_rotation"
  "system user_rotation" "system screen_brightness" "system screen_brightness_mode"
  "system screen_off_timeout" "global window_animation_scale" "global transition_animation_scale"
  "global animator_duration_scale"
)
declare -A WAS=()
for setting in "${PLAIN_SETTINGS[@]}"; do
  WAS[$setting]="$(ds settings get $setting)"
done
# No font scale set is a scale of 1.0, and Android 14 writes that 1.0 itself once the setting is deleted.
[[ "${WAS[system font_scale]}" == null ]] && WAS[system font_scale]=1.0
# The ones set by a command rather than `settings put`, in the order they are put back (airplane
# mode first: it switches the radios after it).
STATES=(airplane wifi data bluetooth location dnd night nav)
state_of() {
  case "$1" in
    airplane) ds settings get global airplane_mode_on ;;
    wifi) if ds cmd wifi status | grep -q '^Wifi is enabled'; then echo on; else echo off; fi ;;
    data) ds settings get global mobile_data ;;
    bluetooth) ds settings get global bluetooth_on ;;
    location) ds cmd location is-location-enabled ;;
    dnd) ds settings get global zen_mode ;;
    night) ds cmd uimode night | sed -n 's/^Night mode: //p' ;;
    nav) ds settings get secure navigation_mode ;;
  esac
}
set_state() { # $1 the name, $2 a value state_of gave for it
  local on=disable
  [[ "$2" == 1 || "$2" == on ]] && on=enable
  case "$1" in
    airplane) ds cmd connectivity airplane-mode "$on" ;;
    wifi) ds svc wifi "$on" ;;
    data) ds svc data "$on" ;;
    bluetooth) ds svc bluetooth "$on" ;;
    location) ds cmd location set-location-enabled "$2" ;;
    dnd)
      case "$2" in
        1) ds cmd notification set_dnd priority ;;
        2) ds cmd notification set_dnd none ;;
        3) ds cmd notification set_dnd alarms ;;
        *) ds cmd notification set_dnd off ;;
      esac ;;
    night) ds cmd uimode night "$2" ;;
    nav)
      case "$2" in
        0) ds cmd overlay enable-exclusive --category com.android.internal.systemui.navbar.threebutton ;;
        1) ds cmd overlay enable-exclusive --category com.android.internal.systemui.navbar.twobutton ;;
        *) ds cmd overlay enable-exclusive --category com.android.internal.systemui.navbar.gestural ;;
      esac ;;
  esac >/dev/null
}
declare -A WAS_STATE=()
for name in "${STATES[@]}"; do
  WAS_STATE[$name]="$(state_of "$name")"
done
WAS_PREDICTIVE=""
ROOTED=false

noted() { [[ -n "${WAS_STATE[$1]}" && "${WAS_STATE[$1]}" != null ]]; } # this device has it

# After each seed: the connection and the alerts as they were, so the rest of the run has them.
radios_back() {
  local name now
  for name in airplane wifi data bluetooth location dnd; do
    noted "$name" || continue
    now="$(state_of "$name")"
    [[ "$now" == "${WAS_STATE[$name]}" ]] && continue
    echo "crash-smoke: $name changed (was ${WAS_STATE[$name]}, now $now); putting it back"
    set_state "$name" "${WAS_STATE[$name]}"
  done
}

restore() {
  local rc=$? name setting now bad=()
  trap - EXIT
  kill "$WATCHDOG" 2>/dev/null
  [[ -n "$WATCH_PID" ]] && kill "$WATCH_PID" 2>/dev/null
  if [[ -f "$LOGS/.watchdog" ]]; then
    echo "crash-smoke: FAILED on $SERIAL: it did not finish within $((BUDGET_S + 120)) s; it was in: $PHASE"
    rc=1
  fi
  ds cmd statusbar send-disable-flag none >/dev/null
  for name in "${STATES[@]}"; do
    noted "$name" || continue
    [[ "$(state_of "$name")" == "${WAS_STATE[$name]}" ]] || set_state "$name" "${WAS_STATE[$name]}"
  done
  for setting in "${PLAIN_SETTINGS[@]}"; do
    if [[ "${WAS[$setting]}" == null ]]; then
      ds settings delete $setting >/dev/null
    else
      ds settings put $setting "${WAS[$setting]}" >/dev/null
    fi
  done
  if [[ "$ROOTED" == true ]] && be_root; then
    ds setprop persist.wm.debug.predictive_back_always_enforce "${WAS_PREDICTIVE:-0}" >/dev/null
  fi
  # Read it all again; the radios take a few seconds to settle.
  for _ in $(seq 1 20); do
    bad=()
    for name in "${STATES[@]}"; do
      noted "$name" || continue
      now="$(state_of "$name")"
      [[ "$now" == "${WAS_STATE[$name]}" ]] || bad+=("$name: was ${WAS_STATE[$name]}, now $now")
    done
    for setting in "${PLAIN_SETTINGS[@]}"; do
      now="$(ds settings get $setting)"
      [[ "$now" == "${WAS[$setting]}" ]] || bad+=("$setting: was ${WAS[$setting]}, now $now")
    done
    if [[ "$ROOTED" == true ]]; then
      now="$(ds getprop persist.wm.debug.predictive_back_always_enforce)"
      [[ "$now" == "${WAS_PREDICTIVE:-0}" || ( -z "$WAS_PREDICTIVE" && -z "$now" ) ]] ||
        bad+=("persist.wm.debug.predictive_back_always_enforce: was ${WAS_PREDICTIVE:-unset}, now $now")
    fi
    [[ ${#bad[@]} -eq 0 ]] && break
    sleep 1
  done
  if [[ ${#bad[@]} -gt 0 ]]; then
    echo "crash-smoke: FAILED to put $SERIAL back as it was; these did not go back:"
    printf '  %s\n' "${bad[@]}"
    [[ $rc -eq 0 ]] && rc=3
  fi
  exit "$rc"
}
WATCHDOG="" PHASE="starting" WATCH_PID=""
trap restore EXIT
trap 'exit 130' INT
trap 'exit 143' TERM HUP
# The whole smoke ends in its ten minutes and two more: past that, a watchdog stops it and says in
# which phase, and the device is still put back.
( sleep $((BUDGET_S + 120)); : >"$LOGS/.watchdog"; kill -TERM $$ 2>/dev/null ) &
WATCHDOG=$!

awake() {
  ds settings put system screen_off_timeout 2147483647 >/dev/null
  ds input keyevent KEYCODE_WAKEUP >/dev/null
  ds wm dismiss-keyguard >/dev/null
  ds am broadcast -a android.intent.action.CLOSE_SYSTEM_DIALOGS >/dev/null
}

# Gesture navigation, and predictive back for this app (API 35 needs the debug property, which
# needs root; an emulator's google_apis image allows it, a phone's user build does not).
if be_root; then
  for _ in $(seq 1 30); do [[ "$(ds getprop sys.boot_completed)" == 1 ]] && break; sleep 1; done
  ROOTED=true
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
    # The restart dropped adb's root; the ANR evidence needs it (debuggerd's stacks, /data/anr).
    be_root || echo "crash-smoke: no root on $SERIAL after the restart, so an ANR's stacks and files are not saved."
  fi
  PREDICTIVE=yes
elif [[ "$API" -ge 36 ]]; then
  PREDICTIVE=yes
else
  echo "crash-smoke: no root on $SERIAL, so predictive back is not forced on; back gestures run as plain back."
fi
ds cmd overlay enable-exclusive --category com.android.internal.systemui.navbar.gestural >/dev/null
for _ in $(seq 1 20); do [[ "$(ds settings get secure navigation_mode)" == 2 ]] && break; sleep 0.5; done
# The notification shade and quick settings stay shut: monkey stays in the app, not in the device's
# settings.
ds cmd statusbar send-disable-flag statusbar-expansion >/dev/null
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
LAST_ANR=false
found_crashes() {
  local where="$1" crash anr
  LAST_ANR=false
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
  [[ -n "$anr" ]] && FAILURES+=("$where: ANR in $APP") && LAST_ANR=true
  return 0
}

# ---- ANR diagnostics -----------------------------------------------------------------------------
# A trace of the device while monkey runs, and, when the app has an ANR, what is needed to say why.
# Nothing here changes the verdict: an ANR fails the smoke whatever these find.
PF_OUT=/data/misc/perfetto-traces/crash-smoke.pftrace
PF_CONF='buffers { size_kb: 98304 fill_policy: RING_BUFFER }
buffers { size_kb: 8192 fill_policy: RING_BUFFER }
data_sources { config { name: "linux.ftrace" target_buffer: 0 ftrace_config {
  ftrace_events: "sched/sched_switch" ftrace_events: "sched/sched_waking" ftrace_events: "sched/sched_blocked_reason"
  atrace_categories: "gfx" atrace_categories: "view" atrace_categories: "wm" atrace_categories: "input"
  atrace_categories: "hal" atrace_categories: "am" atrace_categories: "binder_driver"
  atrace_apps: "*" } } }
data_sources { config { name: "android.surfaceflinger.frametimeline" target_buffer: 1 } }
data_sources { config { name: "linux.process_stats" target_buffer: 1 process_stats_config { scan_all_processes_on_start: true } } }
duration_ms: 600000'
PF_PID="" ANR_BEFORE=""

pf_start() { # perfetto on the device, if it has it; failure only means no trace
  PF_PID=""
  [[ -n "$(ds 'command -v perfetto')" ]] || return 0
  dev shell "rm -f $PF_OUT" >/dev/null 2>&1
  PF_PID="$(printf '%s\n' "$PF_CONF" | dev shell perfetto --background --txt -c - -o "$PF_OUT" 2>/dev/null | tr -d '\r' | tail -n 1)"
  [[ "$PF_PID" =~ ^[0-9]+$ ]] || PF_PID=""
}

host_load() { # $1 the file
  { uptime; echo; cat /proc/pressure/cpu 2>/dev/null; echo; top -b -n1 -w 200 2>/dev/null | head -n 25; } >"$1" 2>&1
}

# While monkey runs: the first moment the app has an ANR, take the stacks of SurfaceFlinger, the
# composer and the app. What blocks the app is often over within seconds, so this cannot wait for
# monkey to finish.
anr_watch() { # $1 the directory
  local dir="$1" sf hw ap
  until dev logcat -d -b events 2>/dev/null | grep -qE "am_anr.*[[,]$APP[],]"; do sleep 1; done
  mkdir -p "$dir"
  date +%T >"$dir/anr-seen.txt"
  host_load "$dir/host-at-anr.txt"
  sf="$(ds pidof surfaceflinger)"
  hw="$(ds pidof android.hardware.graphics.composer3-service.ranchu)"
  [[ -n "$hw" ]] || hw="$(ds pidof -s composer)"
  ap="$(ds pidof "$APP")"
  for pair in "sf:$sf" "composer:$hw" "app:$ap"; do
    [[ -n "${pair#*:}" ]] && timeout 30 "$ADB" -s "$SERIAL" shell debuggerd -b "${pair#*:}" >"$dir/${pair%%:*}-stacks.txt" 2>&1
  done
  timeout 30 "$ADB" -s "$SERIAL" shell dumpsys SurfaceFlinger >"$dir/sf-dump.txt" 2>&1
  : >"$dir/.stacks-done"
}

watch_start() { # $1 the seed
  rm -rf "$LOGS/anr-$1"
  ANR_BEFORE="$(ds ls /data/anr)" # an earlier run's files are not this seed's evidence
  anr_watch "$LOGS/anr-$1" &
  WATCH_PID=$!
}

# True when an ANR file shows the app in the deadlock of Android 15's first builds: the main thread
# closes a window while it holds that ViewRootImpl's lock and waits for the render thread, which
# waits for a buffer whose release sits behind a binder thread that wants the same lock.
app_start_deadlock() { # $1 the ANR file
  awk -v app="$APP" '
    /^----- pid / { mine = 0 }
    /^Cmd line: / { mine = ($3 == app) }
    !mine { next }
    /^"/ { inmain = /^"main" / }
    inmain && /RenderProxy::destroy/ { closing = 1 }
    sending && /waiting to lock .*android\.view\.ViewRootImpl\) held by thread 1$/ { blocked = 1 }
    { sending = /ViewRootImpl\.maybeSendAppStartTimes\(/ }
    END { exit !(closing && blocked) }' "$1"
}

# After monkey: stop the trace and the watcher; with an ANR keep the evidence and print the hint.
# $1 the seed, $2 true when found_crashes saw an ANR.
anr_finish() {
  local seed="$1" dir="$LOGS/anr-$1" i f deadlock=false
  if [[ -n "$WATCH_PID" ]]; then
    for i in $(seq 1 40); do [[ -e "$dir/.stacks-done" || ! -d "$dir" ]] && break; sleep 1; done
    kill "$WATCH_PID" 2>/dev/null; wait "$WATCH_PID" 2>/dev/null
    WATCH_PID=""
  fi
  [[ -n "$PF_PID" ]] && dev shell kill -TERM "$PF_PID" >/dev/null 2>&1
  if [[ "$2" != true && ! -d "$dir" ]] && ! grep -qE '^// NOT RESPONDING: '"$APP"'\b' "$LOGS/monkey-$seed.txt" 2>/dev/null; then
    [[ -n "$PF_PID" ]] && dev shell "rm -f $PF_OUT" >/dev/null 2>&1
    PF_PID=""
    return 0
  fi
  mkdir -p "$dir"
  [[ -n "$PF_PID" ]] && sleep 6 # the trace is written out after the stop
  PF_PID=""
  dev pull "$PF_OUT" "$dir/trace.pftrace" >/dev/null 2>&1
  dev shell "rm -f $PF_OUT" >/dev/null 2>&1
  dev logcat -d -b all >"$dir/logcat-all.txt" 2>&1
  host_load "$dir/host-at-end.txt"
  nproc >"$dir/host-cpus.txt" 2>&1
  for f in $(ds ls /data/anr); do
    [[ "$f" == *anr_* ]] && grep -qxF "$f" <<<"$ANR_BEFORE" && continue
    dev pull "/data/anr/$f" "$dir/" >/dev/null 2>&1
  done
  for f in "$dir"/anr_* "$dir"/temp_anr_*; do
    [[ -f "$f" ]] || continue
    app_start_deadlock "$f" && deadlock=true
  done
  echo "crash-smoke: ANR evidence for seed $seed saved in ${dir#"$ROOT"/}"
  if [[ "$deadlock" == true ]]; then
    echo "crash-smoke: HINT: this is a deadlock inside Android 15's first builds, not app code: a window closed while"
    echo "  its first frame was being shown, and ViewRootImpl.maybeSendAppStartTimes waits for the lock that the"
    echo "  closing main thread holds. Fixed in android-15.0.0_r6 (docs/agents/device-validation.md)."
    echo "  The smoke still FAILS; never rerun it until it passes."
  fi
}

# ---- 1. the no-host walk with back gestures ---------------------------------------------------------
fresh_app
ds settings put system font_scale 2.0 >/dev/null
awake
echo "crash-smoke: [$(elapsed) s] the screen walk with back gestures (font scale 2.0, predictive back: $PREDICTIVE)"
PHASE="the screen walk"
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
  PHASE="monkey seed $seed"
  PLANT_PID=""
  if [[ "${CRASH_SMOKE_PLANT:-}" == 1 && "$PLANTED" == false ]]; then
    PLANTED=true
    (sleep 8; dev shell am crash "$APP" >/dev/null 2>&1) &
    PLANT_PID=$!
  fi
  # No system keys (Home or power would leave the app for the rest of the run); app switches bring
  # it back to its launcher screen now and then. Monkey goes on past a crash or ANR (the launcher
  # once crashed on a rotation and ended seed 31337 early): the app's own are read from the logs
  # below, and another app's is only noted.
  pf_start
  watch_start "$seed"
  timeout $(( $(left) - 20 )) "$ADB" -s "$SERIAL" shell monkey -p "$APP" -s "$seed" $MONKEY_FLAGS \
    --pct-rotation "$rotation" -v "$EVENTS" >"$LOGS/monkey-$seed.log" 2>&1
  rc=$?
  tr -d '\r' <"$LOGS/monkey-$seed.log" >"$LOGS/monkey-$seed.txt"
  [[ -n "$PLANT_PID" ]] && wait "$PLANT_PID" 2>/dev/null
  PHASE="after monkey seed $seed"
  radios_back
  found_crashes "seed $seed ($what)" && crashed=true || crashed=false
  anr_finish "$seed" "$LAST_ANR"
  if [[ "$crashed" == true ]]; then
    continue
  fi
  if grep -qE '^// (CRASH|NOT RESPONDING): '"$APP"'\b' "$LOGS/monkey-$seed.txt"; then
    FAILURES+=("seed $seed ($what): $(grep -m1 -E '^// (CRASH|NOT RESPONDING): '"$APP"'\b' "$LOGS/monkey-$seed.txt")")
    grep -A 30 -E '^// (CRASH|NOT RESPONDING): '"$APP"'\b' "$LOGS/monkey-$seed.txt" | sed "1i === seed $seed (monkey)" >>"$TRACES"
    continue
  fi
  grep -E '^// (CRASH|NOT RESPONDING): ' "$LOGS/monkey-$seed.txt" | sort -u | while read -r other; do
    echo "crash-smoke: note: during seed $seed another app, not this one: ${other#// } (log: ${LOGS#"$ROOT"/}/monkey-$seed.txt)"
  done
  if [[ $rc -eq 124 ]]; then
    FAILURES+=("seed $seed ($what): monkey did not finish in time (log: ${LOGS#"$ROOT"/}/monkey-$seed.txt)")
    continue
  fi
  if ! grep -q '^// Monkey finished' "$LOGS/monkey-$seed.txt"; then
    FAILURES+=("seed $seed ($what): monkey stopped early: $(tail -n 1 "$LOGS/monkey-$seed.txt") (log: ${LOGS#"$ROOT"/}/monkey-$seed.txt)")
    continue
  fi
  # Process death where the monkey left the app: Home, kill, reopen; it restores its saved state.
  PHASE="process death after seed $seed"
  ds input keyevent KEYCODE_HOME >/dev/null
  sleep 1
  ds am kill "$APP" >/dev/null
  sleep 1
  ds am start -W -a android.intent.action.MAIN -c android.intent.category.LAUNCHER -n "$APP/$ACTIVITY" >/dev/null
  sleep 4
  # Monkey can leave another app's screen on top of the app's task (seed 4242 opens the file
  # picker): reopening shows that screen, and the app's process starts only once it is left. Back
  # out of it, so the app is recreated under it and gets the picker's cancelled result.
  for _ in 1 2 3; do
    top="$(ds dumpsys activity activities | grep -m1 topResumedActivity | grep -o 'u0 [^/ ]*' | cut -d' ' -f2 || true)"
    [[ -z "$top" || "$top" == "$APP" ]] && break
    echo "crash-smoke: note: after seed $seed, $top was on top of the app; going back to the app"
    ds input keyevent KEYCODE_BACK >/dev/null
    sleep 3
  done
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
echo "Replay a seed: adb shell monkey -p $APP -s <seed> $MONKEY_FLAGS -v $EVENTS"
if [[ -s "$TRACES" ]]; then
  echo "First trace:"
  awk '/^=== / { n++ } n == 1' "$TRACES" | head -n 30
fi
exit 1
