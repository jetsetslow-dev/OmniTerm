#!/usr/bin/env bash
# Guards the push gate (scripts/local-pr-check.sh) against losing what it exists for:
# - the vulnerability scans (GitHub's advisories on both release graphs, the Go modules and
#   packages and the Actions, and govulncheck) are a step of both modes, and one that always runs:
#   no record of an earlier pass, flag or unchanged input can skip them;
# - the update check only reports in the push gate: it writes its list for the dependency lane and
#   never fails the gate;
# - a step whose inputs are unchanged since it passed is skipped, and one whose inputs changed runs
#   (--plan, against a record made for the purpose);
# - the crash smoke (scripts/crash-smoke.sh, the map's crash-smoke suite) runs right after the
#   fixture suites, the last device step, in both modes, through device-sweep.sh, and its failure
#   fails the gate; a missing script is skipped with a printed note. A planted failing script is shown failing the step;
# - the release graphs' SBOMs the scans read are reused only when a record kept with them in build/
#   shows what resolves them unchanged since they were built; never because nothing differs from
#   the base, since the files on disk may have been built from other ones.
# Each rule is also shown failing on a copy of the gate broken the way it guards against.
set -euo pipefail

# A signal ignored on entry cannot be trapped, so under nohup the SIGHUP case below would fail
# without a reason: stop here and say so instead.
if [[ "$(trap -p HUP)" == "trap -- '' SIGHUP" ]]; then
  echo "SIGHUP is ignored (nohup does that), so it cannot be trapped: run under setsid instead." >&2
  exit 2
fi

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
# The gate running this test exports its own snapshot; the records below are of the files as they are.
unset OMNITERM_GATE_SNAPSHOT
GATE="$ROOT/scripts/local-pr-check.sh"
WORK="$(mktemp -d)"
trap 'rm -rf "$WORK"' EXIT

check() {
  python3 -I - "$1" "$ROOT/scripts/device-suites.toml" <<'PY'
import re, sys, tomllib
text = open(sys.argv[1]).read()
suites = tomllib.load(open(sys.argv[2], "rb"))["suite"]
problems = []

def array(name):
    m = re.search(rf"^{name}=\(([^)]*)\)", text, re.M)
    return m.group(1).split() if m else None

def function(name):
    m = re.search(rf"^{re.escape(name)}\(\) {{\n(.*?)^}}", text, re.M | re.S)
    if not m:
        return None
    return "\n".join(l for l in m.group(1).splitlines() if not l.lstrip().startswith("#"))

for name in ("STEPS", "FULL_STEPS"):
    if "vulnerabilities" not in (array(name) or []):
        problems.append(f"{name} has no vulnerabilities step")
if "vulnerabilities" not in (array("ALWAYS") or []):
    problems.append("the vulnerabilities step is not in ALWAYS, so an unchanged input or a record could skip it")
if "updates" not in (array("STEPS") or []) or "updates" not in (array("ALWAYS") or []):
    problems.append("the update report is not a step that always runs")
scan = function("step_vulnerabilities") or ""
for needle in ("scripts/check-dependency-advisories.py",
               "--cyclonedx build/reports/cyclonedx/playStoreReleaseRuntimeClasspath.bom.json",
               "--cyclonedx build/reports/cyclonedx/openSourceReleaseRuntimeClasspath.bom.json",
               "--go-mod tunnel/go.mod", "--go-package tunnel", "--actions .github",
               "scripts/check-go-vulnerabilities.py"):
    if needle not in scan:
        problems.append(f"step_vulnerabilities does not run {needle}")
if re.search(r"\|\|\s*(true|:)\b", scan) or "NOT_RUN=true" in scan:
    problems.append("step_vulnerabilities can pass or stand down when a scan fails")
run_step = function("run_step") or ""
always = run_step.find("is_always")
for later in ("decide ", "skip"):
    if always < 0 or run_step.find(later) < always:
        problems.append(f"run_step consults '{later.strip()}' before ALWAYS")
options = re.search(r'^while \[\[ \$# -gt 0 \]\]; do\n(.*?)^done', text, re.M | re.S)
if options and re.search(r"vuln|advisor|govuln|scan", options.group(1), re.I):
    problems.append("an option names the vulnerability scans: none may turn them off")
report = function("start_update_report") or ""
if "check-dependency-updates.py --report" not in report:
    problems.append("the push gate's update check is not report-only (--report)")
updates = function("step_updates") or ""
tail = updates[updates.find('if [[ -n "$UPDATES_PID" ]]'):]
if "return 0" not in tail.splitlines()[-1] or re.search(r"\b(exit|return [1-9])", tail):
    problems.append("step_updates can fail the push gate")
for name in ("STEPS", "FULL_STEPS"):
    steps = array(name) or []
    if "crash-smoke" not in steps:
        problems.append(f"{name} has no crash-smoke step")
    elif "suites" not in steps or steps.index("crash-smoke") != steps.index("suites") + 1:
        problems.append(f"{name} does not run the crash smoke right after the fixture suites")
names = re.search(r"^CRASH_SMOKE=(\S+) CRASH_SUITE=(\S+)$", text, re.M)
if not names or suites.get(names.group(2), {}).get("script") != names.group(1):
    problems.append("CRASH_SMOKE and CRASH_SUITE are not the map's crash smoke script suite")
crash = function("step_crash-smoke") or ""
if 'ANDROID_SERIAL="$ANDROID_SERIAL" ./scripts/device-sweep.sh --suite "$CRASH_SUITE"' not in crash:
    problems.append("step_crash-smoke does not run the crash smoke through device-sweep.sh")
if re.search(r"\|\|\s*(true|:)\b", crash) or "set +e" in crash:
    problems.append("step_crash-smoke can pass when the crash smoke fails")
if not re.search(r'if \[\[ ! -f "\$CRASH_SMOKE" \]\]; then\n\s*echo "note: [^"]*"\n\s*NOTE=[^\n]*SKIPPED=true\n\s*return 0', crash):
    problems.append("a missing crash smoke script is not skipped with a printed note")
take = function("take_machine_lock") or ""
if not re.search(r'if ! "\$OMNITERM_MACHINE_LOCK" try "\$OMNITERM_MACHINE_LOCK_OWNER"; then\n[^\n]*\n\s*exit 1\n', take):
    problems.append("take_machine_lock does not stop the gate when the machine lock is busy")
held_at = take.find('"$OMNITERM_MACHINE_LOCK" status')
try_at = take.find('"$OMNITERM_MACHINE_LOCK" try')
held_branch = take[held_at:try_at] if 0 <= held_at < try_at else ""
if 'held by $OMNITERM_MACHINE_LOCK_OWNER for ' not in held_branch or "return 0" not in held_branch or "LOCKED=true" in held_branch:
    problems.append("take_machine_lock does not leave a lock its caller already holds held (it would release it at the end)")
if "release_machine_lock" not in (function("summary") or ""):
    problems.append("the summary does not release the machine lock when the gate ends")
lock_at = text.find('[[ "$PLAN" == true ]] || take_machine_lock\n')
trap_at = text.find("\ntrap summary EXIT\n")
first_step = text.find('do run_step "$step"; done')
if lock_at < 0 or trap_at < 0 or first_step < 0 or not lock_at < trap_at < first_step:
    problems.append("the gate does not take the machine lock before its summary trap and its first step")
vulns = function("step_vulnerabilities") or ""
if "< <(decide_sboms)" not in vulns or "record_sboms" not in vulns or "decide sboms" in vulns:
    problems.append("step_vulnerabilities does not decide on the SBOMs from the record kept with them")
decide_sboms = function("decide_sboms") or ""
if '--state "$SBOM_STATE"' not in decide_sboms or "--base" in decide_sboms:
    problems.append("decide_sboms reuses SBOMs because nothing differs from the base, or without their own record")
if '--state "$SBOM_STATE"' not in (function("record_sboms") or ""):
    problems.append("record_sboms does not record next to the SBOMs")
if not re.search(r'^SBOM_STATE="\$ROOT/build/[^"/]+"$', text, re.M):
    problems.append("SBOM_STATE is not kept in build/ with the SBOMs")
if "record_sboms" not in (function("step_metadata") or ""):
    problems.append("step_metadata builds the SBOMs without recording them")
device = function("step_device") or ""
if 'ANDROID_SERIAL="$ANDROID_SERIAL" ./gradlew connectedOpenSourceDebugAndroidTest' not in device or "--serial" in device:
    problems.append("step_device does not pick the device by ANDROID_SERIAL alone (AGP's --serial fails on a match)")
suites_step = function("step_suites") or ""
if 'grep -v "^$CRASH_SUITE"' not in suites_step:
    problems.append("step_suites runs the crash smoke again")
if '"${SCOPE[@]}" expired $(cut -f1 <<<"$lines")' not in suites_step or 'STOP_RESULT="not run"' not in suites_step:
    problems.append("step_suites does not stop as 'not run' when fixture credentials expired")
if "| $CURRENT_STEP | $STOP_RESULT |" not in (function("summary") or ""):
    problems.append("the summary does not show a step that stopped as 'not run' that way")
for p in problems:
    print(f"local-pr-check.sh: {p}")
sys.exit(1 if problems else 0)
PY
}

check "$GATE"

# expect_failure <name> <Python that writes argv[1], the gate, broken that way to argv[2]>
expect_failure() {
  local broken="$WORK/$1.sh"
  python3 -I -c "$2" "$GATE" "$broken"
  cmp -s "$GATE" "$broken" && { echo "test-local-pr-check: the '$1' copy is unchanged; the rule is not exercised" >&2; exit 1; }
  if check "$broken" >/dev/null; then
    echo "test-local-pr-check: '$1' passed the check" >&2
    exit 1
  fi
}
EDIT='import sys
s = open(sys.argv[1]).read()
assert OLD in s, "the gate changed; update this test: " + OLD
open(sys.argv[2], "w").write(s.replace(OLD, NEW, 1))'
broken() { expect_failure "$1" "OLD = $2
NEW = $3
$EDIT"; }
broken vulnerabilities-not-a-step "'vulnerabilities updates device suites crash-smoke)'" "'updates device suites crash-smoke)'"
broken vulnerabilities-skippable "'ALWAYS=(secrets docs allowlist vulnerabilities updates)'" "'ALWAYS=(secrets docs allowlist updates)'"
broken vulnerabilities-not-in-full "'  vulnerabilities device suites crash-smoke release codeql)'" "'  device suites crash-smoke release codeql)'"
broken no-govulncheck "' &&\n    python3 -I ./scripts/check-go-vulnerabilities.py)'" "')'"
broken no-go-packages "'      --go-package tunnel \\\\\n'" "''"
broken scan-failure-ignored "'    python3 -I ./scripts/check-go-vulnerabilities.py)'" "'    python3 -I ./scripts/check-go-vulnerabilities.py) || true'"
broken skip-option "'    --no-suites) SUITES=false; shift ;;'" "'    --no-suites) SUITES=false; shift ;;\n    --skip-vulnerabilities) STEPS=(\${STEPS[@]/vulnerabilities}); shift ;;'"
broken decide-before-always "'  if is_always \"\$step\"; then\n    why=\"always runs\"\n  elif'" "'  IFS=\$'\"'\"'\\\\t'\"'\"' read -r decision why < <(decide \"\$step\")\n  if [[ \$decision == skip ]]; then :\n  elif is_always \"\$step\"; then\n    why=\"always runs\"\n  elif'"
broken updates-blocking "'check-dependency-updates.py --report \"\$UPDATES_REPORT\"'" "'check-dependency-updates.py'"
broken crash-smoke-not-a-step "'updates device suites crash-smoke)'" "'updates device suites)'"
broken crash-smoke-not-in-full "'  vulnerabilities device suites crash-smoke release codeql)'" "'  vulnerabilities device suites release codeql)'"
broken crash-smoke-before-suites "'updates device suites crash-smoke)'" "'updates device crash-smoke suites)'"
broken crash-smoke-failure-ignored "'./scripts/device-sweep.sh --suite \"\$CRASH_SUITE\" \"\${build[@]}\"'" "'./scripts/device-sweep.sh --suite \"\$CRASH_SUITE\" \"\${build[@]}\" || true'"
broken crash-smoke-missing-fails "'    echo \"note: \$CRASH_SMOKE is not on this branch yet; the crash smoke is skipped.\"\n'" "'    echo \"\$CRASH_SMOKE is missing\" >&2; exit 1\n'"
broken crash-smoke-run-twice "'grep -v \"^\$CRASH_SUITE\"'" "'grep -v \"^nothing\"'"
broken lock-never-released "'  release_machine_lock\n  [[ \"\$PLAN\" == true ]] && return'" "'  [[ \"\$PLAN\" == true ]] && return'"
broken lock-after-steps "'[[ \"\$PLAN\" == true ]] || take_machine_lock\ntrap summary EXIT'" "'trap summary EXIT'"
broken held-lock-released "'  if [[ \"\$held\" == \"held by \$OMNITERM_MACHINE_LOCK_OWNER for \"* ]]; then'" "'  if false; then'"
broken busy-lock-ignored "'nothing ran. Run the gate again once it is free.\" >&2\n    exit 1'" "'nothing ran. Run the gate again once it is free.\" >&2\n    return 0'"
broken sboms-base-fallback "'step decide sboms --state \"\$SBOM_STATE\"'" "'step decide sboms --state \"\$SBOM_STATE\" --base \"\$BASE\"'"
broken sboms-gate-state "'SBOM_STATE=\"\$ROOT/build/omniterm-gate-sboms\"'" "'SBOM_STATE=\"\$STATE\"'"
broken sboms-old-decide "'< <(decide_sboms)'" "'< <(decide sboms)'"
broken device-serial-option "'connectedOpenSourceDebugAndroidTest \"\${GRADLE_ARGS[@]}\"'" "'connectedOpenSourceDebugAndroidTest --serial \"\$ANDROID_SERIAL\" \"\${GRADLE_ARGS[@]}\"'"
broken expired-credentials-as-failure "'STOP_RESULT=\"not run\"'" "'STOP_RESULT=FAILED'"
broken expired-credentials-summary "'| \$CURRENT_STEP | \$STOP_RESULT |'" "'| \$CURRENT_STEP | FAILED |'"
broken updates-fail-the-gate "'    NOTE=\"report: the check did not finish (see above)\"\n  fi\n  return 0'" "'    NOTE=\"report: the check did not finish (see above)\"\n    return 1\n  fi\n  return 0'"

# Behaviour of the crash smoke step, run from the gate's own text on a stand-in device in a scratch
# tree: a planted failing script fails it (so the gate, under set -e, stops there), a passing one
# passes and is recorded, and a missing one is skipped with a note.
crash_step() { # crash_step <tree>: prints what the step did; exits as the step did
  local tree=$1
  {
    echo 'set -euo pipefail'
    echo 'MODE=push BASE=HEAD STATE=state NOTE="" NOT_RUN=false SKIPPED=false DEVICE_BUILT=true DEVICE_OK=false'
    echo 'ANDROID_SERIAL=emulator-5582'
    grep '^CRASH_SMOKE=' "$GATE"
    echo 'SCOPE=(fake_scope)'
    echo 'fake_scope() { case "$1" in suites) printf "crash-smoke\tscripts/crash-smoke.sh\t0\t-\t-\t-\n" ;; step) echo "recorded ${*: -1}" ;; esac; }'
    echo 'device_ready() { DEVICE_OK=true; }'
    sed -n '/^needed_suites() {/,/^}/p; /^step_crash-smoke() {/,/^}/p' "$GATE"
    echo 'step_crash-smoke'
    echo 'echo "NOTE=$NOTE SKIPPED=$SKIPPED"'
  } >"$tree/step.sh"
  (cd "$tree" && bash step.sh 2>&1)
}
CRASH_TREE="$WORK/crash-tree"
mkdir -p "$CRASH_TREE/scripts" "$CRASH_TREE/state"
# The sweep's own handling of the script is pinned by scripts/test-device-sweep.sh; this stand-in
# runs it as the sweep does and writes its result line, unless NO_RESULT is set.
cat >"$CRASH_TREE/scripts/device-sweep.sh" <<'EOF'
#!/usr/bin/env bash
echo "sweep $*"
if ANDROID_SERIAL="$ANDROID_SERIAL" ./scripts/crash-smoke.sh; then result=passed; else result=failed; fi
[[ -n "${NO_RESULT:-}" ]] || printf 'crash-smoke\t%s\n' "$result" >"${*: -1}"
[[ "$result" == passed ]]
EOF
chmod +x "$CRASH_TREE/scripts/device-sweep.sh"
out="$(crash_step "$CRASH_TREE")" || { echo "test-local-pr-check: a missing crash smoke failed the step: $out" >&2; exit 1; }
[[ "$out" == *"note: scripts/crash-smoke.sh is not on this branch yet"*"SKIPPED=true"* && "$out" != *sweep* ]] ||
  { echo "test-local-pr-check: a missing crash smoke: $out" >&2; exit 1; }
printf '#!/usr/bin/env bash\necho "smoke on $ANDROID_SERIAL"\n' >"$CRASH_TREE/scripts/crash-smoke.sh"
chmod +x "$CRASH_TREE/scripts/crash-smoke.sh"
out="$(crash_step "$CRASH_TREE")" || { echo "test-local-pr-check: a passing crash smoke failed the step: $out" >&2; exit 1; }
[[ "$out" == *"sweep --suite crash-smoke --no-build"*"smoke on emulator-5582"*"recorded crash-smoke"*"SKIPPED=false"* ]] ||
  { echo "test-local-pr-check: a passing crash smoke: $out" >&2; exit 1; }
# A sweep that says it passed but left no result for the smoke has not shown that it passed.
export NO_RESULT=1
rc=0; out="$(crash_step "$CRASH_TREE")" || rc=$?
unset NO_RESULT
[[ $rc -ne 0 && "$out" == *"left no passing result for crash-smoke"* && "$out" != *recorded* ]] ||
  { echo "test-local-pr-check: a crash smoke with no result did not fail the step (exit $rc): $out" >&2; exit 1; }
printf '#!/usr/bin/env bash\necho "seed 7: FATAL EXCEPTION: main"\nexit 1\n' >"$CRASH_TREE/scripts/crash-smoke.sh"
rc=0; out="$(crash_step "$CRASH_TREE")" || rc=$?
[[ $rc -ne 0 && "$out" == *"FATAL EXCEPTION"* && "$out" != *recorded* && "$out" != *NOTE=* ]] ||
  { echo "test-local-pr-check: a planted failing crash smoke did not fail the step (exit $rc): $out" >&2; exit 1; }

# Behaviour of the SBOM decision, from the gate's own text on the files as they are: with no record
# the SBOMs are rebuilt even though nothing differs from the base (HEAD); after a build is recorded
# they are reused; a change to what resolves them since, or --fresh, rebuilds them.
sbom_decide() { # sbom_decide <FRESH> <record first: yes|no>: prints the decision
  (
    cd "$ROOT"
    set -euo pipefail
    eval "$(sed -n '/^BUILD_LOGIC=/,/^)$/p' "$GATE")"
    SCOPE=(python3 -I -B "$ROOT/scripts/change-scope.py") FRESH=$1 BASE=HEAD
    eval "$(sed -n '/^globs() {/p; /^decide_sboms() {/,/^}/p; /^record_sboms() {/,/^}/p' "$GATE")"
    SBOM_STATE="$WORK/sboms"
    [[ "$2" == no ]] || record_sboms
    decide_sboms | cut -f1
  )
}
rm -rf "$WORK/sboms"
got="$(sbom_decide false no)"
[[ "$got" == run ]] || { echo "test-local-pr-check: SBOMs with no record of their build: $got" >&2; exit 1; }
got="$(sbom_decide false yes)"
[[ "$got" == skip ]] || { echo "test-local-pr-check: SBOMs built from the files as they are: $got" >&2; exit 1; }
got="$(sbom_decide true no)"
[[ "$got" == run ]] || { echo "test-local-pr-check: SBOMs with --fresh: $got" >&2; exit 1; }
python3 -I - "$WORK/sboms" <<'PY'
import json, pathlib, sys
state = pathlib.Path(sys.argv[1])
passes = json.loads((state / "passes.json").read_text())
manifest = json.loads((state / "manifests" / (passes["step:sboms"]["manifest"] + ".json")).read_text())
manifest["gradle/libs.versions.toml"] = "0" * 40
(state / "manifests" / "edited.json").write_text(json.dumps(manifest))
passes["step:sboms"]["manifest"] = "edited"
(state / "passes.json").write_text(json.dumps(passes))
PY
got="$(sbom_decide false no)"
[[ "$got" == run ]] || { echo "test-local-pr-check: SBOMs after the catalog changed: $got" >&2; exit 1; }

# Behaviour of the suites step when the sweep could not run some suites (its exit 2): expired
# fixture credentials stop the gate as "not run" with the command that renews them, never as an
# app failure; a fixture that is down still stops it as FAILED with the old hint.
suites_step() { # suites_step <tree> <what expired prints>: prints what the step left; exits as it did
  local tree=$1
  {
    echo 'set -euo pipefail'
    echo 'MODE=push BASE=HEAD STATE=state NOTE="" NOT_RUN=false SKIPPED=false DEVICE_BUILT=true DEVICE_OK=false SUITES=true'
    echo 'STOP_RESULT=FAILED CRASH_SUITE=crash-smoke ANDROID_SERIAL=emulator-5582'
    echo 'SCOPE=(fake_scope)'
    printf 'fake_scope() { case "$1" in suites) printf "nebula\\t-\\t1\\t-\\t-\\t-\\tbecause\\n" ;; expired) printf %q ;; esac; }\n' "$2"
    echo 'device_ready() { DEVICE_OK=true; }'
    echo 'trap '"'"'echo "STOP_RESULT=$STOP_RESULT NOTE=$NOTE"'"'"' EXIT'
    sed -n '/^needed_suites() {/,/^}/p; /^step_suites() {/,/^}/p' "$GATE"
    echo 'step_suites'
  } >"$tree/step.sh"
  (cd "$tree" && bash step.sh 2>&1)
}
SUITES_TREE="$WORK/suites-tree"
mkdir -p "$SUITES_TREE/scripts" "$SUITES_TREE/state"
cat >"$SUITES_TREE/scripts/device-sweep.sh" <<'EOF'
#!/usr/bin/env bash
printf 'nebula\tnot run\n' >"${*: -1}"
exit 2
EOF
chmod +x "$SUITES_TREE/scripts/device-sweep.sh"
rc=0; out="$(suites_step "$SUITES_TREE" $'nebula_config\t./scripts/test-hosts.sh nebula\t2026-12-05 22:44\n')" || rc=$?
[[ $rc -ne 0 && "$out" == *"Fixture credentials expired (they last a day): run ./scripts/test-hosts.sh nebula, then run the gate again."* &&
  "$out" == *"STOP_RESULT=not run NOTE="*"; fixture credentials expired — run ./scripts/test-hosts.sh nebula"* ]] ||
  { echo "test-local-pr-check: expired fixture credentials did not stop the gate as not run (exit $rc): $out" >&2; exit 1; }
rc=0; out="$(suites_step "$SUITES_TREE" "")" || rc=$?
[[ $rc -ne 0 && "$out" == *"a fixture is down?"* && "$out" == *"STOP_RESULT=FAILED "* && "$out" != *"credentials expired"* ]] ||
  { echo "test-local-pr-check: a fixture that is down (exit $rc): $out" >&2; exit 1; }
# A sweep that says it passed but left no result for a suite asked for has not passed.
cat >"$SUITES_TREE/scripts/device-sweep.sh" <<'EOF'
#!/usr/bin/env bash
: >"${*: -1}"
exit 0
EOF
rc=0; out="$(suites_step "$SUITES_TREE" "")" || rc=$?
[[ $rc -ne 0 && "$out" == *"left no passing result for: nebula"* && "$out" == *"STOP_RESULT=FAILED "*"no result for nebula"* ]] ||
  { echo "test-local-pr-check: a suite with no result did not fail the step (exit $rc): $out" >&2; exit 1; }

# Behaviour of the device step (U7-14): a failed device step still reports its test counts.
# From the gate's own text on a stand-in device: the fake Gradle writes one result XML
# (3 tests, 1 skipped, 1 failed) and fails; the step must fail AND leave the counts in NOTE,
# so the summary shows "N tests, F failed" instead of losing them behind the early return.
device_step() { # device_step <tree>: prints what the step left; exits as it did
  local tree=$1
  {
    echo 'set -euo pipefail'
    echo 'NOTE="" NOT_RUN=false SKIPPED=false DEVICE_OK=false ANDROID_SERIAL=emulator-5582 DEVICE_API=35 GRADLE_ARGS=()'
    echo 'device_ready() { DEVICE_OK=true; }'
    echo 'ensure_keystore() { :; }'
    echo 'trap '"'"'echo "NOTE=$NOTE"'"'"' EXIT'
    sed -n '/^step_device() {/,/^}/p' "$GATE"
    echo 'step_device'
  } >"$tree/step.sh"
  (cd "$tree" && DEVICE_GRADLE_RC="${DEVICE_GRADLE_RC:-1}" DEVICE_WRITE_XML="${DEVICE_WRITE_XML:-1}" bash step.sh 2>&1)
}
DEVICE_TREE="$WORK/device-tree"
mkdir -p "$DEVICE_TREE/scripts" "$DEVICE_TREE/app/build/outputs/androidTest-results/connected"
cat >"$DEVICE_TREE/gradlew" <<'EOF'
#!/usr/bin/env bash
if [[ "${DEVICE_WRITE_XML:-1}" == 1 ]]; then
  mkdir -p app/build/outputs/androidTest-results/connected
  cat >app/build/outputs/androidTest-results/connected/TEST-com.example.Fake.xml <<'XML'
<testsuite tests="3" failures="1" errors="0" skipped="1"/>
XML
fi
exit "${DEVICE_GRADLE_RC:-1}"
EOF
cat >"$DEVICE_TREE/scripts/check-connected-test-results.sh" <<'EOF'
#!/usr/bin/env bash
echo "results checked"
EOF
printf 'raise SystemExit(0)\n' >"$DEVICE_TREE/scripts/check-tunnel-seam.py"
chmod +x "$DEVICE_TREE/gradlew" "$DEVICE_TREE/scripts/check-connected-test-results.sh"
rc=0; out="$(device_step "$DEVICE_TREE")" || rc=$?
[[ $rc -ne 0 && "$out" == *"NOTE=emulator-5582, API 35: 3 tests, 1 passed, 1 skipped (E2e suites without their opt-in), 1 failed"* ]] ||
  { echo "test-local-pr-check: a failed device step must still report its counts (exit $rc): $out" >&2; exit 1; }
rc=0; out="$(DEVICE_GRADLE_RC=0 device_step "$DEVICE_TREE")" || rc=$?
[[ $rc -eq 0 && "$out" == *"results checked"* && "$out" == *"NOTE=emulator-5582, API 35: 3 tests, 1 passed, 1 skipped (E2e suites without their opt-in), 1 failed"* ]] ||
  { echo "test-local-pr-check: a passing device step must report its counts (exit $rc): $out" >&2; exit 1; }
rm -rf "$DEVICE_TREE/app/build/outputs/androidTest-results/connected"
rc=0; out="$(DEVICE_WRITE_XML=0 device_step "$DEVICE_TREE")" || rc=$?
[[ $rc -ne 0 && "$out" == *"NOTE="* && "$out" != *"tests,"* ]] ||
  { echo "test-local-pr-check: a failed device step with no XMLs must not invent counts (exit $rc): $out" >&2; exit 1; }

# Behaviour of the gate's end, from its own run and summary text, in a stand-in gate of three steps
# whose second runs until it is stopped: a gate that a timeout or a signal stops in a step, a step
# whose command is killed, or a step that ends the gate itself, is FAILED with a non-zero exit, in
# the summary and in last-run.md, never "passed"; a step that was not run is named in the total.
STOP_TREE="$WORK/stop-tree"
mkdir -p "$STOP_TREE"
{
  echo 'set -euo pipefail'
  echo 'MODE=push BASE=HEAD FROM=0000000000 STATE="$STOP_TREE" PLAN=false CREATED_THROWAWAY_KEYSTORE=false UPDATES_PID=""'
  echo 'STEPS=(first second third) NOTE="" NOT_RUN=false SKIPPED=false'
  echo 'declare -A INPUTS=()'
  echo 'is_always() { true; }; take_machine_lock() { :; }; release_machine_lock() { :; }'
  echo 'step_first() { :; }'
  echo 'step_second() {'
  echo '  case "$STOP_CASE" in'
  echo '    exit0) exit 0 ;;'
  echo '    killed) bash -c '"'"'kill -KILL $$'"'"' ;;'
  echo '    notrun) NOTE="left out" NOT_RUN=true; return 0 ;;'
  echo '  esac'
  echo '  for _ in $(seq 300); do sleep 0.1; done'
  echo '}'
  echo 'step_third() { :; }'
  sed -n '/^# --- The run\.$/,/^run_step() {/{/^run_step() {/!p}' "$GATE"
  sed -n '/^run_step() {/,/^}/p' "$GATE"
  echo 'for step in "${STEPS[@]}"; do run_step "$step"; done'
} >"$STOP_TREE/gate.sh"
export STOP_TREE
stop_run() { # stop_run <case> <plain|timeout|hup>: prints the exit status, then the gate's output
  local rc=0 pid out="$STOP_TREE/out"
  rm -f "$STOP_TREE/last-run.md"
  case $2 in
    plain) (cd "$ROOT" && STOP_CASE=$1 bash "$STOP_TREE/gate.sh") >"$out" 2>&1 || rc=$? ;;
    timeout) (cd "$ROOT" && STOP_CASE=$1 timeout --preserve-status 2 bash "$STOP_TREE/gate.sh") >"$out" 2>&1 || rc=$? ;;
    hup)
      (cd "$ROOT" && STOP_CASE=$1 exec bash "$STOP_TREE/gate.sh") >"$out" 2>&1 &
      pid=$!
      for _ in $(seq 50); do grep -q '^== second' "$out" 2>/dev/null && break; sleep 0.1; done
      kill -HUP "$pid"
      wait "$pid" || rc=$? ;;
  esac
  echo "exit $rc"
  cat "$out"
  echo "last-run: $(grep '^| total |' "$STOP_TREE/last-run.md" 2>/dev/null)"
}
STOP_PROBLEMS=()
for c in "running timeout SIGTERM" "running hup SIGHUP" "killed plain -" "exit0 plain -"; do
  read -r what how signal <<<"$c"
  out="$(stop_run "$what" "$how")"
  [[ "$out" != "exit 0"* && "$out" == *"| second | FAILED |"* && "$out" == *"| total | FAILED |"* &&
    "$out" == *"last-run: | total | FAILED |"* && "$out" != *"| total | passed"* && "$out" != *"| third |"* ]] &&
    { [[ "$signal" == - ]] || [[ "$out" == *"stopped by $signal"* ]]; } ||
    STOP_PROBLEMS+=("a gate whose second step was stopped ($what, $how) did not end FAILED with a non-zero exit: $out")
done
out="$(stop_run notrun plain)"
[[ "$out" == "exit 0"* && "$out" == *"| second | not run |"* && "$out" == *"| total | not run: second; the rest passed |"* &&
  "$out" == *"last-run: | total | not run: second; the rest passed |"* ]] ||
  STOP_PROBLEMS+=("a gate with a step not run did not name it in the total: $out")
if [[ ${#STOP_PROBLEMS[@]} -gt 0 ]]; then
  printf 'test-local-pr-check: %s\n' "${STOP_PROBLEMS[@]}" >&2
  exit 1
fi

# SIGHUP ignored on entry (nohup) cannot be trapped: the gate says so and stops instead of running
# on with a HUP trap that will never fire. --plan keeps it from running any step.
rc=0; out="$(bash -c 'trap "" HUP; exec "$@"' _ "$GATE" --plan 2>&1)" || rc=$?
[[ $rc -eq 2 && "$out" == *"SIGHUP is ignored (nohup does that), so it cannot be trapped: run under setsid instead."* ]] ||
  { echo "test-local-pr-check: a gate started with SIGHUP ignored (exit $rc): $out" >&2; exit 1; }

# Behaviour of the machine lock, on a stand-in lock that keeps its holder in a file: a lock another
# owner holds stops the gate before anything runs; a free one is taken for the owner named and given
# back when the gate ends, however it ends; one the caller already holds is used and is still the
# caller's afterwards; without the setting no lock is asked for, and a lock without an owner is
# refused.
LOCKS="$WORK/locks"
mkdir -p "$LOCKS"
cat >"$LOCKS/lock" <<'EOF'
#!/usr/bin/env bash
echo "$1 $2" >>"$LOCK_LOG"
holder="$(cat "$LOCK_HOLDER" 2>/dev/null)"
case "$1" in
  status) [[ -n "$holder" ]] && echo "held by $holder for 5 s" || echo free; echo "nothing heavy running" ;;
  try) [[ -z "$holder" || "$holder" == "$2" ]] || { echo "busy: held by $holder for 5 s"; exit 1; }
       echo "$2" >"$LOCK_HOLDER"; echo "lock held by $2" ;;
  release) [[ "$holder" == "$2" ]] && rm -f "$LOCK_HOLDER"; echo "released by $2" ;;
esac
EOF
chmod +x "$LOCKS/lock"
export LOCK_LOG="$LOCKS/log" LOCK_HOLDER="$LOCKS/holder"
holder() { cat "$LOCK_HOLDER" 2>/dev/null || echo free; }
: >"$LOCK_LOG"; echo other >"$LOCK_HOLDER"
rc=0; out="$(cd "$ROOT" && OMNITERM_MACHINE_LOCK="$LOCKS/lock" OMNITERM_MACHINE_LOCK_OWNER=unit \
  OMNITERM_GATE_STATE="$LOCKS/state" "$GATE" --base HEAD 2>&1)" || rc=$?
[[ $rc -eq 1 && "$out" == *"The machine lock is busy (above): nothing ran."* && "$out" != *"== secrets"* &&
  "$out" != *"| total |"* && "$(holder)" == other && "$(paste -sd, "$LOCK_LOG")" == "status ,try unit" ]] ||
  { echo "test-local-pr-check: a lock another owner holds did not stop the gate before its steps (exit $rc, holder $(holder)): $out" >&2; exit 1; }
lock_run() { # lock_run <exit status of the stand-in run>: the gate's lock handling around a run
  {
    echo 'set -euo pipefail'
    echo 'PLAN=false'
    sed -n '/^LOCKED=false$/p; /^take_machine_lock() {/,/^}/p; /^release_machine_lock() {/,/^}/p' "$GATE"
    echo 'summary() { local rc=$?; release_machine_lock; echo "summary rc=$rc"; }'
    sed -n '/^\[\[ "\$PLAN" == true \]\] || take_machine_lock$/p; /^trap summary EXIT$/p' "$GATE"
    echo 'echo "ran holding $(cat "$LOCK_HOLDER" 2>/dev/null)"'
    echo "exit $1"
  } >"$LOCKS/run.sh"
  bash "$LOCKS/run.sh" 2>&1
}
for status in 0 1; do
  # Free: taken for the run, released after it.
  : >"$LOCK_LOG"; rm -f "$LOCK_HOLDER"
  rc=0; out="$(OMNITERM_MACHINE_LOCK="$LOCKS/lock" OMNITERM_MACHINE_LOCK_OWNER=unit lock_run $status)" || rc=$?
  [[ $rc -eq $status && "$out" == *"ran holding unit"*"summary rc=$status"* && "$(holder)" == free &&
    "$(paste -sd, "$LOCK_LOG")" == "status ,try unit,release unit" ]] ||
    { echo "test-local-pr-check: a free lock around a run ending $status: $(paste -sd, "$LOCK_LOG"); holder $(holder); $out" >&2; exit 1; }
  # Already the caller's: used, never taken again or released; still the caller's afterwards.
  : >"$LOCK_LOG"; echo unit >"$LOCK_HOLDER"
  rc=0; out="$(OMNITERM_MACHINE_LOCK="$LOCKS/lock" OMNITERM_MACHINE_LOCK_OWNER=unit lock_run $status)" || rc=$?
  [[ $rc -eq $status && "$out" == *"already unit's"*"ran holding unit"*"summary rc=$status"* && "$(holder)" == unit &&
    "$(paste -sd, "$LOCK_LOG")" == "status " ]] ||
    { echo "test-local-pr-check: a lock the caller held around a run ending $status: $(paste -sd, "$LOCK_LOG"); holder $(holder); $out" >&2; exit 1; }
done
: >"$LOCK_LOG"; rm -f "$LOCK_HOLDER"
out="$(unset OMNITERM_MACHINE_LOCK; lock_run 0)"
[[ "$out" == *ran* && ! -s "$LOCK_LOG" ]] || { echo "test-local-pr-check: a lock was asked for without the setting: $out" >&2; exit 1; }
rc=0; out="$(OMNITERM_MACHINE_LOCK="$LOCKS/lock" OMNITERM_MACHINE_LOCK_OWNER= lock_run 0)" || rc=$?
[[ $rc -eq 2 && "$out" == *"whose lock is it?"* && "$out" != *ran* ]] ||
  { echo "test-local-pr-check: a lock without an owner (exit $rc): $out" >&2; exit 1; }

# Behaviour: with every step and suite recorded as passed on the files as they are, a plan skips
# each step that may skip and still runs the scans; a changed input reruns its step and only that
# one. The suites are recorded too, so files the checkout has not committed yet (a change being
# gated, a planted crash smoke) cannot make the plan differ.
STATE="$WORK/state"
(
  cd "$ROOT"
  eval "$(sed -n '/^BUILD_LOGIC=/,/^)$/p' "$GATE")"
  for step in "${!INPUTS[@]}"; do
    read -r -a g <<<"${INPUTS[$step]}"
    python3 -I -B scripts/change-scope.py step record "$step" --state "$STATE" -- "${g[@]}"
  done
  mapfile -t all < <(python3 -I -B scripts/change-scope.py suites --all | cut -f1)
  python3 -I -B scripts/change-scope.py step record-suites --state "$STATE" "${all[@]}"
)
plan() { (cd "$ROOT" && OMNITERM_GATE_STATE="$STATE" "$GATE" --plan --base HEAD "$@" 2>/dev/null) | awk -F'\t' 'NF == 3 { print $1 "=" $2 }' | paste -sd' ' -; }
got="$(plan)"
[[ "$got" == "secrets=run docs=run scripts=skip allowlist=run duplicates=skip tunnel=skip vulnerabilities=run updates=run device=skip suites=skip crash-smoke=skip" ]] ||
  { echo "test-local-pr-check: plan with every step passed: $got" >&2; exit 1; }
got="$(plan --fresh)"
[[ "$got" == *"vulnerabilities=run"* && "$got" == *"device=run"* ]] || { echo "test-local-pr-check: --fresh plan: $got" >&2; exit 1; }
# One app file differs from what the device step passed on: the device step runs, the rest still skip.
python3 -I - "$STATE" <<'PY'
import json, pathlib, sys
state = pathlib.Path(sys.argv[1])
passes = json.loads((state / "passes.json").read_text())
manifest = json.loads((state / "manifests" / (passes["step:device"]["manifest"] + ".json")).read_text())
path = next(p for p in sorted(manifest) if p.startswith("app/src/main/"))
manifest[path] = "0" * 40
(state / "manifests" / "edited.json").write_text(json.dumps(manifest))
passes["step:device"]["manifest"] = "edited"
(state / "passes.json").write_text(json.dumps(passes))
PY
got="$(plan)"
[[ "$got" == *"device=run"* && "$got" == *"duplicates=skip"* && "$got" == *"scripts=skip"* && "$got" == *"vulnerabilities=run"* ]] ||
  { echo "test-local-pr-check: plan after an app file changed: $got" >&2; exit 1; }

# C2: a connected-test run that produced no result XMLs must fail the gate loudly (never a green
# "0 tests" pass). Negative control: an empty results dir.
empty_results="$WORK/empty-connected"
mkdir -p "$empty_results"
if "$ROOT/scripts/check-connected-test-results.sh" "$empty_results" >"$WORK/c2.out" 2>&1; then
  echo "test-local-pr-check: empty connected-test results dir must fail" >&2
  exit 1
fi
grep -q "no TEST-\*.xml files" "$WORK/c2.out" || {
  echo "test-local-pr-check: empty-results failure must name the missing XMLs" >&2
  cat "$WORK/c2.out" >&2
  exit 1
}
fake_results="$WORK/fake-connected"
mkdir -p "$fake_results"
cat >"$fake_results/TEST-com.example.Fake.xml" <<'XML'
<testsuite tests="1" failures="0" errors="0" skipped="0"/>
XML
"$ROOT/scripts/check-connected-test-results.sh" "$fake_results" >"$WORK/c2ok.out" 2>&1 || {
  echo "test-local-pr-check: results dir with a TEST xml must pass" >&2
  cat "$WORK/c2ok.out" >&2
  exit 1
}
# U7-12: an XML that executed nothing (every test skipped, or tests="0") is a filtered
# or miswired run, not a pass -- the count of files alone must not turn it green.
skipped_results="$WORK/skipped-connected"
mkdir -p "$skipped_results"
cat >"$skipped_results/TEST-com.example.Skipped.xml" <<'XML'
<testsuite tests="1" failures="0" errors="0" skipped="1"/>
XML
if "$ROOT/scripts/check-connected-test-results.sh" "$skipped_results" >"$WORK/c2skipped.out" 2>&1; then
  echo "test-local-pr-check: a connected run that skipped everything must fail (U7-12)" >&2
  cat "$WORK/c2skipped.out" >&2
  exit 1
fi
grep -q "no executed tests" "$WORK/c2skipped.out" || {
  echo "test-local-pr-check: the all-skipped failure must say no tests executed (U7-12)" >&2
  cat "$WORK/c2skipped.out" >&2
  exit 1
}
zero_results="$WORK/zero-connected"
mkdir -p "$zero_results"
cat >"$zero_results/TEST-com.example.Zero.xml" <<'XML'
<testsuite tests="0" failures="0" errors="0" skipped="0"/>
XML
if "$ROOT/scripts/check-connected-test-results.sh" "$zero_results" >"$WORK/c2zero.out" 2>&1; then
  echo "test-local-pr-check: a connected run with tests=\"0\" must fail (U7-12)" >&2
  cat "$WORK/c2zero.out" >&2
  exit 1
fi
grep -q "1 TEST-\*.xml file" "$WORK/c2ok.out" || {
  echo "test-local-pr-check: results summary must report the XML count" >&2
  cat "$WORK/c2ok.out" >&2
  exit 1
}
# The gate's device step must call the results check (not just print a 0-tests note).
grep -q 'check-connected-test-results.sh' "$GATE" || {
  echo "test-local-pr-check: gate must check for connected-test result XMLs" >&2
  exit 1
}

# C3: allowlist must fail as "not checked" when the policy cannot be read, unless explicitly
# opted out. Negative control: a fake gh that cannot read the setting.
fakebin="$WORK/fakebin"
mkdir -p "$fakebin"
cat >"$fakebin/gh" <<'SH'
#!/usr/bin/env bash
echo "HTTP 403: forbidden" >&2
exit 1
SH
chmod +x "$fakebin/gh"
if PATH="$fakebin:$PATH" "$ROOT/scripts/check-actions-allowlist.py" >"$WORK/c3.out" 2>&1; then
  echo "test-local-pr-check: allowlist must fail when policy cannot be read" >&2
  exit 1
fi
grep -q "not checked" "$WORK/c3.out" || {
  echo "test-local-pr-check: unreadable allowlist must report 'not checked'" >&2
  cat "$WORK/c3.out" >&2
  exit 1
}
grep -q "OMNITERM_ACTIONS_ALLOWLIST_OPT_OUT=not-checked" "$WORK/c3.out" || {
  echo "test-local-pr-check: unreadable allowlist must name the explicit opt-out" >&2
  cat "$WORK/c3.out" >&2
  exit 1
}
PATH="$fakebin:$PATH" OMNITERM_ACTIONS_ALLOWLIST_OPT_OUT=not-checked "$ROOT/scripts/check-actions-allowlist.py" >"$WORK/c3opt.out" 2>&1 || {
  echo "test-local-pr-check: explicit allowlist opt-out must allow the gate to continue" >&2
  cat "$WORK/c3opt.out" >&2
  exit 1
}
grep -q "not checked" "$WORK/c3opt.out" || {
  echo "test-local-pr-check: opt-out path must still say not checked" >&2
  cat "$WORK/c3opt.out" >&2
  exit 1
}

echo "test-local-pr-check: gate rules and plans checked"
