#!/usr/bin/env bash
# Pins scripts/device-sweep.sh with stand-ins for adb, test-hosts.sh, Gradle and the tunnel build:
# it refuses to run without a pinned ANDROID_SERIAL or on a device that is not attached, sends every
# adb command to that serial and never an emulator command, runs suites that must not meet the lab
# host before provisioning it and the Access fixture library's last (rebuilding the normal app
# after), reruns a suite once only for a setup failure and says so, marks a suite whose fixture is
# down as not run, runs a script suite (the crash smoke) last on its own clean install with the
# pinned serial, never again, failing the sweep when it fails and skipping it with a note when the
# script is not on the branch, does not run a suite whose short-lived fixture credentials (the Nebula
# lab's certificates, the tailnet key) end before it could finish and names the renew command (with
# --renew-fixtures it renews only through the known test-hosts commands, rechecks, and still leaves
# a suite not run when renewal fails), and prints the table and the results file.
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
WORK="$(mktemp -d)"
trap 'rm -rf "$WORK"' EXIT
fail() { echo "test-device-sweep: $*" >&2; exit 1; }

TREE="$WORK/tree"
mkdir -p "$TREE/scripts" "$TREE/app/build/outputs/apk/openSource/debug" \
  "$TREE/app/build/outputs/apk/androidTest/openSource/debug" "$WORK/bin"
cp "$ROOT/scripts/device-sweep.sh" "$ROOT/scripts/adb-root.sh" "$ROOT/scripts/change-scope.py" "$ROOT/scripts/device-suites.toml" "$TREE/scripts/"
touch "$TREE/app/build/outputs/apk/openSource/debug/app-openSource-debug.apk" \
  "$TREE/app/build/outputs/apk/androidTest/openSource/debug/app-openSource-debug-androidTest.apk"
LOG="$WORK/calls.log"

cat >"$WORK/bin/adb" <<'EOF'
#!/usr/bin/env bash
echo "adb $*" >>"$CALLS"
case "$*" in
  devices) printf 'List of devices attached\nemulator-5582\tdevice\nemulator-5554\tdevice\nphone12345\tdevice\n' ;;
  *"getprop ro.build.version.sdk") echo 35 ;;
  *"getprop ro.product.cpu.abi") echo x86_64 ;;
  *"getprop sys.boot_completed") echo 1 ;;
  *"getprop ro.kernel.qemu") echo "${QEMU_KERNEL:-0}" ;;
  *"getprop ro.boot.qemu") echo "${QEMU_BOOT:-0}" ;;
  *"cmd wifi status") [[ ${WIFI_CONNECTED:-1} == 1 || -f "$(dirname "$CALLS")/wifi-joined" ]] && echo "Wifi is connected" ;;
  *"connect-network"*) touch "$(dirname "$CALLS")/wifi-joined" ;;
  *"id -u") echo 0 ;;
  *"kill -3"*) echo '"main" prio=5 tid=1 Runnable' ;;
  *"dumpsys fingerprint") echo '{"service":"Fingerprint Manager","isUdfps":false,"prints":[{"id":0,"count":'"${BIOMETRIC_ENROLLED:-0}"',"accept":0,"reject":0}]}' ;;
esac
EOF
cat >"$TREE/scripts/test-hosts.sh" <<'EOF'
#!/usr/bin/env bash
if [[ "$1" == status ]]; then
  echo "NAMES STATUS PORTS"
  for name in $UP; do echo "$name Up 1 hour"; done
  exit 0
fi
case "$1" in
  tailnet-phone)
    echo "renew tailnet-phone" >>"$CALLS"
    [[ ${RENEW_FAIL:-} == 1 ]] && { echo "tailnet-phone renewal refused" >&2; exit 1; }
    printf 'OMNITERM_TEST_TS_PHONE_KEY_EXPIRES=%s\n' $(( $(date +%s) + 86400 )) >"$(dirname "$0")/test-hosts/.env"
    exit 0 ;;
  nebula)
    echo "renew nebula" >>"$CALLS"
    [[ ${RENEW_FAIL:-} == 1 ]] && { echo "nebula renewal refused" >&2; exit 1; }
    cp "$(dirname "$0")/test-hosts/.nebula/phone.json.fresh" \
       "$(dirname "$0")/test-hosts/.nebula/phone.json"
    exit 0 ;;
  android|android-clear) exit 0 ;;  # sweep prepare's reverse-port setup: silent no-op here
esac
echo "suite $2 serial=$ANDROID_SERIAL ${*:3}" >>"$CALLS"
seen="$(grep -c "^suite $2 " "$CALLS")"
case "$2" in
  E2eHostSortTest)  # a device-side setup failure the first time
    if [[ "$seen" == 1 ]]; then echo "java.lang.IllegalStateException: No compose hierarchies found in the app"
      echo "Tests run: 1,  Failures: 1"; exit 1; fi ;;
  E2eVpnTunnelTest) echo "java.lang.AssertionError: expected the badge"; echo "Tests run: 2,  Failures: 1"
    echo "== $2: Tests run: 2,  Failures: 1 (0 skipped by their opt-in)"; exit 1 ;;
  E2eUxScreensTest) [[ ${HANG:-} == 1 ]] && { echo "No compose hierarchies found"; sleep 60; } ;;
  E2eAutoRefreshTest)  # U7-5: not a setup failure any more; would pass on a rerun
    if [[ "$seen" == 1 ]]; then echo "SSH Error: connection is closed by foreign host"
      echo "Tests run: 1,  Failures: 1"; exit 1; fi ;;
esac
echo "OK (2 tests)"
echo "== $2: OK (2 tests) (1 skipped by their opt-in)"
EOF
cat >"$TREE/gradlew" <<'EOF'
#!/usr/bin/env bash
echo "gradlew $*" >>"$CALLS"
EOF
cat >"$TREE/scripts/build-tunnel.sh" <<'EOF'
#!/usr/bin/env bash
echo "build-tunnel targets=$OMNITUNNEL_TARGETS $*" >>"$CALLS"
mkdir -p "$(dirname "$2")" && touch "$2"
EOF
cat >"$TREE/scripts/check-tunnel-seam.py" <<'EOF'
import os
open(os.environ["CALLS"], "a").write("seam-check\n")
EOF
chmod +x "$WORK/bin/adb" "$TREE/scripts/test-hosts.sh" "$TREE/gradlew" "$TREE/scripts/build-tunnel.sh"
export CALLS="$LOG" OMNITERM_ADB="$WORK/bin/adb"
ALL_UP="omniterm-test-runtime-docker omniterm-test-direct omniterm-test-runtime-podman omniterm-test-wireguard
  omniterm-test-internal-a omniterm-test-bastion omniterm-test-cloudflare-access omniterm-test-shares"
sweep() { (cd "$TREE" && UP="${UP:-$ALL_UP}" OMNITERM_GRADLEW= OMNITERM_TEST_HOSTS= ./scripts/device-sweep.sh "$@"); }

# No serial: refused before any adb command.
: >"$LOG"
rc=0; out="$(unset ANDROID_SERIAL; sweep --suite host-sort 2>&1)" || rc=$?
[[ $rc -eq 2 && "$out" == *"set ANDROID_SERIAL"* ]] || fail "ran without ANDROID_SERIAL (exit $rc): $out"
[[ ! -s "$LOG" ]] || fail "touched adb without ANDROID_SERIAL: $(cat "$LOG")"
# A serial adb does not list: refused, nothing sent to it.
rc=0; out="$(ANDROID_SERIAL=emulator-9999 sweep --suite host-sort 2>&1)" || rc=$?
[[ $rc -eq 2 && "$out" == *"emulator-9999 is not attached"* ]] || fail "ran on a missing device (exit $rc): $out"
grep -q -- '-s emulator-9999' "$LOG" && fail "sent a command to a device that is not attached"

# Three suites: one meets a setup failure and passes on its one rerun, one passes, one fails for real.
: >"$LOG"
rc=0; out="$(ANDROID_SERIAL=emulator-5582 sweep --suite vpn --suite app-surfaces --suite host-sort --no-build \
  --no-access-fixture --results "$WORK/results.tsv" 2>&1)" || rc=$?
[[ $rc -eq 1 ]] || fail "a failed suite must fail the sweep (exit $rc): $out"
grep '^adb ' "$LOG" | grep -v '^adb devices$' | grep -qv -- '^adb -s emulator-5582 ' &&
  fail "an adb command went to another device: $(grep '^adb ' "$LOG" | grep -v -- '-s emulator-5582' | head -3)"
grep -qE '^adb (-s [^ ]+ )?emu( |$)' "$LOG" && fail "sent an emulator command"
grep -q '^gradlew' "$LOG" && fail "--no-build still built"
grep -q 'screen_off_timeout 2147483647' "$LOG" || fail "did not keep the screen on"
grep -q 'uninstall com.jetsetslow.omniterm.app.oss$' "$LOG" || fail "did not uninstall before installing"
order="$(grep '^suite ' "$LOG" | awk '{ print $2 }' | paste -sd' ' -)"
[[ "$order" == "E2eHostSortTest E2eHostSortTest E2eLabHostProvisioner#provisionLabHost E2eLabHostProvisioner#provisionSplitPersistentHost E2eLabHostProvisioner#trustLabHostKey E2eLabHostProvisioner#provisionLabShares E2eAppSurfaceStressTest E2eVpnTunnelTest" ]] ||
  fail "run order: $order"
grep '^suite ' "$LOG" | grep -qv 'serial=emulator-5582' && fail "a suite ran without the pinned serial"
grep -q '| host-sort | .* | clean, no lab host | 1 | 1 | 0 | .* | passed, rerun once after a setup failure ("No compose hierarchies found") |' <<<"$out" ||
  fail "the rerun is not labelled: $out"
grep -q '| app-surfaces | `omniterm_e2e_surfaces=yes omniterm_e2e_sftp_home` | clean, lab host | 1 | 1 | 0 |' <<<"$out" ||
  fail "executed and skipped counts: $out"
grep -q '| vpn | .* | 2 | 0 | 1 | .* | failed (log: ' <<<"$out" || fail "the failure row: $out"
[[ "$(grep -c '^suite E2eVpnTunnelTest' "$LOG")" == 1 ]] || fail "a real failure was rerun"
[[ "$(sort "$WORK/results.tsv" | paste -sd' ' -)" == "app-surfaces	passed host-sort	passed vpn	failed" ]] ||
  fail "results file: $(cat "$WORK/results.tsv")"

# A suite that never ends: stopped at the limit, failed with the app's threads kept, not run again
# even though its output shows a setup failure, and the next suite still runs.
: >"$LOG"
rc=0; out="$(HANG=1 OMNITERM_SUITE_LIMIT=2 ANDROID_SERIAL=emulator-5582 sweep --suite ux-screens --suite app-surfaces --no-build 2>&1)" || rc=$?
[[ $rc -eq 1 ]] || fail "a hung suite must fail the sweep (exit $rc): $out"
grep -q '| ux-screens | .* | failed: hung, stopped after 2 s (threads: ' <<<"$out" || fail "the hung row: $out"
[[ "$(grep -c '^suite E2eUxScreensTest' "$LOG")" == 1 ]] || fail "a hung suite was rerun"
grep -q 'am force-stop com.jetsetslow.omniterm.app.oss$' "$LOG" || fail "the hung test was left running on the device"
grep -rqs '"main" prio=5' "$TREE"/build/device-sweep/*/ux-screens.threads.txt || fail "no thread dump of the hung suite"
grep -q '| app-surfaces | .* | passed |' <<<"$out" || fail "the suite after a hung one did not run: $out"

# A fixture down: that suite is not run, the others pass, and the sweep says it is incomplete.
: >"$LOG"
rc=0; out="$(UP="omniterm-test-runtime-docker" ANDROID_SERIAL=emulator-5582 sweep --suite app-surfaces --suite vpn --no-build 2>&1)" || rc=$?
[[ $rc -eq 2 ]] || fail "a suite left out must not pass the sweep (exit $rc)"
grep -q '| vpn | .* | not run: fixture down: omniterm-test-wireguard omniterm-test-internal-a omniterm-test-bastion |' <<<"$out" ||
  fail "the fixture-down row: $out"
grep -q '^suite E2eVpnTunnelTest' "$LOG" && fail "ran a suite whose fixture is down"

# OC-U7-ci-tests-1: network-tools scans shares/direct/proxy ports and the terminal-network
# suite drives the proxies and bastion, so neither may run while only runtime-docker is up.
: >"$LOG"
rc=0; out="$(UP="omniterm-test-runtime-docker" ANDROID_SERIAL=emulator-5582 sweep --suite network-tools --no-build 2>&1)" || rc=$?
[[ $rc -eq 2 ]] || fail "network-tools ran while its fixtures were down (exit $rc): $out"
grep -q '| network-tools | .* | not run: fixture down:.*omniterm-test-proxy.*omniterm-test-shares.*omniterm-test-direct.*|' <<<"$out" ||
  fail "the network-tools fixture-down row: $out"
grep -q '^suite E2eNetworkToolsTest' "$LOG" && fail "ran network-tools against a real host service"
: >"$LOG"
rc=0; out="$(UP="omniterm-test-runtime-docker" ANDROID_SERIAL=emulator-5582 sweep --suite terminal-network-recovery-stress --no-build 2>&1)" || rc=$?
[[ $rc -eq 2 ]] || fail "terminal-network-recovery-stress ran while its fixtures were down (exit $rc): $out"
grep -q '| terminal-network-recovery-stress | .* | not run: fixture down:.*omniterm-test-proxy.*omniterm-test-bastion.*omniterm-test-internal-a.*|' <<<"$out" ||
  fail "the terminal-network-recovery-stress fixture-down row: $out"
grep -q '^suite E2eTerminalNetworkRecoveryStressTest' "$LOG" && fail "ran terminal-network-recovery-stress against a real host service"

# The Access fixture library: built for the device's ABI, its own install and lab host, last; then
# the normal app is built again and checked for the seam.
: >"$LOG"
rc=0; out="$(ANDROID_SERIAL=emulator-5582 sweep --suite access --suite app-surfaces 2>&1)" || rc=$?
[[ $rc -eq 0 ]] || fail "the Access run failed (exit $rc): $out"
steps="$(grep -E '^(gradlew|build-tunnel|seam-check|suite)' "$LOG" | sed -E 's/^gradlew .*-Pomniterm.tunnelAar=.*/fixture-build/; s/^(gradlew) .*/\1/; s/^(build-tunnel targets=[^ ]+).*/\1/; s/^(suite [^ ]+).*/\1/' | paste -sd'|' -)"
[[ "$steps" == "gradlew|suite E2eLabHostProvisioner#provisionLabHost|suite E2eLabHostProvisioner#provisionSplitPersistentHost|suite E2eLabHostProvisioner#trustLabHostKey|suite E2eLabHostProvisioner#provisionLabShares|suite E2eAppSurfaceStressTest|build-tunnel targets=android/amd64|fixture-build|suite E2eLabHostProvisioner#provisionLabHost|suite E2eLabHostProvisioner#provisionSplitPersistentHost|suite E2eLabHostProvisioner#trustLabHostKey|suite E2eLabHostProvisioner#provisionLabShares|suite E2eCloudflareAccessTunnelTest|gradlew|seam-check" ]] ||
  fail "Access sequence: $steps"
grep -q '| access | .* | clean, Access fixture library, lab host | 1 | 1 | 0 |' <<<"$out" || fail "the Access row: $out"

# The crash smoke, a script suite. Not on the branch: skipped with a note, and the sweep still passes.
: >"$LOG"
rc=0; out="$(ANDROID_SERIAL=emulator-5582 sweep --suite crash-smoke --suite app-surfaces --no-build --results "$WORK/results.tsv" 2>&1)" || rc=$?
[[ $rc -eq 0 ]] || fail "a missing crash smoke script must not fail the sweep (exit $rc): $out"
grep -q '| crash-smoke | `` | - | 0 | 0 | 0 | 0 s | skipped: scripts/crash-smoke.sh is not on this branch yet |' <<<"$out" ||
  fail "the skipped crash smoke row: $out"
grep -q 'scripts/crash-smoke.sh is not on this branch yet; crash-smoke is skipped' <<<"$out" || fail "no note for the missing script"
[[ "$(sort "$WORK/results.tsv" | paste -sd' ' -)" == "app-surfaces	passed crash-smoke	skipped" ]] ||
  fail "results with the crash smoke skipped: $(cat "$WORK/results.tsv")"
# On the branch and passing: run last, after a clean install of its own, with the pinned serial.
cat >"$TREE/scripts/crash-smoke.sh" <<'EOF'
#!/usr/bin/env bash
echo "crash-smoke serial=$ANDROID_SERIAL args=$#" >>"$CALLS"
echo "crash smoke: no FATAL, no ANR"
EOF
chmod +x "$TREE/scripts/crash-smoke.sh"
: >"$LOG"
rc=0; out="$(ANDROID_SERIAL=emulator-5582 sweep --suite crash-smoke --suite app-surfaces 2>&1)" || rc=$?
[[ $rc -eq 0 ]] || fail "a passing crash smoke failed the sweep (exit $rc): $out"
steps="$(grep -E '^(gradlew|crash-smoke|suite|adb -s emulator-5582 uninstall com.jetsetslow.omniterm.app.oss$)' "$LOG" | sed -E 's/^(gradlew|suite [^ ]+|adb).*/\1/' | paste -sd'|' -)"
[[ "$steps" == "gradlew|adb|suite E2eLabHostProvisioner#provisionLabHost|suite E2eLabHostProvisioner#provisionSplitPersistentHost|suite E2eLabHostProvisioner#trustLabHostKey|suite E2eLabHostProvisioner#provisionLabShares|suite E2eAppSurfaceStressTest|adb|crash-smoke serial=emulator-5582 args=0" ]] ||
  fail "crash smoke sequence: $steps"
grep -q '| crash-smoke | `` | clean, no lab host | 1 | 0 | 0 | .* | passed |' <<<"$out" || fail "the crash smoke row: $out"
# Failing (the negative control): the sweep fails, the script is not run again, its trace is shown.
cat >"$TREE/scripts/crash-smoke.sh" <<'EOF'
#!/usr/bin/env bash
echo "crash-smoke serial=$ANDROID_SERIAL" >>"$CALLS"
echo "seed 4242: FATAL EXCEPTION: main"
echo "isn't responding"
exit 1
EOF
: >"$LOG"
rc=0; out="$(ANDROID_SERIAL=emulator-5582 sweep --suite crash-smoke --no-build 2>&1)" || rc=$?
[[ $rc -eq 1 ]] || fail "a failing crash smoke must fail the sweep (exit $rc): $out"
[[ "$(grep -c '^crash-smoke ' "$LOG")" == 1 ]] || fail "the crash smoke ran again after failing"
grep -q 'seed 4242: FATAL EXCEPTION: main' <<<"$out" || fail "the failing crash smoke's trace is not shown: $out"
grep -q '| crash-smoke | `` | clean, no lab host | 1 | 0 | 1 | .* | failed (log: ' <<<"$out" || fail "the failed crash smoke row: $out"
rm "$TREE/scripts/crash-smoke.sh"

# Short-lived fixture credentials: a suite that takes one ending before the sweep could finish is
# not run, with the command that renews it; never run and failed. Stand-in Nebula V2 certificates
# carry only the fields read (the details' NotBefore and NotAfter).
nebula_config() { # nebula_config <CA NotAfter> <certificate NotAfter> (Unix seconds)
  python3 -I - "$1" "$2" >"$TREE/scripts/test-hosts/.nebula/phone.json" <<'PY'
import base64, json, sys
tlv = lambda tag, body: bytes([tag]) + (bytes([len(body)]) if len(body) < 128 else bytes([0x81, len(body)])) + body
def pem(not_after):
    details = tlv(0x80, b"OmniTerm disposable lab CA") + tlv(0x85, (not_after - 86400).to_bytes(4, "big")) + tlv(0x86, not_after.to_bytes(4, "big"))
    der = tlv(0x30, tlv(0xA0, details) + tlv(0x82, bytes(32)) + tlv(0x83, bytes(64)))
    return "-----BEGIN NEBULA CERTIFICATE V2-----\n" + base64.b64encode(der).decode() + "\n-----END NEBULA CERTIFICATE V2-----\n"
print(json.dumps({"pki": {"ca": pem(int(sys.argv[1])), "cert": pem(int(sys.argv[2]))}}))
PY
}
NOW=$(date +%s)
mkdir -p "$TREE/scripts/test-hosts/.nebula"
NEBULA_UP="$ALL_UP omniterm-test-nebula omniterm-test-headscale omniterm-test-tailnet-router"
# The fresh configuration the stand-in's `nebula` renewal copies into place.
nebula_config $((NOW + 86400)) $((NOW + 82800))
mv "$TREE/scripts/test-hosts/.nebula/phone.json" "$TREE/scripts/test-hosts/.nebula/phone.json.fresh"
# An expired CA (the negative control): not run, nothing sent to the device for it.
nebula_config $((NOW - 3600)) $((NOW + 86400))
: >"$LOG"
rc=0; out="$(UP="$NEBULA_UP" ANDROID_SERIAL=emulator-5582 OMNITERM_RENEW_FIXTURES= sweep --suite nebula --suite app-surfaces --no-build 2>&1)" || rc=$?
[[ $rc -eq 2 ]] || fail "a suite with an expired CA must leave the sweep incomplete, not failed (exit $rc): $out"
grep -q '| nebula | .* | not run: fixture credentials expired — run ./scripts/test-hosts.sh nebula (nebula_config valid until [0-9-]* [0-9:]*) |' <<<"$out" ||
  fail "the expired-CA row: $out"
grep -q 'device-sweep: fixture credentials expired (nebula_config valid until .*); renew them with ./scripts/test-hosts.sh nebula' <<<"$out" ||
  fail "no note naming the renew command: $out"
grep -q '^suite E2eNebulaTunnelTest' "$LOG" && fail "ran a suite whose CA expired"
grep -q '| app-surfaces | .* | passed |' <<<"$out" || fail "a suite without that credential did not run: $out"
# A configuration whose certificates cannot be read is not run either, and says so.
printf '{' >"$TREE/scripts/test-hosts/.nebula/phone.json"
rc=0; out="$(UP="$NEBULA_UP" ANDROID_SERIAL=emulator-5582 OMNITERM_RENEW_FIXTURES= sweep --suite nebula --no-build 2>&1)" || rc=$?
[[ $rc -eq 2 && "$out" == *"not run: fixture credentials expired — run ./scripts/test-hosts.sh nebula (nebula_config unreadable)"* ]] ||
  fail "an unreadable Nebula configuration (exit $rc): $out"
# A certificate that ends before the sweep could finish (its seconds and the build margin) counts too.
nebula_config $((NOW + 86400)) $((NOW + 600))
rc=0; out="$(UP="$NEBULA_UP" ANDROID_SERIAL=emulator-5582 OMNITERM_RENEW_FIXTURES= sweep --suite nebula --no-build 2>&1)" || rc=$?
[[ $rc -eq 2 && "$out" == *"not run: fixture credentials expired"* ]] || fail "a certificate ending mid-sweep (exit $rc): $out"
# Fresh: it runs.
nebula_config $((NOW + 86400)) $((NOW + 82800))
: >"$LOG"
rc=0; out="$(UP="$NEBULA_UP" ANDROID_SERIAL=emulator-5582 sweep --suite nebula --no-build 2>&1)" || rc=$?
[[ $rc -eq 0 ]] && grep -q '^suite E2eNebulaTunnelTest' "$LOG" || fail "fresh certificates did not run the suite (exit $rc): $out"
# The tailnet key's recorded end: past, not run; ahead, run.
printf 'OMNITERM_TEST_TS_PHONE_KEY_EXPIRES=%s\n' $((NOW - 60)) >"$TREE/scripts/test-hosts/.env"
: >"$LOG"
rc=0; out="$(UP="$NEBULA_UP" ANDROID_SERIAL=emulator-5582 OMNITERM_RENEW_FIXTURES= sweep --suite tailscale --no-build 2>&1)" || rc=$?
[[ $rc -eq 2 ]] && grep -q '| tailscale | .* | not run: fixture credentials expired — run ./scripts/test-hosts.sh tailnet-phone (ts_key valid until ' <<<"$out" ||
  fail "an expired tailnet key (exit $rc): $out"
grep -q '^suite E2eTailscaleTunnelTest' "$LOG" && fail "ran a suite whose tailnet key expired"
printf 'OMNITERM_TEST_TS_PHONE_KEY_EXPIRES=%s\n' $((NOW + 86400)) >"$TREE/scripts/test-hosts/.env"
: >"$LOG"
rc=0; out="$(UP="$NEBULA_UP" ANDROID_SERIAL=emulator-5582 sweep --suite tailscale --no-build 2>&1)" || rc=$?
[[ $rc -eq 0 ]] && grep -q '^suite E2eTailscaleTunnelTest' "$LOG" || fail "a fresh tailnet key did not run the suite (exit $rc): $out"
# Opt-in renewal: both credentials expired, --renew-fixtures renews each through test-hosts.sh,
# rechecks, and only then runs the suites.
nebula_config $((NOW - 3600)) $((NOW + 86400))
printf 'OMNITERM_TEST_TS_PHONE_KEY_EXPIRES=%s\n' $((NOW - 60)) >"$TREE/scripts/test-hosts/.env"
: >"$LOG"
rc=0; out="$(UP="$NEBULA_UP" ANDROID_SERIAL=emulator-5582 sweep --suite nebula --suite tailscale --renew-fixtures --no-build 2>&1)" || rc=$?
[[ $rc -eq 0 ]] || fail "renewed fixture credentials did not run their suites (exit $rc): $out"
grep -q '^renew tailnet-phone$' "$LOG" || fail "the tailnet key was not renewed: $(cat "$LOG")"
grep -q '^renew nebula$' "$LOG" || fail "the Nebula credential was not renewed: $(cat "$LOG")"
awk '/^renew tailnet-phone$/{t=NR} /^renew nebula$/{n=NR} /^suite E2eTailscaleTunnelTest/{ts=NR} /^suite E2eNebulaTunnelTest/{ns=NR} END { exit !(t && n && ts && ns && t < ts && n < ns) }' "$LOG" ||
  fail "a suite ran before its credential was renewed: $(cat "$LOG")"
grep -q '| nebula | .* | passed |' <<<"$out" || fail "the renewed Nebula suite did not pass: $out"
grep -q '| tailscale | .* | passed |' <<<"$out" || fail "the renewed tailnet suite did not pass: $out"
grep -q 'fixture credentials expired (nebula_config' <<<"$out" && fail "a renewed Nebula credential was still reported expired: $out"
# Renewal failing (the negative control): the suite is still not run, never failed as an app failure.
printf 'OMNITERM_TEST_TS_PHONE_KEY_EXPIRES=%s\n' $((NOW - 60)) >"$TREE/scripts/test-hosts/.env"
: >"$LOG"
rc=0; out="$(RENEW_FAIL=1 UP="$NEBULA_UP" ANDROID_SERIAL=emulator-5582 sweep --suite tailscale --renew-fixtures --no-build 2>&1)" || rc=$?
[[ $rc -eq 2 ]] || fail "a failed fixture renewal must leave the sweep incomplete, not failed (exit $rc): $out"
grep -q '^renew tailnet-phone$' "$LOG" || fail "the failed tailnet renewal was not attempted: $(cat "$LOG")"
grep -q '^suite E2eTailscaleTunnelTest' "$LOG" && fail "ran a suite whose renewal failed"
grep -q 'device-sweep: renewing ts_key with ./scripts/test-hosts.sh tailnet-phone failed' <<<"$out" ||
  fail "the failed renewal is not reported: $out"
grep -q '| tailscale | .* | not run: fixture credentials expired — run ./scripts/test-hosts.sh tailnet-phone (ts_key valid until ' <<<"$out" ||
  fail "the failed-renewal row: $out"
rm -rf "$TREE/scripts/test-hosts/.nebula" "$TREE/scripts/test-hosts/.env"

# OC-U7-ci-tests-2: `test-hosts.sh up` must not report ready over a squatted proxy port or a
# failed compose. A stub docker claims every fixture port except (in the first case) 1080,
# where a listener the stub does not own is already answering.
TH="$WORK/testhosts"
mkdir -p "$TH/scripts/test-hosts" "$WORK/stubbin"
cp "$ROOT/scripts/test-hosts.sh" "$TH/scripts/"
cp "$ROOT/scripts/test-hosts/docker-compose.yml" "$TH/scripts/test-hosts/"
cat >"$WORK/stubbin/docker" <<'EOF'
#!/usr/bin/env bash
case "${1:-}" in
  info) exit 0 ;;
  ps)
    echo "omniterm-test-direct 127.0.0.1:2201->2222/tcp 127.0.0.1:8080-8081->8080-8081/tcp"
    echo "omniterm-test-keyauth 127.0.0.1:2202->2222/tcp omniterm-test-bastion 127.0.0.1:2203->2222/tcp"
    echo "omniterm-test-keyauth-passphrase 127.0.0.1:2204->2222/tcp omniterm-test-runtime-docker 127.0.0.1:2205->2222/tcp"
    echo "omniterm-test-runtime-podman 127.0.0.1:2206->2222/tcp omniterm-test-certauth 127.0.0.1:2207->2222/tcp"
    echo "omniterm-test-demo 127.0.0.1:2299->2222/tcp omniterm-test-shares 127.0.0.1:21->21/tcp,127.0.0.1:445->445/tcp,127.0.0.1:8082->8080/tcp"
    if [[ ${STUB_CLAIM_1080:-0} == 1 ]]; then
      echo "omniterm-test-proxy 127.0.0.1:1080->1080/tcp,127.0.0.1:8888->8888/tcp"
    else
      echo "omniterm-test-proxy 127.0.0.1:8888->8888/tcp"
    fi ;;
  compose) echo "compose $*" >>"$CALLS"; exit "${STUB_COMPOSE_RC:-0}" ;;
esac
exit 0
EOF
chmod +x "$WORK/stubbin/docker"
python3 -I -c 'import socket,time; s=socket.socket(); s.setsockopt(socket.SOL_SOCKET,socket.SO_REUSEADDR,1); s.bind(("127.0.0.1",1080)); s.listen(1); time.sleep(600)' 2>/dev/null &
squat_pid=$!
trap 'kill "$squat_pid" 2>/dev/null || true; rm -rf "$WORK"' EXIT
# The listener starts in the background, so wait until the port answers: this shell can get here
# first. It ends by itself when the port is taken, and then whoever holds the port answers.
squat_deadline=$((SECONDS + 30))
until bash -c 'echo >/dev/tcp/127.0.0.1/1080' 2>/dev/null; do
  kill -0 "$squat_pid" 2>/dev/null && ((SECONDS < squat_deadline)) ||
    fail "1080 is neither squatable nor already answering; cannot run the squatted-port case"
  sleep 0.1
done
: >"$LOG"
rc=0; out="$(cd "$TH" && PATH="$WORK/stubbin:$PATH" STUB_CLAIM_1080=0 CALLS="$LOG" ./scripts/test-hosts.sh up 2>&1)" || rc=$?
[[ $rc -eq 1 && "$out" == *"port 1080 is already in use by something that is not a test host"* ]] ||
  fail "a squatted proxy port was not refused (exit $rc): $out"
grep -q '^compose' "$LOG" && fail "compose ran over a squatted proxy port"
: >"$LOG"
rc=0; out="$(cd "$TH" && PATH="$WORK/stubbin:$PATH" STUB_CLAIM_1080=1 STUB_COMPOSE_RC=3 CALLS="$LOG" ./scripts/test-hosts.sh up 2>&1)" || rc=$?
[[ $rc -eq 1 && "$out" == *"compose up failed"* && "$out" != *"test fleet ready"* ]] ||
  fail "a failed compose was not reported (exit $rc): $out"
kill "$squat_pid" 2>/dev/null || true
trap 'rm -rf "$WORK"' EXIT
# wait_for_auth must fail, not sleep-and-pass, when sshpass is absent.
grep -q 'sshpass is required' "$ROOT/scripts/test-hosts.sh" ||
  fail "wait_for_auth passes without sshpass instead of failing"

# OC-U7-ci-tests-24: a pre-existing loose .env (hand-made or copied loosely) is tightened to
# 0600 when test-hosts.sh reads it, not only when it creates the file.
cat >"$TH/scripts/test-hosts/.env" <<'EOF'
OMNITERM_TEST_USER=omniterm
OMNITERM_TEST_PASSWORD=test-value
OMNITERM_TEST_KEY_PASSPHRASE=test-value
OMNITERM_TEST_WG_CLIENT_KEY=test-value
OMNITERM_TEST_BACKUP_PASSWORD=test-value
OMNITERM_TEST_SNMP_COMMUNITY=test-value
OMNITERM_TEST_SNMP_PASSWORD=test-value
OMNITERM_TEST_PVE_TOKEN=test-value
OMNITERM_TEST_PVE_AUDIT_TOKEN=test-value
OMNITERM_TEST_ACCESS_ID=test-value
OMNITERM_TEST_ACCESS_SECRET=test-value
EOF
chmod 644 "$TH/scripts/test-hosts/.env"
(cd "$TH" && PATH="$WORK/stubbin:$PATH" ./scripts/test-hosts.sh status >/dev/null 2>&1) ||
  fail "status with a complete loose .env failed"
[[ $(stat -c %a "$TH/scripts/test-hosts/.env") == 600 ]] ||
  fail "a pre-existing loose .env was not tightened to 0600 (mode $(stat -c %a "$TH/scripts/test-hosts/.env"))"
# The same for os-lab's secret files: the extracted secret_file must tighten a loose file.
mkdir -p "$WORK/oslab/lab"
printf 'x\n' >"$WORK/oslab/lab/testpw.txt"
chmod 644 "$WORK/oslab/lab/testpw.txt"
{ echo "LAB=\"$WORK/oslab/lab\""; sed -n '/^secret_file() {/,/^}/p' "$ROOT/scripts/os-lab/os-lab.sh"; echo 'secret_file testpw >/dev/null'; } >"$WORK/oslab-test.sh"
bash "$WORK/oslab-test.sh" || fail "os-lab secret_file extraction failed"
[[ $(stat -c %a "$WORK/oslab/lab/testpw.txt") == 600 ]] ||
  fail "a pre-existing loose os-lab secret was not tightened to 0600"

# OC-U7-ci-tests-27: the k3s installer is fetched and checksum-verified on the host, never
# piped from the network into sh inside the VM.
grep -q 'K3S_INSTALLER_SHA256=' "$ROOT/scripts/os-lab/os-lab.sh" ||
  fail "os-lab does not pin the k3s installer checksum"
grep -qF 'fetch "https://raw.githubusercontent.com/k3s-io/k3s/2b723db54007ab1509fc86ee2712ecc93cc49843/install.sh"' \
  "$ROOT/scripts/os-lab/os-lab.sh" || fail "os-lab does not fetch the k3s installer of a fixed commit on the host"
grep -qE 'fetch +"?https://get\.k3s\.io' "$ROOT/scripts/os-lab/os-lab.sh" &&
  fail "os-lab fetches the k3s installer from get.k3s.io, whose content changes"
grep -q 'curl -sfL https://get.k3s.io |' "$ROOT/scripts/os-lab/os-lab.sh" &&
  fail "os-lab pipes a network installer into sh inside the VM"

# OC-U7-ci-tests-29: down/rebuild refuse while another owner holds the machine lock, and
# print what they are about to remove either way.
cat >"$WORK/stubbin/machine-lock" <<'EOF'
#!/usr/bin/env bash
case "${1:-}" in status) echo "${STUB_LOCK_LINE:-free}" ;; esac
exit 0
EOF
chmod +x "$WORK/stubbin/machine-lock"
: >"$LOG"
rc=0; out="$(cd "$TH" && PATH="$WORK/stubbin:$PATH" CALLS="$LOG" OMNITERM_MACHINE_LOCK="$WORK/stubbin/machine-lock" \
  OMNITERM_MACHINE_LOCK_OWNER=me STUB_LOCK_LINE='held by other-agent for 1h' ./scripts/test-hosts.sh down 2>&1)" || rc=$?
[[ $rc -eq 1 && "$out" == *"refusing"* && "$out" == *"held by other-agent"* ]] ||
  fail "down ran while another owner held the machine lock (exit $rc): $out"
grep -q '^compose' "$LOG" && fail "down removed the shared fleet while another owner held the lock"
rc=0; out="$(cd "$TH" && PATH="$WORK/stubbin:$PATH" CALLS="$LOG" OMNITERM_MACHINE_LOCK="$WORK/stubbin/machine-lock" \
  OMNITERM_MACHINE_LOCK_OWNER=other-agent STUB_LOCK_LINE='held by other-agent for 1h' ./scripts/test-hosts.sh down 2>&1)" || rc=$?
[[ $rc -eq 0 && "$out" == *"removing the test fleet"* ]] ||
  fail "down under the caller's own lock did not proceed (exit $rc): $out"
grep -q '^compose .* down ' "$LOG" || fail "down under the caller's own lock did not run compose down"

# OC-U7-ci-tests-26: a reused PID or stale socket file is not a live VM/forward, and destroy
# needs more than the marker this script plants in any folder it is pointed at.
OSLAB="$WORK/oslab2"
mkdir -p "$OSLAB/lab"
sleeper="" qemu_pid="" sock_pid=""
trap 'kill ${sleeper:+"$sleeper"} ${qemu_pid:+"$qemu_pid"} ${sock_pid:+"$sock_pid"} 2>/dev/null || true; rm -rf "$WORK"' EXIT
sleep 60 & sleeper=$!
printf '%s\n' "$sleeper" >"$OSLAB/lab/k3s.pid"
{ echo "LAB=\"$OSLAB/lab\""; sed -n '/^running() {/,/^}/p' "$ROOT/scripts/os-lab/os-lab.sh"; echo 'running k3s'; } >"$WORK/oslab-running.sh"
bash "$WORK/oslab-running.sh" && fail "running trusted a reused PID that never had this pidfile"
python3 -I -c 'import time; time.sleep(60)' -pidfile "$OSLAB/lab/k3s.pid" & qemu_pid=$!
printf '%s\n' "$qemu_pid" >"$OSLAB/lab/k3s.pid"
for i in $(seq 1 50); do
  tr '\0' ' ' <"/proc/$qemu_pid/cmdline" 2>/dev/null | grep -qF -- "-pidfile $OSLAB/lab/k3s.pid" && break
  sleep 0.1
done
bash "$WORK/oslab-running.sh" || fail "running rejected a process started with this pidfile"
kill "$qemu_pid" "$sleeper" 2>/dev/null || true
qemu_pid="" sleeper=""
mkdir -p "$WORK/stubbin2"
cat >"$WORK/stubbin2/ssh" <<'EOF'
#!/usr/bin/env bash
echo "ssh $*" >>"$CALLS"
case "$*" in *"-O check"*) exit 1 ;; esac
exit 0
EOF
chmod +x "$WORK/stubbin2/ssh"
python3 -I -c 'import socket,time,sys; s=socket.socket(socket.AF_UNIX); s.bind(sys.argv[1]); time.sleep(60)' "$OSLAB/lab/k3s-forward.sock" &
sock_pid=$!
for i in $(seq 1 50); do [ -S "$OSLAB/lab/k3s-forward.sock" ] && break; sleep 0.1; done
{ echo "LAB=\"$OSLAB/lab\""; echo "KEY=\"$OSLAB/lab/lab_ed25519\""; echo "KNOWN_HOSTS=\"$OSLAB/lab/known_hosts\"";
  echo "K3S_API_PORT=16443"; echo 'port_of() { echo 2225; }';
  sed -n '/^forward_k3s() {/,/^}/p' "$ROOT/scripts/os-lab/os-lab.sh"; echo 'forward_k3s'; } >"$WORK/oslab-forward.sh"
: >"$LOG"
PATH="$WORK/stubbin2:$PATH" CALLS="$LOG" bash "$WORK/oslab-forward.sh" || fail "forward_k3s failed with a stub ssh"
grep -q -- '-O check' "$LOG" || fail "forward_k3s trusted a stale socket file without probing it"
grep -q -- '-M' "$LOG" || fail "forward_k3s did not start a fresh master behind a stale socket"
kill "$sock_pid" 2>/dev/null || true
sock_pid=""
cp "$ROOT/scripts/os-lab/os-lab.sh" "$OSLAB/os-lab.sh"
mkdir -p "$OSLAB/innocent/Documents" "$OSLAB/home"
touch "$OSLAB/innocent/.omniterm-os-lab" "$OSLAB/innocent/lab_ed25519" "$OSLAB/innocent/Documents/report.txt"
rc=0; out="$(OMNITERM_OS_LAB="$OSLAB/innocent" HOME="$OSLAB/home" bash "$OSLAB/os-lab.sh" destroy --yes 2>&1)" || rc=$?
[[ $rc -eq 1 && "$out" == *"refusing to destroy"* && -f "$OSLAB/innocent/Documents/report.txt" ]] ||
  fail "destroy deleted (or tried to delete) a folder containing unrelated files (exit $rc): $out"
touch "$OSLAB/home/.omniterm-os-lab" "$OSLAB/home/lab_ed25519"
rc=0; out="$(OMNITERM_OS_LAB="$OSLAB/home" HOME="$OSLAB/home" bash "$OSLAB/os-lab.sh" destroy --yes 2>&1)" || rc=$?
[[ $rc -eq 1 && -d "$OSLAB/home" ]] || fail "destroy would delete \$HOME itself (exit $rc): $out"
mkdir -p "$OSLAB/proper"
touch "$OSLAB/proper/.omniterm-os-lab" "$OSLAB/proper/lab_ed25519" "$OSLAB/proper/lab_ed25519.pub" "$OSLAB/proper/freebsd.qcow2"
rc=0; out="$(OMNITERM_OS_LAB="$OSLAB/proper" HOME="$OSLAB/home" bash "$OSLAB/os-lab.sh" destroy --yes 2>&1)" || rc=$?
[[ $rc -eq 0 && ! -e "$OSLAB/proper" ]] || fail "destroy refused a lab this script built (exit $rc): $out"
trap 'rm -rf "$WORK"' EXIT

# OC-U7-ci-tests-22: fixture secrets never ride in argv (visible in ps). Statically: no
# sshpass -p, no curl --user with the real password, no smbclient -U with it interpolated,
# no ssh-keygen -P/-N with the passphrase. Behaviourally: a stubbed verify run logs every
# stub invocation's argv, and the password (test-value in this tree's .env) appears in none.
grep -q 'sshpass -p' "$ROOT/scripts/test-hosts.sh" && fail "test-hosts.sh still passes a password with sshpass -p (argv)"
grep -qF -- '--user "$USER_NAME:$PASSWORD"' "$ROOT/scripts/test-hosts.sh" && fail "test-hosts.sh still passes a password with curl --user (argv)"
grep -qF -- '-U "$USER_NAME%$PASSWORD"' "$ROOT/scripts/test-hosts.sh" && fail "test-hosts.sh still interpolates the SMB password into argv"
grep -qF -- "'\$USER_NAME%\$PASSWORD'" "$ROOT/scripts/test-hosts.sh" && fail "test-hosts.sh still interpolates the SMB password into a remote string"
grep -qE 'ssh-keygen .* -(P|N) "\$KEY_PASSPHRASE"' "$ROOT/scripts/test-hosts.sh" && fail "test-hosts.sh still passes the key passphrase in ssh-keygen argv"
mkdir -p "$WORK/stubbin3"
cat >"$WORK/stubbin3/docker" <<'EOF'
#!/usr/bin/env bash
echo "docker $*" >>"$CALLS"
case "${1:-}" in
  info) exit 0 ;;
  ps) echo "omniterm-test-shares 127.0.0.1:445->445/tcp" ;;
  # Like docker, read stdin only for `exec -i`: otherwise an open terminal or socket never ends.
  exec) if [[ ${2:-} == -i ]]; then cat >/dev/null 2>&1 || true; fi; echo probe-content ;;
  run) echo probe-content ;;
  compose) exit 0 ;;
esac
exit 0
EOF
cat >"$WORK/stubbin3/ssh" <<'EOF'
#!/usr/bin/env bash
echo "ssh $*" >>"$CALLS"
echo Linux
exit 0
EOF
cat >"$WORK/stubbin3/sshpass" <<'EOF'
#!/usr/bin/env bash
echo "sshpass ssHPASS=${SSHPASS:+set} $*" >>"$CALLS"
while case "${1:-}" in -e) shift ;; -P) shift 2 ;; *) break ;; esac; do :; done
exec "$@"
EOF
cat >"$WORK/stubbin3/curl" <<'EOF'
#!/usr/bin/env bash
echo "curl $*" >>"$CALLS"
case "$*" in *"%{http_code}"*) echo 200 ;; *) echo probe-content ;; esac
exit 0
EOF
chmod +x "$WORK/stubbin3/"*
: >"$LOG"
(cd "$TH" && PATH="$WORK/stubbin3:$PATH" CALLS="$LOG" ./scripts/test-hosts.sh verify >/dev/null 2>&1) || true
grep -q '^sshpass' "$LOG" || fail "the stubbed verify run never reached sshpass; the argv check proves nothing"
grep -q 'test-value' "$LOG" && fail "the fixture password reached a stubbed command's argv: $(grep 'test-value' "$LOG" | head -n 3)"

# --list and --prepare need no table; --prepare still refuses an unpinned run.
ANDROID_SERIAL=emulator-5582 sweep --area tunnels --list | grep -q '^access' || fail "--list"
rc=0; (unset ANDROID_SERIAL; sweep --prepare >/dev/null 2>&1) || rc=$?
[[ $rc -eq 2 ]] || fail "--prepare without ANDROID_SERIAL"

# U7-5: a suite failing with JSch's generic "connection is closed by foreign host"
# stands -- it is not rerun (its PerSourcePenalties cause is fixed in the fixtures,
# and the string is also what a real app regression reports).
: >"$LOG"
rc=0; out="$(ANDROID_SERIAL=emulator-5582 sweep --suite auto-refresh --no-build 2>&1)" || rc=$?
[[ $rc -eq 1 ]] || fail "a foreign-host failure must stand, not rerun (exit $rc): $out"
[[ "$(grep -c '^suite E2eAutoRefreshTest' "$LOG")" == 1 ]] || fail "a foreign-host failure was rerun: $(grep '^suite ' "$LOG")"
grep -q '| auto-refresh | .* | failed (log: ' <<<"$out" || fail "the foreign-host row: $out"

# U7-6: enrolment is probed outside the app. Without an enrolled biometric the visual
# leg skips and the suite is "not run: no enrolled biometric", never passed; with one,
# the sweep passes omniterm_e2e_biometric_enrolled=yes so the leg must run (and fails
# in the app if canAuthenticate disagrees).
: >"$LOG"
rc=0; out="$(ANDROID_SERIAL=emulator-5582 sweep --suite biometric-prompt-visual --no-build 2>&1)" || rc=$?
[[ $rc -eq 2 ]] || fail "the biometric suite without enrolment must leave the sweep incomplete (exit $rc): $out"
grep -q '| biometric-prompt-visual | .* | not run: no enrolled biometric' <<<"$out" ||
  fail "the no-enrolled-biometric row: $out"
grep -q '^suite E2eBiometricPromptVisualTest ' "$LOG" || fail "the biometric suite did not run at all"
grep -q '^suite E2eBiometricPromptVisualTest .*omniterm_e2e_biometric_enrolled=yes' "$LOG" &&
  fail "the enrolled argument was passed without enrolment"
: >"$LOG"
export BIOMETRIC_ENROLLED=1
rc=0; out="$(ANDROID_SERIAL=emulator-5582 sweep --suite biometric-prompt-visual --no-build 2>&1)" || rc=$?
unset BIOMETRIC_ENROLLED
[[ $rc -eq 0 ]] || fail "an enrolled biometric suite failed the sweep (exit $rc): $out"
grep -q '^suite E2eBiometricPromptVisualTest .*omniterm_e2e_biometric_enrolled=yes' "$LOG" ||
  fail "the enrolled argument was not passed when the probe found enrolment: $(grep '^suite ' "$LOG")"
grep -q '| biometric-prompt-visual | .* | passed |' <<<"$out" || fail "the enrolled biometric row: $out"

# U7-7: AndroidWifi is joined only on an emulator. On a physical device with Wi-Fi not
# connected, prepare reports it and sends no join; on an emulator it joins.
: >"$LOG"; rm -f "$(dirname "$LOG")/wifi-joined"
export WIFI_CONNECTED=0
rc=0; out="$(ANDROID_SERIAL=phone12345 sweep --prepare 2>&1)" || rc=$?
unset WIFI_CONNECTED
[[ $rc -eq 0 ]] || fail "prepare on a physical device failed (exit $rc): $out"
grep -q 'physical device and Wi-Fi is not connected; not joining AndroidWifi' <<<"$out" ||
  fail "prepare did not report the unjoined physical device: $out"
grep -q 'connect-network AndroidWifi' "$LOG" && fail "prepare joined AndroidWifi on a physical device"
: >"$LOG"; rm -f "$(dirname "$LOG")/wifi-joined"
export WIFI_CONNECTED=0
rc=0; out="$(ANDROID_SERIAL=emulator-5582 sweep --prepare 2>&1)" || rc=$?
unset WIFI_CONNECTED
[[ $rc -eq 0 ]] || fail "prepare on an emulator failed (exit $rc): $out"
grep -q 'connect-network AndroidWifi' "$LOG" || fail "prepare did not join AndroidWifi on an emulator: $(cat "$LOG")"

# U7-9: `adb root` runs once per sweep through the shared be_root (which waits for adbd to
# come back as root), not in every prepare. The host-sort sweep prepares twice (the clean
# install and the setup-failure rerun), so a per-prepare root would appear twice.
: >"$LOG"
rc=0; out="$(ANDROID_SERIAL=emulator-5582 sweep --suite host-sort --no-build 2>&1)" || rc=$?
[[ $rc -eq 0 ]] || fail "the host-sort sweep failed (exit $rc): $out"
[[ "$(grep -c ' root$' "$LOG")" == 1 ]] || fail "adb root ran $(grep -c ' root$' "$LOG") times in one sweep: $(grep ' root$' "$LOG")"
grep -q 'adb -s emulator-5582 wait-for-device$' "$LOG" || fail "be_root did not wait for the device after adb root"
grep -q 'adb -s emulator-5582 shell id -u$' "$LOG" || fail "be_root did not wait until adbd answers as root"

# The E2E harness must report a leaked host, not delete it (U7-4): E2eLabHosts.add
# used to silently remove any other-named host at the same login (which could be the
# lab host), and the Ansible/Terraform suites added their control host before their
# try/finally, so a connectOnce failure leaked the row the deleter then hid.
python3 -I - "$ROOT" <<'PY'
import pathlib, sys
root = pathlib.Path(sys.argv[1])
def fail(msg):
    print(f"test-device-sweep: {msg}", file=sys.stderr); sys.exit(1)
hosts = (root / "app/src/androidTest/java/com/jetsetslow/omniterm/E2eLabHosts.kt").read_text()
if "collisions.forEach" in hosts or "deleteServer(server)" in hosts:
    fail("E2eLabHosts.add deletes a colliding host instead of reporting the leak (U7-4)")
if "collisions.isEmpty()" not in hosts:
    fail("E2eLabHosts.add does not name the colliding host it refuses (U7-4)")
for name in ("E2eAnsiblePlaybookTest.kt", "E2eTerraformRunTest.kt"):
    text = (root / f"app/src/androidTest/java/com/jetsetslow/omniterm/{name}").read_text()
    if not (0 <= text.find("try {") < text.find("E2eLabHosts.add(")):
        fail(f"{name}: the control host is added outside the try/finally (U7-4)")
bio = (root / "app/src/androidTest/java/com/jetsetslow/omniterm/E2eBiometricPromptVisualTest.kt").read_text()
if "omniterm_e2e_biometric_enrolled" not in bio:
    fail("the biometric visual leg does not take its enrolment from outside the app (U7-6)")
leg = bio.split("showsBrandedSystemPromptLongEnoughForVisualInspection", 1)[1]
auth = leg.find("BiometricCryptoGate.canAuthenticate")
prefix = leg[:auth] if auth >= 0 else ""
if auth < 0 or prefix.rfind("assertTrue") < prefix.rfind("assumeTrue"):
    fail("the biometric visual leg is still gated by assumeTrue on canAuthenticate (U7-6)")
# U7-9: be_root lives in the shared helper both scripts source; neither keeps its own copy,
# and the sweep no longer does `dev root` + `sleep 1` in prepare.
helper = (root / "scripts/adb-root.sh")
if not helper.exists():
    fail("scripts/adb-root.sh (the shared be_root) is missing (U7-9)")
for script in ("device-sweep.sh", "crash-smoke.sh"):
    text = (root / f"scripts/{script}").read_text()
    if 'source "$ROOT/scripts/adb-root.sh"' not in text:
        fail(f"{script} does not source the shared adb-root helper (U7-9)")
    if "\nbe_root() {" in text:
        fail(f"{script} keeps its own be_root copy instead of the shared helper (U7-9)")
sweep = (root / "scripts/device-sweep.sh").read_text()
if "dev root" in sweep or "ensure_root" not in sweep:
    fail("device-sweep still roots adbd itself in prepare instead of once through be_root (U7-9)")
# U7-13: no echo stubs for ansible/terraform, in the fixture or the suites that ran on them.
start = (root / "scripts/test-hosts/fixtures/runtime-host/start.sh").read_text()
if "E2E-STUB" in start:
    fail("the runtime fixture still installs E2E-STUB ansible/terraform stubs (U7-13)")
if "fixture has no ansible-playbook" not in start or "fixture has no terraform" not in start:
    fail("the runtime fixture does not fail loudly when ansible-playbook/terraform is missing (U7-13)")
lines = start.splitlines()
at = next(i for i, l in enumerate(lines) if "fixture has no ansible-playbook" in l)
guard = max((i for i, l in enumerate(lines) if 'OMNITERM_TEST_RUNTIME" = docker' in l), default=-1)
if guard < 0 or guard > at or "fi" in lines[guard:at]:
    fail("the podman fixture would exit: ansible/terraform check is not docker-only (U7-13)")
dockerfile = (root / "scripts/test-hosts/fixtures/runtime-host/Dockerfile").read_text()
podman = next((s for s in dockerfile.split("\nFROM ")
               if s.splitlines()[0].rstrip().endswith("AS podman-host")), "")
if "ansible-core" in podman:
    fail("the podman-host stage ships ansible-core; the tool check would not need to be docker-only (U7-13)")
for name in ("E2eAnsiblePlaybookTest.kt", "E2eTerraformRunTest.kt"):
    text = (root / f"app/src/androidTest/java/com/jetsetslow/omniterm/{name}").read_text()
    if "E2E-STUB" in text or "stubbed" in text:
        fail(f"{name} still accepts start.sh stub output as a pass (U7-13)")
PY
echo "test-device-sweep: device sweep checks passed"
