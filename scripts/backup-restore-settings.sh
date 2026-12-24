#!/usr/bin/env bash
# E2eBackupRestoreSettingsTest on one pinned device: its first half changes settings and makes a
# backup, then the app's data is cleared, as on a new install, and its second half restores that
# backup and looks for each setting on its screen.
#
#   ANDROID_SERIAL=<serial> scripts/backup-restore-settings.sh
#
# Needs the debug app and its test app installed: scripts/device-sweep.sh does a clean install of
# both before it runs this. It ERASES the debug app's data. It takes no arguments and never picks a
# device. Exit 0: both halves ran and passed. 1: one failed, was skipped or ran out of time (its log
# is shown). 2: it could not start.
set -uo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
SDK="${ANDROID_HOME:-${ANDROID_SDK_ROOT:-}}"
if [[ -z "$SDK" && -f "$ROOT/local.properties" ]]; then
  SDK="$(sed -n 's/^sdk\.dir=//p' "$ROOT/local.properties" | tail -1)"
fi
ADB="${OMNITERM_ADB:-$(command -v adb || echo "$SDK/platform-tools/adb")}"
APP=com.jetsetslow.omniterm.app.oss
TEST=com.jetsetslow.omniterm.E2eBackupRestoreSettingsTest
BACKUP=files/e2e-settings-backup

if [[ $# -gt 0 || -z "${ANDROID_SERIAL:-}" ]]; then
  echo "backup-restore-settings: takes no arguments; set ANDROID_SERIAL to the device to use." >&2
  exit 2
fi
dev() { timeout 60 "$ADB" -s "$ANDROID_SERIAL" "$@"; }
for pkg in "$APP" "$APP.test"; do
  if ! dev shell pm path "$pkg" 2>/dev/null | grep -q '^package:'; then
    echo "backup-restore-settings: $pkg is not installed on $ANDROID_SERIAL; install the debug app and its tests first." >&2
    exit 2
  fi
done

LOGS="$ROOT/build/backup-restore-settings/$(date +%Y%m%d-%H%M%S)"
mkdir -p "$LOGS"
fail() { echo "backup-restore-settings: $*" >&2; exit 1; }

new_install() { # what a new install has: no data, and here notifications allowed
  [[ "$(dev shell pm clear "$APP" 2>/dev/null | tr -d '\r')" == Success ]] || fail "the app's data could not be cleared"
  dev shell pm grant "$APP" android.permission.POST_NOTIFICATIONS >/dev/null 2>&1
}

half() { # $1 make or check, $2 its test; a skipped test (-4 or -3) is not a pass
  local log="$LOGS/$1.log"
  timeout 300 "$ADB" -s "$ANDROID_SERIAL" shell am instrument -w -r -e omniterm_e2e_backup_settings "$1" \
    -e class "$TEST#$2" "$APP.test/androidx.test.runner.AndroidJUnitRunner" 2>&1 | tr -d '\r' >"$log"
  if ! grep -q '^OK (1 test)' "$log" || grep -qE 'INSTRUMENTATION_STATUS_CODE: -[34]' "$log"; then
    tail -n 40 "$log" >&2
    fail "$2 did not pass (log: ${log#"$ROOT"/})"
  fi
  echo "backup-restore-settings: $2 passed"
}

new_install
half make makeABackupWithTheSettingsChanged
dev exec-out run-as "$APP" cat "$BACKUP" >"$LOGS/backup" && [[ -s "$LOGS/backup" ]] || fail "the backup could not be read off the device"
new_install
dev shell run-as "$APP" mkdir -p files
dev shell "run-as $APP sh -c 'cat > $BACKUP'" <"$LOGS/backup" || fail "the backup could not be put back on the device"
[[ "$(dev exec-out run-as "$APP" cat "$BACKUP" | sha256sum)" == "$(sha256sum <"$LOGS/backup")" ]] ||
  fail "the backup put back differs from the one made"
half check restoreItOnACleanInstallAndSeeEachSettingBack
