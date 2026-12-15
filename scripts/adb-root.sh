#!/usr/bin/env bash
# Shared by scripts/device-sweep.sh and scripts/crash-smoke.sh (U7-9); source it, do not
# run it. The caller defines dev() (adb -s "$SERIAL" ...) before sourcing.

# adb as root: `adb root` restarts adbd, and a command sent before it is back runs as the shell user
# or not at all (a restored property once stayed as it was), so this waits until adbd is root.
be_root() {
  dev root >/dev/null 2>&1 || return 1
  for _ in $(seq 1 30); do
    dev wait-for-device >/dev/null 2>&1
    [[ "$(dev shell id -u 2>/dev/null | tr -d '\r')" == 0 ]] && return 0
    sleep 1
  done
  return 1
}
