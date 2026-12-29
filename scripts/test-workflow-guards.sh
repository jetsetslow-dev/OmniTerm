#!/usr/bin/env bash
# Workflow wiring that only shows on GitHub, checked before a push. The CodeQL Go job must set up the
# pinned Go toolchain before CodeQL's init: init wraps the go it finds on PATH to watch the build,
# and putting the pinned go in front of that wrapper afterwards left CodeQL seeing no Go at all
# ("CodeQL could not process any code written in Go", PR #147). The release job must build one APK
# per architecture and check what it built (scripts/verify-release-apks.py) before any of it is
# hashed, attested or uploaded, against the app's own certificate when it publishes. Neither job that
# holds a signing key (release, debug) publishes a Gradle build scan. The vulnerability scans must stay in required jobs and run on every
# pull request: govulncheck and the advisory check in Dependency review's job, after the pinned Go
# toolchain, and the advisory check on both release graphs in PR Check's SBOM job, after they are
# built. On a pull request with no build-affecting change that SBOM job skips, so Dependency review
# checks main's SPDX release graphs instead; on a build-affecting pull request it does not, because
# PR Check checks that pull request's own graphs and main's older graph would fail its fix. In the
# release workflow, both scans run on every trigger in a job with no environment,
# secret or write permission that every publishing step waits for. PR Check repeats the changed
# test classes on one processor in a job of its own that waits for nothing but the change filter;
# Build & Test deliberately does not repeat them on every processor as well (backlog 2026-12-06
# deduplication; the push gate no longer runs them either). No workflow
# triggers on pull_request_target, which GitHub blocks in public repositories by default since
# 2026-12-02 (startup_failure: no job and no check, as on #164). The Dependabot checksum fixup runs on
# pull_request for Dependabot's own Gradle branches only, checks out main and never the pull
# request's ref, holds no write permission and opens no pull request, and checks every checksum it
# adds (scripts/verify-new-checksums.py --additions-only) after regenerating and before uploading. PR Check's unit tests, their one-processor repeats and the
# local gate run screenshot tests in Roborazzi's verify mode: without it a screenshot test draws
# and compares nothing. The iOS Check job compiles the iosArm64 (device) slice of the shared
# module and builds the app for iphoneos without signing, and runs the Go tunnel tests with
# GOOS=darwin on its macOS runner, so a device-only compile break and the darwin-only Go code
# are both exercised (IOS-5, IOS-7). Each rule is also shown failing on a copy of the workflow
# broken the way it guards against.
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
WORKFLOW="$ROOT/.github/workflows/codeql.yml"
RELEASE="$ROOT/.github/workflows/android-release.yml"
REVIEW="$ROOT/.github/workflows/dependency-review.yml"
PR_CHECK="$ROOT/.github/workflows/android-pr-check.yml"
TEST_GATE="$ROOT/.github/workflows/test-gate.yml"
FIXUP="$ROOT/.github/workflows/dependabot-verification-metadata.yml"
DOCS="$ROOT/.github/workflows/deploy-docs.yml"
IOS_CHECK="$ROOT/.github/workflows/ios-pr-check.yml"
DEBUG="$ROOT/.github/workflows/android-debug.yml"
LOCAL_GATE="$ROOT/scripts/local-pr-check.sh"

check() {
  python3 -I - "$1" <<'PY'
import re, sys
lines = open(sys.argv[1]).read().splitlines()
start = next((i for i, l in enumerate(lines) if l == "  analyze-go:"), None)
if start is None:
    sys.exit("codeql.yml has no analyze-go job")
end = next((i for i in range(start + 1, len(lines)) if re.match(r"^  [\w-]+:\s*$", lines[i])), len(lines))
job = lines[start:end]
setup = [i for i, l in enumerate(job) if "./scripts/go-toolchain.sh --github" in l]
init = [i for i, l in enumerate(job) if "github/codeql-action/init@" in l]
problems = []
if not setup or not init or setup[0] > init[0]:
    problems.append("the pinned Go toolchain (go-toolchain.sh --github) is not set up before CodeQL's init")
if any('eval "$(./scripts/go-toolchain.sh)"' in l for l in job):
    problems.append("a step puts the pinned go in front of CodeQL's wrapper after init (eval go-toolchain.sh)")
if not any(re.match(r"^\s+source-root:\s*tunnel\s*$", l) for l in job):
    problems.append("CodeQL's init does not limit the source root to tunnel/")
for p in problems:
    print(f"codeql.yml analyze-go: {p}")
sys.exit(1 if problems else 0)
PY
}

check_release() {
  python3 -I - "$1" <<'PY'
import re, sys
lines = open(sys.argv[1]).read().splitlines()
start = next((i for i, l in enumerate(lines) if l == "  release:"), None)
if start is None:
    sys.exit("android-release.yml has no release job")
end = next((i for i in range(start + 1, len(lines)) if re.match(r"^  [\w-]+:\s*$", lines[i])), len(lines))
steps = []
for l in lines[start:end]:
    m = re.match(r"^      - name: (.+)$", l)
    if m:
        steps.append((m.group(1), []))
    elif steps:
        steps[-1][1].append(l)
def first(test):
    """The first step with a line, not a comment, that passes test."""
    return next((i for i, (_, body) in enumerate(steps)
                 if any(test(l) for l in body if not l.lstrip().startswith("#"))), None)
problems = []
build = first(lambda l: ("./gradlew" in l or "gradle-with-offline-fallback.sh" in l) and "TASKS" in l)
if build is None or not any("-Pomniterm.abiSplits=true" in l for l in steps[build][1]):
    problems.append("the release build does not pass -Pomniterm.abiSplits=true, so no APK per architecture is built")
verify = first(lambda l: re.search(r"python3 (-I )?scripts/verify-release-apks\.py", l))
collect = first(lambda l: "scripts/collect-release-apks.sh" in l)
publish = first(lambda l: "sha256sum" in l or re.search(
    r"uses: (actions/(upload-artifact|attest-[\w-]+)|r0adkll/upload-google-play)@|gh release (create|upload)", l))
if build is not None and not any("-Domniterm.publishScan=false" in l for l in steps[build][1]):
    problems.append("the job that holds the signing key does not pass -Domniterm.publishScan=false")
if verify is None:
    problems.append("no step runs scripts/verify-release-apks.py")
else:
    if not re.search(r'if \[ "\$PUBLISH_EXTERNAL" = "true" \]; then\s+ARGS\+=\(--release-key\)\s+fi', "\n".join(steps[verify][1])):
        problems.append("a published release is not checked against the app's own certificate")
    if publish is not None and publish < verify:
        problems.append(f"'{steps[publish][0]}' runs before the release files are verified")
    if collect is None or collect > verify:
        problems.append("the release files are verified before the APKs are collected")
for p in problems:
    print(f"android-release.yml release: {p}")
sys.exit(1 if problems else 0)
PY
}

# check_debug <android-debug.yml>: no build scan from the job that holds the debug key, and a
# published APK carries that key's certificate.
check_debug() {
  local ok=0
  grep -q '^ *-Domniterm.publishScan=false$' "$1" && ! grep -q 'publishScan=true' "$1" || {
    echo "android-debug.yml: the job that holds the debug key does not pass -Domniterm.publishScan=false"; ok=1; }
  grep -qF 'grep -q "certificate SHA-256 digest: $DEBUG_CERTIFICATE' "$1" || {
    echo "android-debug.yml: a published debug APK is not checked against the stable debug key"; ok=1; }
  return "$ok"
}

# check_release_scan <android-release.yml>: nothing is published before both scans have passed on
# every trigger, from a job with no environment, secrets or write permission.
check_release_scan() {
  python3 -I - "$1" <<'PY'
import re, sys
lines = open(sys.argv[1]).read().splitlines()
jobs, current = {}, None
for l in lines[lines.index("jobs:") + 1:]:
    m = re.match(r"^  ([\w-]+):\s*$", l)
    if m:
        current = m.group(1)
        jobs[current] = []
    elif l.strip() and not l.startswith(" "):
        current = None
    elif current:
        jobs[current].append(l)
def key(job, name):
    """The job-level [name], a folded block included, whitespace normalised; None when absent."""
    body = jobs[job]
    for i, l in enumerate(body):
        m = re.match(rf"^    {name}:\s*(.*)$", l)
        if m:
            value = [] if m.group(1) in (">-", ">", "|", "|-") else [m.group(1)]
            for f in body[i + 1:]:
                if f.strip() and len(f) - len(f.lstrip()) <= 4:
                    break
                if not f.lstrip().startswith("#"):
                    value.append(f.strip())
            return " ".join(" ".join(value).split())
    return None
def needs(job):
    return {n.strip() for n in (key(job, "needs") or "").strip("[]").split(",") if n.strip()}
def upstream(job, seen=()):
    """Every job [job] waits for, directly or not."""
    found = set()
    for n in needs(job) - set(seen):
        if n in jobs:
            found |= {n} | upstream(n, (*seen, job))
    return found
def steps(job):
    found = []
    for l in jobs[job]:
        m = re.match(r"^      - name: (.+)$", l)
        if m:
            found.append([m.group(1), None, []])
        elif found and not l.lstrip().startswith("#"):
            c = re.match(r"^        if: (.+)$", l)
            if c:
                found[-1][1] = c.group(1)
            found[-1][2].append(l)
    return found
PUBLISH = re.compile(r"uses: (actions/(upload-artifact|attest-[\w-]+)|r0adkll/upload-google-play)@|gh release (create|upload|edit)")
CHECKS = {
    "govulncheck": ["scripts/check-go-vulnerabilities.py"],
    "the advisory check": ["scripts/check-dependency-advisories.py", "playStoreReleaseRuntimeClasspath.bom.json",
                           "openSourceReleaseRuntimeClasspath.bom.json", "--go-mod tunnel/go.mod",
                           "--go-package tunnel", "--actions .github"],
}
def where(needles):
    return next(((j, i) for j in jobs for i, (_, _, body) in enumerate(steps(j))
                 if all(any(n in l for l in body) for n in needles)), None)
problems = []
found = {}
for name, needles in CHECKS.items():
    at = where(needles)
    if at is None:
        problems.append(f"no job runs {name} (with {', '.join(needles[1:]) or 'its defaults'})")
    else:
        found[name] = at
        job, i = at
        if steps(job)[i][1]:
            problems.append(f"'{steps(job)[i][0]}' has a condition, so a trigger can skip {name}")
sbom = where(["scripts/generate-release-sboms.sh"])
if "the advisory check" in found and (sbom is None or sbom[0] != found["the advisory check"][0]
                                      or sbom[1] > found["the advisory check"][1]):
    problems.append("the advisory check does not follow scripts/generate-release-sboms.sh in its job")
for job in jobs:
    for p, (name, _, body) in enumerate(steps(job)):
        if not any(PUBLISH.search(l) for l in body):
            continue
        for check, (scan_job, i) in found.items():
            if not (scan_job in upstream(job) or (scan_job == job and i < p)):
                problems.append(f"'{name}' in {job} can run before {check}")
for scan_job in {j for j, _ in found.values()}:
    for job in jobs:
        if scan_job in needs(job) and key(scan_job, "if") not in (None, key(job, "if")):
            problems.append(f"{scan_job}'s condition is not {job}'s, so a trigger that runs {job} can skip the scan")
    # The scan has to finish before an environment (production's approval) is asked for.
    body = "\n".join(jobs[scan_job])
    if key(scan_job, "environment") or "secrets." in body or not re.search(
            r"^    permissions:\n      contents: read\n(?!      )", body + "\n", re.M):
        problems.append(f"{scan_job}, which scans, must hold no environment or secret and only contents: read")
# "The app has not changed" may skip main's automatic prerelease, never a tag or a manual run, and
# anything but a clear "false" builds.
if "changes" not in jobs:
    problems.append("no job looks whether the app has changed")
else:
    trigger = key("changes", "if") or ""
    for event in ("github.event_name == 'workflow_run' &&", "|| github.event_name == 'push'", "|| github.event_name == 'workflow_dispatch'"):
        if event not in trigger:
            problems.append(f"changes, which every job waits for, no longer runs on: {event}")
    asks = [c for _, c, body in steps("changes") if any("scripts/app-changed.py" in l for l in body)]
    if asks != ["github.event_name == 'workflow_run'"]:
        problems.append("only main's automatic prerelease may ask scripts/app-changed.py")
    for job in {"release"} | {j for j, _ in found.values()}:
        if "changes" not in needs(job) or key(job, "if") != "needs.changes.outputs.app != 'false'":
            problems.append(f"{job} must run unless changes answered 'false'")
for p in problems:
    print(f"android-release.yml: {p}")
sys.exit(1 if problems else 0)
PY
}

# check_scans <dependency-review.yml> <android-pr-check.yml>
check_scans() {
  python3 -I - "$1" "$2" <<'PY'
import re, sys
def steps(path, job):
    """[name, condition, lines] for each step of [job] in the workflow at [path], comments left out."""
    lines = open(path).read().splitlines()
    start = next((i for i, l in enumerate(lines) if l == f"  {job}:"), None)
    if start is None:
        sys.exit(f"{path}: no {job} job")
    end = next((i for i in range(start + 1, len(lines)) if re.match(r"^  [\w-]+:\s*$", lines[i])), len(lines))
    found = []
    for l in lines[start:end]:
        m = re.match(r"^      - name: (.+)$", l)
        if m:
            found.append([m.group(1), None, []])
        elif found and not l.lstrip().startswith("#"):
            c = re.match(r"^        if: (.+)$", l)
            if c:
                found[-1][1] = c.group(1)
            found[-1][2].append(l)
    return found
def first(found, *needles):
    return next((i for i, (_, _, body) in enumerate(found) if all(any(n in l for l in body) for n in needles)), None)
problems = []
review = steps(sys.argv[1], "review")
setup = first(review, "./scripts/go-toolchain.sh --github")
govuln = first(review, "scripts/check-go-vulnerabilities.py")
advisories = first(review, "scripts/check-dependency-advisories.py", "--go-mod tunnel/go.mod", "--go-package tunnel",
                   "--actions .github")
if govuln is None:
    problems.append("dependency-review.yml review: no step runs scripts/check-go-vulnerabilities.py")
elif setup is None or setup > govuln:
    problems.append("dependency-review.yml review: govulncheck runs before the pinned Go toolchain is set up")
if advisories is None:
    problems.append("dependency-review.yml review: no step checks tunnel/go.mod, its packages and the Actions for advisories")
elif setup is None or setup > advisories:
    problems.append("dependency-review.yml review: the Go advisory check runs before the pinned Go toolchain is set up")
for i in (setup, govuln, advisories):
    if i is not None and review[i][1]:
        problems.append(f"dependency-review.yml review: '{review[i][0]}' has a condition, so a pull request can skip it")
detector = next((i for i, step in enumerate(review)
                 if step[0] == "Detect whether this pull request changes the build"), None)
if detector is None:
    problems.append("dependency-review.yml review: no build-change detector for the main release graph check")
else:
    if review[detector][1] != "github.event_name == 'pull_request'":
        problems.append("dependency-review.yml review: the build-change detector does not run only on pull requests")
    body = "\n".join(review[detector][2])
    for needle in ('git diff --name-only "$BASE_SHA" "$HEAD_SHA"', "code=true", "code=false",
                   "dependency-review)\\.yml$"):
        if needle not in body:
            problems.append(f"dependency-review.yml review: the build-change detector does not contain {needle}")
spdx = first(review, "dependency-graph/sbom", "scripts/check-dependency-advisories.py", "--spdx")
if spdx is None:
    problems.append("dependency-review.yml review: no step checks main's release Maven graph from its SPDX export")
else:
    expected = "github.event_name != 'pull_request' || steps.build-changes.outputs.code == 'false'"
    if review[spdx][1] != expected:
        problems.append("dependency-review.yml review: main's release Maven graph is not checked exactly on "
                        "non-pull-request runs and pull requests with no build-affecting change")
    if detector is not None and detector > spdx:
        problems.append("dependency-review.yml review: main's release Maven graph is checked before the "
                        "build-change detector that decides whether to run it")
if not re.search(r"^  pull_request:", open(sys.argv[1]).read(), re.M):
    problems.append("dependency-review.yml: not run on pull requests")
sbom = steps(sys.argv[2], "sbom-check")
maven = first(sbom, "scripts/check-dependency-advisories.py",
              "playStoreReleaseRuntimeClasspath.bom.json", "openSourceReleaseRuntimeClasspath.bom.json")
built = first(sbom, "scripts/generate-release-sboms.sh")
if maven is None or built is None or maven < built or sbom[maven][1]:
    problems.append("android-pr-check.yml sbom-check: the release graphs are not checked for advisories after they are built")
for p in problems:
    print(p)
sys.exit(1 if problems else 0)
PY
}

# check_repeats <android-pr-check.yml>: the one-processor repeats are the only repeats, run on
# every changed test class in parallel with Build & Test, which itself must not repeat them. The
# parts together take every class, and only a part without classes may leave the step out.
check_repeats() {
  python3 -I - "$1" <<'PY'
import re, sys
lines = open(sys.argv[1]).read().splitlines()
def job(name):
    start = next((i for i, l in enumerate(lines) if l == f"  {name}:"), None)
    if start is None:
        return None
    end = next((i for i in range(start + 1, len(lines)) if re.match(r"^  [\w-]+:\s*$", lines[i])), len(lines))
    return [l for l in lines[start:end] if not l.lstrip().startswith("#")]
problems = []
one = job("repeat-one-cpu")
if one is None:
    problems.append("no repeat-one-cpu job")
else:
    if not any(re.match(r"^    needs: changes\s*$", l) for l in one):
        problems.append("repeat-one-cpu must need only the change filter, so it runs beside Build & Test")
    if any(re.match(r"^    if:", l) for l in one):
        problems.append("repeat-one-cpu has a condition; a part with nothing to repeat must still report")
    body = "\n".join(one)
    parts = re.search(r"^        part: \[(.+)\]$", body, re.M)
    parts = parts.group(1).split(", ") if parts else []
    if not parts or parts != [f"{n}/{len(parts)}" for n in range(1, len(parts) + 1)]:
        problems.append(f"repeat-one-cpu does not run every part exactly once: {parts}")
    find = re.search(r"- name: Find the classes to repeat\n(.*?)(?=\n      - name: )", body, re.S)
    if find is None or "        if:" in find.group(1) or "exit 0" not in find.group(1).split("PASSED")[-1].split("\n")[0] \
            or '--base "$BASE_SHA" --part "$PART" --list' not in find.group(1):
        problems.append("repeat-one-cpu does not list the part's classes unless they passed already")
    step = re.search(r"- name: Repeat changed unit tests on one processor\n(.*?)(?=\n      - name: |\Z)", body, re.S)
    if step is None:
        problems.append("repeat-one-cpu has no repeat step")
    else:
        text = step.group(1)
        for needle in ("scripts/repeat-changed-tests.sh", '--base "$BASE_SHA"', "--runs 5", "--cpus 1", '--part "$PART"'):
            if needle not in text:
                problems.append(f"the one-processor repeat step does not pass {needle}")
        if re.findall(r"^        if: (.+)$", text, re.M) != ["steps.classes.outputs.any == 'true'"]:
            problems.append("the one-processor repeat step does not run exactly when there are classes to repeat")
both = (job("build-and-test") or []) + (job("tooling") or [])
if any("scripts/repeat-changed-tests.sh" in l for l in both):
    problems.append("Build & Test repeats the changed tests again; repeats belong to "
                    "repeat-one-cpu only (backlog 2026-12-06 deduplication)")
for p in problems:
    print(f"android-pr-check.yml: {p}")
sys.exit(1 if problems else 0)
PY
}

check_triggers() { # check_triggers <fixup workflow> [other workflows...]
  python3 -I - "$@" <<'PY'
import re, sys
problems = []
for path in sys.argv[1:]:
    text = "\n".join(l for l in open(path).read().splitlines() if not l.lstrip().startswith("#"))
    if re.search(r"\bpull_request_target\b", text):
        problems.append(f"{path.rsplit('/', 1)[-1]} triggers on pull_request_target, which GitHub blocks in public "
                        "repositories by default (startup_failure, no check)")
lines = [l for l in open(sys.argv[1]).read().splitlines() if not l.lstrip().startswith("#")]
body = "\n".join(lines)
trigger = re.search(r"^on:\n((?:  .*\n|\n)*)", body + "\n", re.M)
if not trigger or not re.match(r"  pull_request:\s*$", trigger.group(1).splitlines()[0]):
    problems.append("the checksum fixup does not run on pull_request")
condition = re.search(r"^    if: >-\n((?:      .*\n)+)", body + "\n", re.M)
needed = ("github.actor == 'dependabot[bot]'", "github.event.pull_request.head.repo.full_name == github.repository",
          "startsWith(github.event.pull_request.head.ref, 'dependabot/gradle/')")
if not condition or any(n not in condition.group(1) for n in needed) or "||" in condition.group(1):
    problems.append("the checksum fixup's job is not limited to Dependabot's own Gradle branches in this repository")
refs = re.findall(r"^\s+ref:\s*(\S+)", body, re.M)
if refs != ["main"] or "actions/checkout@" not in body:
    problems.append(f"the checksum fixup checks out something other than main: {refs}")
if re.search(r"github\.event\.pull_request\.head\.(ref|sha)\b[^\n]*\n?[^\n]*\bgit (fetch|checkout|switch)", body) or \
        re.search(r"git (fetch|checkout|switch)[^\n]*(HEAD_SHA|PR_HEAD_REF|pull_request\.head)", body):
    problems.append("the checksum fixup fetches or checks out the pull request's code")
if re.search(r"^\s+[\w-]+:\s*write\b", body, re.M) or re.search(r"gh pr (create|merge)|git/refs|\bgit push\b", body):
    problems.append("the checksum fixup can write to the repository; it only uploads an artifact for the keeper")
regenerate = body.find("refresh-verification-metadata.sh --write")
check = body.find("scripts/verify-new-checksums.py --additions-only")
upload = body.find("actions/upload-artifact@")
if check < 0 or upload < 0 or not regenerate < check < upload:
    problems.append("the checksum fixup does not check every new checksum between regenerating and uploading")
for p in problems:
    print(f"workflow triggers: {p}")
sys.exit(1 if problems else 0)
PY
}

# check_screenshots <android-pr-check.yml> <local-pr-check.sh>: every step that runs the unit
# tests passes Roborazzi's verify flag, so screenshot tests compare against their committed
# pictures instead of re-recording them in the checkout and passing unread.
check_screenshots() {
  python3 -I - "$1" "$2" <<'PY'
import re, sys
FLAG = "-Proborazzi.test.verify=true"
problems = []
text = open(sys.argv[1]).read()
# The unit tests themselves run through scripts/ci-gradle-gate.sh, whose test pins the flag.
for name in ("Repeat changed unit tests on one processor",):
    m = re.search(r"\n      - name: " + re.escape(name) + r"\n(.*?)(?=\n      - name: |\n  [\w-]+:\n|\Z)", text, re.S)
    body = "\n".join(l for l in (m.group(1).splitlines() if m else []) if not l.lstrip().startswith("#"))
    if m is None:
        problems.append(f"android-pr-check.yml: no '{name}' step")
    elif FLAG not in body:
        problems.append(f"android-pr-check.yml '{name}': screenshot tests do not verify ({FLAG} missing)")
gate = open(sys.argv[2]).read()
args = re.search(r"^GRADLE_ARGS=\((.*?)^\)", gate, re.S | re.M)
gate_args = "\n".join(l for l in (args.group(1).splitlines() if args else []) if not l.lstrip().startswith("#"))
if FLAG not in gate_args:
    problems.append(f"local-pr-check.sh: GRADLE_ARGS does not pass {FLAG}")
for p in problems:
    print(p)
sys.exit(1 if problems else 0)
PY
}

# check_test_gate <test-gate.yml> <android-pr-check.yml> <codeql.yml>: the parallel gate runs every
# part of both variants' tests once, the shared tests and both lints; Build & Test requires it and
# always reports; and main runs it before a prerelease.
check_test_gate() {
  python3 -I - "$@" <<'PY'
import re, sys
gate, pr, main, release = ("\n".join(l for l in open(p).read().splitlines() if not l.lstrip().startswith("#")) + "\n"
                  for p in sys.argv[1:5])
def job(text, name):
    m = re.search(rf"^  {name}:\n((?:    .*\n|\n)*)", text, re.M)
    return m.group(1) if m else ""
problems = []
tasks = re.findall(r"^            tasks: (.+)$", gate, re.M)
for variant in ("OpenSource", "PlayStore"):
    parts = [m.groups() for t in tasks if (m := re.fullmatch(rf":app:test{variant}DebugUnitTest -Pomniterm\.testShard=(\d+)/(\d+)", t))]
    total = {n for _, n in parts}
    if len(total) != 1 or sorted(int(p) for p, _ in parts) != list(range(1, int(next(iter(total))) + 1)):
        problems.append(f"test-gate.yml: the {variant} tests are not every part exactly once: {parts}")
    if not any(f":app:lint{variant}Debug" in t.split() for t in tasks):
        problems.append(f"test-gate.yml: no {variant} lint")
if not any(":shared:testAndroidHostTest" in t.split() for t in tasks):
    problems.append("test-gate.yml: the shared module's tests are missing")
if "continue-on-error" in gate or "ci-gradle-gate.sh test $GATE_TASKS" not in gate:
    problems.append("test-gate.yml: a part's failure is ignored, or its tasks are not run")
USES = "    uses: ./.github/workflows/test-gate.yml\n"
required = job(pr, "build-and-test")
WITH = "    with:\n      passed: ${{ needs.changes.outputs.passed }}\n      only: ${{ needs.changes.outputs.only }}\n"
if USES + WITH not in job(pr, "tests") or re.search(r"^    if:", job(pr, "tests"), re.M):
    problems.append("android-pr-check.yml: the tests are not told what already passed, or can be skipped whole")
if "    with:" in job(main, "test-gate"):
    problems.append("codeql.yml: main leaves out parts of the tests")
# A part may leave its steps out only when the lookup says it passed, and must run what is left.
SKIP = "      RUNS: ${{ !contains(fromJSON(inputs.passed), format('Tests / {0}', matrix.name)) }}\n"
ONLY = "          GATE_ONLY: ${{ fromJSON(inputs.only)[format('Tests / {0}', matrix.name)] }}\n"
RUN = "      - name: Run unit tests and Android lint\n        if: env.RUNS == 'true'\n"
if SKIP not in gate or ONLY not in gate or RUN not in gate or '        default: "[]"\n' not in gate or '        default: "{}"\n' not in gate:
    problems.append("test-gate.yml: a part can leave its tests out without having passed before")
lookup = 'python3 -I -B scripts/already-passed.py plan >> "$GITHUB_OUTPUT"'
if lookup not in job(pr, "changes"):
    problems.append("android-pr-check.yml: the lookup does not run scripts/already-passed.py")
if "    needs: [changes, tooling, tests]\n    if: always()\n" not in required \
        or '[ "$TESTS" = success ] || exit 1\n' not in required \
        or '[ "$TOOLING" = success ] || { [ "$CODE" = false ] && [ "$TOOLING" = skipped ]; }\n' not in required or "continue-on-error" in required:
    problems.append("android-pr-check.yml: Build & Test does not always report and require the tooling and the tests")
tooling = re.search(r"- name: Validate release and CI tooling\n        run: \|\n((?:          .*\n)+)", job(pr, "tooling"))
listed = [l.strip() for l in tooling.group(1).splitlines()] if tooling else []
if len(listed) < 10 or listed[:2] != ["failed=()", 'check() { echo "== $*"; "$@" || failed+=("$*"); }'] \
        or not all(l.startswith("check ") for l in listed[2:-1]) \
        or listed[-1] != """if [ "${#failed[@]}" -gt 0 ]; then printf 'FAILED: %s\\n' "${failed[@]}"; exit 1; fi""":
    problems.append("android-pr-check.yml: a failed tooling check is ignored, or holds back the checks after it")
RUNS = "    needs: tested\n    if: ${{ !cancelled() && github.event_name != 'pull_request' && needs.tested.outputs.reuse != 'true' }}\n"
if USES not in job(main, "test-gate") or RUNS not in job(main, "test-gate") or RUNS not in job(main, "migrations"):
    problems.append("codeql.yml: main neither runs the tests and migrations nor proves the pull request did")
if './scripts/pr-already-tested.sh "$GITHUB_SHA" >> "$GITHUB_OUTPUT"' not in job(main, "tested"):
    problems.append("codeql.yml: the lookup does not run scripts/pr-already-tested.sh on this commit")
if not all(any(f":app:lintVital{v}Release" in t.split() for t in tasks) for v in ("OpenSource", "PlayStore")):
    problems.append("test-gate.yml: no release lint, which the signed build leaves out")
if "reuse-tunnel" in release or "OMNITUNNEL_REUSE" in release:
    problems.append("a signed build reuses a tunnel library built elsewhere")
for p in problems:
    print(p)
sys.exit(1 if problems else 0)
PY
}

# check_migration_results <codeql.yml>: main's Room migration matrix runs the same
# connected-results check as PR Check's (U7-11), so a filtered run that executed
# nothing cannot pass the prerelease gate on Gradle's exit code alone.
check_migration_results() {
  python3 -I - "$1" <<'PY'
import re, sys
text = open(sys.argv[1]).read()
m = re.search(r"\n      - name: Validate Room migration matrix\n(.*?)(?=\n      - name: |\n  [\w-]+:\n|\Z)", text, re.S)
problems = []
if m is None:
    problems.append("codeql.yml: no 'Validate Room migration matrix' step")
elif "check-connected-test-results.sh" not in m.group(1):
    problems.append("codeql.yml 'Validate Room migration matrix': no connected-results check (U7-11)")
for p in problems:
    print(p)
sys.exit(1 if problems else 0)
PY
}

# check_offline_fallback <workflow>: the offline fallback never wraps a test task
# (U7-1): a failing test rerun with --offline could come back green. The wrapper
# itself also refuses test tasks; this keeps workflows from asking it to.
check_offline_fallback() {
  python3 -I - "$1" <<'PY'
import re, sys
path = sys.argv[1]
text = "\n".join(l for l in open(path).read().splitlines() if not l.lstrip().startswith("#"))
problems = []
# Each wrapper use, with the rest of its step (folded runs included).
for m in re.finditer(r"gradle-with-offline-fallback\.sh", text):
    tail = text[m.end():]
    step_end = re.search(r"\n      - name: |\n  [\w-]+:\n", tail)
    step = tail[:step_end.start()] if step_end else tail
    if re.search(r"(^|\s)(:[\w-]+:)?(test[A-Z]\w*|connected\w*AndroidTest)\b|:app:test|:shared:test", step):
        problems.append(f"{path.rsplit('/', 1)[-1]}: the offline fallback wraps a test task")
for p in problems:
    print(p)
sys.exit(1 if problems else 0)
PY
}

# check_rekor_attest <android-release.yml>: the wait/retry behind each attestation is
# keyed on the first attempt's outcome (U7-2). A step failing under continue-on-error
# has outcome failure but conclusion success, so failure() never fires for it: gating
# a later step on failure() to react to such a step means the later step never runs.
check_rekor_attest() {
  python3 -I - "$1" <<'PY'
import re, sys
lines = open(sys.argv[1]).read().splitlines()
start = next((i for i, l in enumerate(lines) if l == "  release:"), None)
if start is None:
    sys.exit("android-release.yml has no release job")
end = next((i for i in range(start + 1, len(lines)) if re.match(r"^  [\w-]+:\s*$", lines[i])), len(lines))
steps = []  # [name, condition, id, continue_on_error, body]
for l in lines[start:end]:
    m = re.match(r"^      - name: (.+)$", l)
    if m:
        steps.append([m.group(1), None, None, False, []])
    elif steps and not l.lstrip().startswith("#"):
        c = re.match(r"^        if: (.+)$", l)
        if c:
            steps[-1][1] = c.group(1)
        i = re.match(r"^        id: (.+)$", l)
        if i:
            steps[-1][2] = i.group(1)
        if re.match(r"^        continue-on-error: true\s*$", l):
            steps[-1][3] = True
        steps[-1][4].append(l)
def step(name):
    return next((s for s in steps if s[0] == name), None)
problems = []
for i, s in enumerate(steps):
    if s[1] and "failure()" in s[1] and any(p[3] for p in steps[:i]):
        problems.append(f"'{s[0]}' is gated on failure() to react to a continue-on-error step, which never puts the job in the failed state (U7-2)")
TRIPLES = [
    ("Attest release artifact provenance", "Wait for Rekor transparency log (provenance retry)",
     "Retry attestation of release artifact provenance", "attest-provenance", "attest-provenance-retry"),
    ("Attest AAB dependency SBOM", "Wait for Rekor transparency log (AAB SBOM retry)",
     "Retry attestation of AAB dependency SBOM", "attest-sbom-aab", "attest-sbom-aab-retry"),
    ("Attest source-available APK dependency SBOM", "Wait for Rekor transparency log (APK SBOM retry)",
     "Retry attestation of source-available APK dependency SBOM", "attest-sbom-apk", "attest-sbom-apk-retry"),
]
for first_name, wait_name, retry_name, first_id, retry_id in TRIPLES:
    first, wait, retry = step(first_name), step(wait_name), step(retry_name)
    if first is None or wait is None or retry is None:
        problems.append(f"attestation triple {first_name!r} is incomplete")
        continue
    if first[2] != first_id:
        problems.append(f"'{first_name}' has no id {first_id}, so its outcome cannot gate the retry")
    if not first[3]:
        problems.append(f"'{first_name}' does not continue on error, so a Rekor outage fails the release")
    for follower, label in ((wait, "wait"), (retry, "retry")):
        cond = follower[1] or ""
        if f"steps.{first_id}.outcome == 'failure'" not in cond:
            problems.append(f"'{follower[0]}' ({label}) is not gated on steps.{first_id}.outcome == 'failure'")
        if "failure()" in cond:
            problems.append(f"'{follower[0]}' ({label}) uses failure(), which a continue-on-error step never triggers")
    if retry[2] != retry_id:
        problems.append(f"'{retry_name}' has no id {retry_id}")
note = step("Note any skipped attestations")
if note is None:
    problems.append("no 'Note any skipped attestations' step")
else:
    body = "\n".join(note[4])
    for _, _, _, first_id, retry_id in TRIPLES:
        if f"steps.{first_id}.outcome" not in body or f"steps.{retry_id}.outcome" not in body or '!= "success"' not in body:
            problems.append(f"the note step does not warn when {first_id} failed and {retry_id} did not succeed")
for p in problems:
    print(f"android-release.yml release: {p}")
sys.exit(1 if problems else 0)
PY
}

# check_docs <deploy-docs.yml>: upload and deploy are separate jobs (U7-3). In one
# job deploy-pages runs ~0.5s after the upload finalises, before the run's artifact
# listing catches up ("No artifacts named github-pages were found"), and a rerun
# uploads a second artifact that deploy-pages then rejects as a duplicate. The job
# boundary gives the listing time to settle, and re-running failed jobs reruns only
# deploy, with no second upload -- so no overwrite either.
check_docs() {
  python3 -I - "$1" <<'PY'
import re, sys
lines = open(sys.argv[1]).read().splitlines()
jobs, current = {}, None
for l in lines[lines.index("jobs:") + 1:]:
    m = re.match(r"^  ([\w-]+):\s*$", l)
    if m:
        current = m.group(1)
        jobs[current] = []
    elif l.strip() and not l.startswith(" "):
        current = None
    elif current:
        jobs[current].append(l)
problems = []
if "build" not in jobs:
    problems.append("deploy-docs.yml has no build job")
if "deploy" not in jobs:
    problems.append("deploy-docs.yml has no deploy job")
if "build" in jobs and "deploy" in jobs:
    build, deploy = "\n".join(jobs["build"]), "\n".join(jobs["deploy"])
    if "upload-artifact@" not in build:
        problems.append("the build job does not upload the docs artifact")
    if "deploy-pages@" in build:
        problems.append("the build job also deploys, in the same job as the upload (U7-3)")
    if "configure-pages@" in build:
        problems.append("the build job runs configure-pages without Pages permission")
    if "configure-pages@" not in deploy:
        problems.append("the deploy job does not configure Pages")
    if not re.search(r"^    needs: build\s*$", build + "\n" + deploy, re.M) or "needs: build" not in deploy:
        problems.append("the deploy job does not need the build job")
    if "deploy-pages@" not in deploy:
        problems.append("the deploy job has no deploy-pages step")
    if "upload-artifact@" in deploy:
        problems.append("the deploy job uploads again, so a rerun of failed jobs duplicates the artifact")
    if not re.search(r"^    environment:\n      name: github-pages\s*$", deploy, re.M):
        problems.append("the deploy job does not hold the github-pages environment")
text = "\n".join(l for l in lines if not l.lstrip().startswith("#"))
if re.search(r"^\s+overwrite:\s*true\s*$", text, re.M):
    problems.append("deploy-docs.yml still sets overwrite on the upload (U7-3)")
if "group: pages" not in text:
    problems.append("deploy-docs.yml no longer serialises Pages deployments")
for p in problems:
    print(p)
sys.exit(1 if problems else 0)
PY
}

# check_ios <ios-pr-check.yml>: the shared module compiles and links its framework for the
# iosArm64 device slice, the app builds for iphoneos with signing off, and the Go tunnel tests
# run as darwin tests on the macOS runner (IOS-5, IOS-7).
check_ios() {
  python3 -I - "$1" <<'PY'
import re, sys
job = re.search(r"^  ios:\n(.*?)(?=^  \S|\Z)", open(sys.argv[1]).read(), re.M | re.S)
text = job.group(1) if job else ""
def step(name):
    m = re.search(r"\n      - name: " + re.escape(name) + r"\n(.*?)(?=\n      - name: |\Z)", text, re.S)
    return m.group(1) if m else None
problems = []
job_name = re.search(r"^    name: (.+)$", text, re.M)
if job_name is None or job_name.group(1) != "iOS build and tests":
    problems.append("the ios job is not named 'iOS build and tests', so its required check changes")
if not re.search(r"^    runs-on: macos", text, re.M):
    problems.append("the ios job does not run on a macOS runner, so GOOS=darwin Go tests cannot run there")
compile_step = step("Compile the shared module for iOS devices")
if compile_step is None:
    problems.append("no step compiles the shared module for iOS devices (IOS-5)")
else:
    for task in (":shared:compileKotlinIosArm64", ":shared:linkDebugFrameworkIosArm64"):
        if task not in compile_step:
            problems.append(f"'Compile the shared module for iOS devices' does not run {task} (IOS-5)")
device_step = step("Build the iOS app for devices")
if device_step is None:
    problems.append("no step builds the iOS app for devices (IOS-5)")
else:
    if "-sdk iphoneos" not in device_step:
        problems.append("'Build the iOS app for devices' does not build for the iphoneos (device) SDK (IOS-5)")
    if "CODE_SIGNING_ALLOWED=NO" not in device_step:
        problems.append("'Build the iOS app for devices' does not keep signing off (IOS-5)")
    if not re.search(r"^\s+build\s*$", device_step, re.M):
        problems.append("'Build the iOS app for devices' is not a compile-only build (IOS-5)")
go_step = step("Run the Go tunnel tests on darwin")
if go_step is None:
    problems.append("no step runs the Go tunnel tests on darwin (IOS-7)")
else:
    if "./scripts/test-tunnel.sh" not in go_step:
        problems.append("'Run the Go tunnel tests on darwin' does not run scripts/test-tunnel.sh (IOS-7)")
    if "GOOS: darwin" not in go_step:
        problems.append("'Run the Go tunnel tests on darwin' does not pass GOOS=darwin (IOS-7)")
for p in problems:
    print(f"ios-pr-check.yml: {p}")
sys.exit(1 if problems else 0)
PY
}

check "$WORKFLOW"
for workflow in "$ROOT"/.github/workflows/*.yml; do check_offline_fallback "$workflow"; done
check_rekor_attest "$RELEASE"
check_docs "$DOCS"
check_repeats "$PR_CHECK"
check_triggers "$FIXUP" "$ROOT"/.github/workflows/*.yml
check_release "$RELEASE"
check_debug "$DEBUG"
check_release_scan "$RELEASE"
check_scans "$REVIEW" "$PR_CHECK"
check_screenshots "$PR_CHECK" "$LOCAL_GATE"
check_migration_results "$WORKFLOW"
check_ios "$IOS_CHECK"
check_test_gate "$TEST_GATE" "$PR_CHECK" "$WORKFLOW" "$RELEASE"
check_test_gate "$TEST_GATE" "$PR_CHECK" "$WORKFLOW" "$ROOT/.github/workflows/android-debug.yml"

work="$(mktemp -d)"
trap 'rm -rf "$work"' EXIT
# expect_failure [--release] <name> <Python writing argv[1], the workflow, broken that way to argv[2]>
# --review and --pr-check break dependency-review.yml or android-pr-check.yml, for check_scans.
expect_failure() {
  local checker=check source="$WORKFLOW"
  case "$1" in
    --release) checker=check_release source="$RELEASE"; shift ;;
    --debug) checker=check_debug source="$DEBUG"; shift ;;
    --release-scan) checker=check_release_scan source="$RELEASE"; shift ;;
    --review) checker=check_scans source="$REVIEW"; shift ;;
    --pr-check) checker=check_scans source="$PR_CHECK"; shift ;;
    --repeats) checker=check_repeats source="$PR_CHECK"; shift ;;
    --triggers) checker=check_triggers source="$FIXUP"; shift ;;
    --screens) checker=check_screenshots source="$PR_CHECK"; shift ;;
    --screens-gate) checker=check_screenshots source="$LOCAL_GATE"; shift ;;
    --offline-fallback) checker=check_offline_fallback source="$TEST_GATE"; shift ;;
    --release-attest) checker=check_rekor_attest source="$RELEASE"; shift ;;
    --docs) checker=check_docs source="$DOCS"; shift ;;
    --test-gate) checker=check_test_gate source="$TEST_GATE"; shift ;;
    --gate-pr) checker=check_test_gate source="$PR_CHECK"; shift ;;
    --gate-release) checker=check_test_gate source="$RELEASE"; shift ;;
    --gate-main) checker=check_test_gate source="$WORKFLOW"; shift ;;
    --migration-results) checker=check_migration_results source="$WORKFLOW"; shift ;;
    --ios) checker=check_ios source="$IOS_CHECK"; shift ;;
  esac
  local name="$1" broken="$work/$1.yml"
  python3 -I -c "$2" "$source" "$broken"
  if cmp -s "$source" "$broken"; then
    echo "test-workflow-guards: the '$name' copy is unchanged; the rule is not exercised" >&2
    exit 1
  fi
  local args=("$broken")
  if [[ "$source" == "$REVIEW" ]]; then args=("$broken" "$PR_CHECK"); fi
  if [[ "$source" == "$PR_CHECK" && "$checker" == check_scans ]]; then args=("$REVIEW" "$broken"); fi
  if [[ "$checker" == check_screenshots ]]; then
    if [[ "$source" == "$PR_CHECK" ]]; then args=("$broken" "$LOCAL_GATE"); else args=("$PR_CHECK" "$broken"); fi
  fi
  if [[ "$checker" == check_test_gate ]]; then
    args=("$TEST_GATE" "$PR_CHECK" "$WORKFLOW" "$RELEASE")
    case "$source" in
      "$TEST_GATE") args[0]="$broken" ;;
      "$PR_CHECK") args[1]="$broken" ;;
      "$WORKFLOW") args[2]="$broken" ;;
      *) args[3]="$broken" ;;
    esac
  fi
  if "$checker" "${args[@]}" >/dev/null; then
    echo "test-workflow-guards: '$name' passed the check" >&2
    exit 1
  fi
}
# The order that failed on PR #147: the toolchain set up by the build step, after init.
expect_failure setup-after-init '
import sys
s = open(sys.argv[1]).read()
setup = "      - name: Set up the pinned Go toolchain\n        run: ./scripts/go-toolchain.sh --github\n\n"
assert setup in s, "the setup step changed; update this test"
s = s.replace(setup, "")
s = s.replace("        working-directory: tunnel\n        run: go build ./...",
              "        run: |\n          ./scripts/go-toolchain.sh --github\n          cd tunnel && go build ./...")
open(sys.argv[2], "w").write(s)'
expect_failure eval-after-init '
import sys
s = open(sys.argv[1]).read()
s = s.replace("        run: go build ./...", "        run: eval \"$(./scripts/go-toolchain.sh)\" && go build ./...")
open(sys.argv[2], "w").write(s)'
expect_failure whole-checkout '
import sys
s = open(sys.argv[1]).read()
s = s.replace("          source-root: tunnel\n", "")
open(sys.argv[2], "w").write(s)'
# The release job: no APK per architecture, no check, and the check too late or too early.
VERIFY_STEP='re.search(r"\n      - name: Verify release APKs and bundle\n.*?(?=\n      - name: )", s, re.S).group(0)'
expect_failure --release no-abi-splits '
import sys
s = open(sys.argv[1]).read()
s = s.replace(" -Pomniterm.abiSplits=true", "")
open(sys.argv[2], "w").write(s)'
expect_failure --release signing-job-publishes-scan '
import sys
s = open(sys.argv[1]).read()
open(sys.argv[2], "w").write(s.replace("-Domniterm.publishScan=false", "-Domniterm.publishScan=true"))'
expect_failure --release any-signing-key '
import sys
s = open(sys.argv[1]).read()
open(sys.argv[2], "w").write(s.replace("ARGS+=(--release-key)", ":"))'
expect_failure --debug debug-publishes-scan '
import sys
s = open(sys.argv[1]).read()
open(sys.argv[2], "w").write(s.replace("-Domniterm.publishScan=false", "-Domniterm.publishScan=true"))'
expect_failure --debug any-debug-key '
import sys
s = open(sys.argv[1]).read()
open(sys.argv[2], "w").write(s.replace("$DEBUG_CERTIFICATE\\$", ""))'
expect_failure --release no-verify "
import re, sys
s = open(sys.argv[1]).read()
s = s.replace($VERIFY_STEP, '')
open(sys.argv[2], 'w').write(s)"
expect_failure --release verify-after-checksums "
import re, sys
s = open(sys.argv[1]).read()
step = $VERIFY_STEP
s = s.replace(step, '').replace('\n      - name: Upload workflow artifacts\n', step + '\n\n      - name: Upload workflow artifacts\n')
open(sys.argv[2], 'w').write(s)"
expect_failure --release verify-before-collect "
import re, sys
s = open(sys.argv[1]).read()
step = $VERIFY_STEP
s = s.replace(step, '').replace('\n      - name: Collect GitHub Release outputs (APK)\n', step + '\n\n      - name: Collect GitHub Release outputs (APK)\n')
open(sys.argv[2], 'w').write(s)"
# The vulnerability scans: dropped, run before the toolchain, skipped on pull requests, or the
# release graphs left unchecked.
DROP_STEP='import re, sys
s = open(sys.argv[1]).read()
broken = re.sub(r"\n      - name: " + re.escape(STEP) + r"\n.*?(?=\n\n|\Z)", "", s, flags=re.S)
open(sys.argv[2], "w").write(broken)'
expect_failure --review no-govulncheck "STEP = 'Scan the Go tunnel library with govulncheck'
$DROP_STEP"
expect_failure --review no-go-advisories "STEP = \"Check Go modules and Actions against GitHub's advisories\"
$DROP_STEP"
expect_failure --review scan-before-toolchain '
import sys
s = open(sys.argv[1]).read()
setup = "      - name: Set up the pinned Go toolchain\n        run: ./scripts/go-toolchain.sh --github\n\n"
assert setup in s, "the setup step changed; update this test"
open(sys.argv[2], "w").write(s.replace(setup, "") + "\n" + setup.rstrip() + "\n")'
expect_failure --review advisories-skipped-on-prs "
import sys
s = open(sys.argv[1]).read()
step = \"      - name: Check Go modules and Actions against GitHub's advisories\n\"
assert step in s, 'the advisory step changed; update this test'
open(sys.argv[2], 'w').write(s.replace(step, step + \"        if: github.event_name != 'pull_request'\n\"))"
expect_failure --pr-check release-graphs-unchecked "STEP = \"Check release dependencies against GitHub's advisories\"
$DROP_STEP"
# Main's SPDX release graphs: checked on no-build pull requests because PR Check skips its SBOM job
# there, but never on build-affecting pull requests, whose own graphs PR Check checks.
expect_failure --review main-graph-not-checked '
import sys
s = open(sys.argv[1]).read()
broken = s.replace("        if: github.event_name != '\''pull_request'\'' || steps.build-changes.outputs.code == '\''false'\''\n", "")
assert broken != s, "the main-graph condition changed; update this test"
open(sys.argv[2], "w").write(broken)'
expect_failure --review main-graph-on-code-prs '
import sys
s = open(sys.argv[1]).read()
old = "github.event_name != '\''pull_request'\'' || steps.build-changes.outputs.code == '\''false'\''"
assert old in s, "the main-graph condition changed; update this test"
open(sys.argv[2], "w").write(s.replace(old, "github.event_name != '\''pull_request'\''"))'
expect_failure --review no-build-detector-missing "STEP = 'Detect whether this pull request changes the build'
$DROP_STEP"
# The release workflow's scans: missing, not waited for, after an upload, skipped by a trigger, in a
# job holding an environment, or without the release graphs.
SCAN_JOB='re.search(r"\n  vulnerability-scan:\n.*?(?=\n  release:\n)", s, re.S).group(0)'
expect_failure --release-scan scan-missing "
import re, sys
s = open(sys.argv[1]).read()
s = s.replace($SCAN_JOB, '').replace('    needs: [changes, vulnerability-scan]\n', '    needs: changes\n')
open(sys.argv[2], 'w').write(s)"
expect_failure --release-scan publish-without-scan "
import sys
s = open(sys.argv[1]).read()
assert '    needs: [changes, vulnerability-scan]\n' in s, 'the needs line changed; update this test'
open(sys.argv[2], 'w').write(s.replace('    needs: [changes, vulnerability-scan]\n', '    needs: changes\n'))"
expect_failure --release-scan scan-after-upload "
import re, sys
s = open(sys.argv[1]).read()
job = $SCAN_JOB
scan = job[job.index('\n      - name: Scan the Go tunnel library'):]
s = s.replace(job, '').replace('    needs: [changes, vulnerability-scan]\n', '    needs: changes\n')
anchor = '          if-no-files-found: error\n'
assert s.count(anchor) == 1, 'the upload step changed; update this test'
open(sys.argv[2], 'w').write(s.replace(anchor, anchor + scan.rstrip('\n') + '\n'))"
expect_failure --release-scan tag-push-skips-scan "
import re, sys
s = open(sys.argv[1]).read()
job = $SCAN_JOB
open(sys.argv[2], 'w').write(s.replace(job, job.replace(\" != 'false'\n\", \" != 'false' && github.event_name != 'push'\n\")))"
# Skipping an unchanged app: only for main's automatic prerelease, and only on a clear "false".
expect_failure --release-scan tag-push-may-be-skipped "
import sys
s = open(sys.argv[1]).read()
step = \"        id: compare\n        if: github.event_name == 'workflow_run'\n\"
assert s.count(step) == 1, 'the compare step changed; update this test'
open(sys.argv[2], 'w').write(s.replace(step, '        id: compare\n'))"
expect_failure --release-scan doubt-skips-release "
import sys
s = open(sys.argv[1]).read()
open(sys.argv[2], 'w').write(s.replace(\"needs.changes.outputs.app != 'false'\", \"needs.changes.outputs.app == 'true'\"))"
expect_failure --release-scan trigger-never-publishes "
import sys
s = open(sys.argv[1]).read()
line = \"      github.event_name == 'push' ||\n\"
assert s.count(line) == 1, 'the trigger condition changed; update this test'
open(sys.argv[2], 'w').write(s.replace(line, ''))"
expect_failure --release-scan dry-run-skips-govulncheck "
import sys
s = open(sys.argv[1]).read()
step = '      - name: Scan the Go tunnel library with govulncheck\n'
assert s.count(step) == 1, 'the govulncheck step changed; update this test'
open(sys.argv[2], 'w').write(s.replace(step, step + '        if: env.PUBLISH_EXTERNAL == \'true\'\n'))"
expect_failure --release-scan scan-with-environment "
import re, sys
s = open(sys.argv[1]).read()
job = $SCAN_JOB
open(sys.argv[2], 'w').write(s.replace(job, job.replace('    runs-on: ubuntu-latest\n', '    environment: production\n    runs-on: ubuntu-latest\n', 1)))"
expect_failure --release-scan no-release-graphs "
import re, sys
s = open(sys.argv[1]).read()
job = $SCAN_JOB
broken = job.replace('          --cyclonedx build/reports/cyclonedx/playStoreReleaseRuntimeClasspath.bom.json\n', '')
open(sys.argv[2], 'w').write(s.replace(job, broken))"

# The one-processor repeats: gone, on every processor, waiting for Build & Test, skippable, or
# duplicated back into Build & Test.
REPEAT_EDIT='import sys
s = open(sys.argv[1]).read()
assert OLD in s, "the repeat job changed; update this test: " + OLD
open(sys.argv[2], "w").write(s.replace(OLD, NEW, 1))'
expect_failure --repeats repeats-dropped "OLD = '      - name: Repeat changed unit tests on one processor\n'
NEW = '      - name: Repeat changed unit tests\n'
$REPEAT_EDIT"
expect_failure --repeats repeats-every-processor "OLD = ' --runs 5 --cpus 1 --part '
NEW = ' --runs 5 --part '
$REPEAT_EDIT"
expect_failure --repeats repeats-after-build "OLD = '    name: Repeat changed tests on one processor \${{ matrix.part }}\n    needs: changes\n'
NEW = '    name: Repeat changed tests on one processor \${{ matrix.part }}\n    needs: [changes, build-and-test]\n'
$REPEAT_EDIT"
expect_failure --repeats repeats-part-missing "OLD = 'part: [1/3, 2/3, 3/3]'
NEW = 'part: [1/3, 2/3]'
$REPEAT_EDIT"
expect_failure --repeats repeats-list-everything-but-run-nothing "OLD = '--part \"\$PART\" --list'
NEW = '--list'
$REPEAT_EDIT"
expect_failure --repeats repeats-skippable "OLD = '      - name: Repeat changed unit tests on one processor\n        if: steps.classes.outputs.any == \'true\'\n'
NEW = '      - name: Repeat changed unit tests on one processor\n        if: github.event.pull_request.draft == false\n'
$REPEAT_EDIT"
expect_failure --repeats repeats-back-in-build-and-test "OLD = '      - name: Require every part to have passed\n'
NEW = '      - name: Require every part to have passed\n        run: ./scripts/repeat-changed-tests.sh --runs 5\n'
$REPEAT_EDIT"

# The triggers: pull_request_target back (GitHub refuses to start it), the fixup open to anyone's
# pull request, or checking out the pull request's own code.
TRIGGER_EDIT='import sys
s = open(sys.argv[1]).read()
assert OLD in s, "the fixup workflow changed; update this test: " + OLD
open(sys.argv[2], "w").write(s.replace(OLD, NEW, 1))'
expect_failure --triggers pull-request-target "OLD = 'on:\n  pull_request:\n'
NEW = 'on:\n  pull_request_target:\n'
$TRIGGER_EDIT"
expect_failure --triggers extra-pull-request-target "OLD = 'on:\n  pull_request:\n'
NEW = 'on:\n  pull_request_target:\n    types: [labeled]\n  pull_request:\n'
$TRIGGER_EDIT"
expect_failure --triggers any-actor "OLD = \"github.actor == 'dependabot[bot]' &&\n      \"
NEW = ''
$TRIGGER_EDIT"
expect_failure --triggers or-condition "OLD = \"github.actor == 'dependabot[bot]' &&\"
NEW = \"github.actor == 'dependabot[bot]' ||\"
$TRIGGER_EDIT"
expect_failure --triggers checkout-pr-head "OLD = '          ref: main\n'
NEW = '          ref: \${{ github.event.pull_request.head.sha }}\n'
$TRIGGER_EDIT"
expect_failure --triggers fetch-pr-head "OLD = '          set -euo pipefail\n          gh api'
NEW = '          set -euo pipefail\n          git fetch origin \"\$HEAD_SHA\" && git checkout FETCH_HEAD -- gradle\n          gh api'
$TRIGGER_EDIT"
# Writing again (a write permission or a pull request), or uploading checksums nobody checked.
expect_failure --triggers write-permission "OLD = 'permissions:\n  contents: read\n'
NEW = 'permissions:\n  contents: read\n  pull-requests: write\n'
$TRIGGER_EDIT"
expect_failure --triggers opens-a-pull-request "OLD = '          retention-days: 7\n'
NEW = '          retention-days: 7\n\n      - name: Open a pull request\n        run: gh pr create --fill\n'
$TRIGGER_EDIT"
expect_failure --triggers checksums-unchecked "OLD = 'scripts/verify-new-checksums.py --additions-only'
NEW = 'scripts/verify-new-checksums.py --offline'
$TRIGGER_EDIT"

# Screenshot tests that verify nothing: the flag dropped from the repeat step or from the
# local gate.
expect_failure --screens repeats-record-nothing "
import sys
s = open(sys.argv[1]).read()
tail = ' -Dorg.gradle.jvmargs=-Xmx4g -Proborazzi.test.verify=true\n'
assert s.count(tail) == 1, 'the repeat step changed; update this test'
open(sys.argv[2], 'w').write(s.replace(tail, ' -Dorg.gradle.jvmargs=-Xmx4g\n'))"
expect_failure --screens-gate gate-records-nothing "
import sys
s = open(sys.argv[1]).read()
line = '  -Proborazzi.test.verify=true\n'
assert s.count(line) == 1, 'GRADLE_ARGS changed; update this test'
open(sys.argv[2], 'w').write(s.replace(line, ''))"

# The offline fallback around a test task again (U7-1): a failing test could be
# rerun with --offline and come back green.
expect_failure --offline-fallback test-task-wrapped-offline "
import sys
s = open(sys.argv[1]).read()
old = './scripts/ci-gradle-gate.sh test \$GATE_TASKS'
assert s.count(old) == 1, 'the unit test step changed; update this test'
open(sys.argv[2], 'w').write(s.replace(old, './scripts/gradle-with-offline-fallback.sh :app:testOpenSourceDebugUnitTest'))"

# The parallel gate: a part missing, a part run twice, the lint gone, the gate not required by
# Build & Test, a part's failure ignored, or main publishing without it.
GATE_EDIT='import sys
s = open(sys.argv[1]).read()
assert OLD in s, "the gate changed; update this test: " + OLD
open(sys.argv[2], "w").write(s.replace(OLD, NEW, 1))'
expect_failure --test-gate shard-missing "OLD = '          - name: PlayStore tests 2/3\n            tasks: :app:testPlayStoreDebugUnitTest -Pomniterm.testShard=2/3\n'
NEW = ''
$GATE_EDIT"
expect_failure --test-gate shard-twice "OLD = 'testShard=3/3'
NEW = 'testShard=2/3'
$GATE_EDIT"
expect_failure --test-gate lint-missing "OLD = ':app:lintPlayStoreDebug'
NEW = ':app:assemblePlayStoreDebug'
$GATE_EDIT"
expect_failure --test-gate failures-ignored "OLD = '    timeout-minutes: 45\n'
NEW = '    timeout-minutes: 45\n    continue-on-error: true\n'
$GATE_EDIT"
expect_failure --gate-pr tests-not-required "OLD = '          [ \"\$TESTS\" = success ] || exit 1\n'
NEW = ''
$GATE_EDIT"
expect_failure --gate-pr tooling-failure-ignored "OLD = 'exit 1; fi'
NEW = 'fi'
$GATE_EDIT"
expect_failure --gate-pr tooling-stops-at-first-failure "OLD = '          check ./scripts/test-secret-scan.sh'
NEW = '          ./scripts/test-secret-scan.sh'
$GATE_EDIT"
expect_failure --gate-pr tests-skipped-whole "OLD = '    uses: ./.github/workflows/test-gate.yml\n'
NEW = '    if: needs.changes.outputs.code == \'true\'\n    uses: ./.github/workflows/test-gate.yml\n'
$GATE_EDIT"
expect_failure --test-gate parts-left-out "OLD = 'RUNS: \${{ !contains(fromJSON(inputs.passed)'
NEW = 'RUNS: \${{ contains(fromJSON(inputs.passed)'
$GATE_EDIT"
expect_failure --test-gate narrow-run-unsaid "OLD = '          GATE_ONLY: \${{ fromJSON(inputs.only)'
NEW = '          GATE_FEW: \${{ fromJSON(inputs.only)'
$GATE_EDIT"
expect_failure --gate-main main-leaves-tests-out "OLD = '    uses: ./.github/workflows/test-gate.yml\n'
NEW = '    uses: ./.github/workflows/test-gate.yml\n    with:\n      passed: \'[\"Tests / PlayStore lint\"]\'\n'
$GATE_EDIT"
expect_failure --gate-pr build-and-test-can-be-skipped "OLD = '    needs: [changes, tooling, tests]\n    if: always()\n'
NEW = '    needs: [changes, tooling, tests]\n'
$GATE_EDIT"
expect_failure --gate-main lookup-failure-counts-as-tested "OLD = \"needs.tested.outputs.reuse != 'true'\"
NEW = \"needs.tested.outputs.reuse == 'false'\"
$GATE_EDIT"
expect_failure --gate-main lookup-always-true "OLD = './scripts/pr-already-tested.sh \"\$GITHUB_SHA\"'
NEW = 'echo reuse=true'
$GATE_EDIT"
expect_failure --test-gate release-lint-missing "OLD = ':app:lintVitalPlayStoreRelease'
NEW = ''
$GATE_EDIT"
expect_failure --gate-release signed-build-reuses-tunnel "OLD = '          install-sdk-packages: \"true\"\n'
NEW = '          install-sdk-packages: \"true\"\n          reuse-tunnel: \"true\"\n'
$GATE_EDIT"
expect_failure --gate-main main-without-tests "OLD = '    uses: ./.github/workflows/test-gate.yml\n'
NEW = '    uses: ./.github/workflows/none.yml\n'
$GATE_EDIT"

# The Rekor retry gated on failure() again (U7-2), and a first attempt with no id
# for its outcome to be read from.
expect_failure --release-attest attest-retry-on-failure "
import sys
s = open(sys.argv[1]).read()
old = \"steps.attest-provenance.outcome == 'failure'\"
assert s.count(old) >= 1, 'the attestation gating changed; update this test'
open(sys.argv[2], 'w').write(s.replace(old, 'failure()', 1))"
expect_failure --release-attest attest-first-without-id "
import sys
s = open(sys.argv[1]).read()
old = '        id: attest-provenance\n'
assert s.count(old) == 1, 'the first attestation step changed; update this test'
open(sys.argv[2], 'w').write(s.replace(old, ''))"

# Docs deploy merged back into one job, and the overwrite back on the upload (U7-3).
expect_failure --docs deploy-without-build-need "
import sys
s = open(sys.argv[1]).read()
old = '    needs: build\n'
assert s.count(old) == 1, 'the deploy job changed; update this test'
open(sys.argv[2], 'w').write(s.replace(old, ''))"
expect_failure --docs docs-overwrite-back "
import sys
s = open(sys.argv[1]).read()
old = '          if-no-files-found: error\n'
assert s.count(old) == 1, 'the upload step changed; update this test'
open(sys.argv[2], 'w').write(s.replace(old, old + '          overwrite: true\n'))"

expect_failure --docs configure-pages-in-build "
import re, sys
s = open(sys.argv[1]).read()
step = re.search(r'      - name: Configure Pages\n(?:        .*\n)+', s).group(0)
s = s.replace(step, '')
anchor = '      - name: Archive docs artifact\n'
assert s.count(anchor) == 1, 'the build job changed; update this test'
open(sys.argv[2], 'w').write(s.replace(anchor, step + '\n' + anchor))"

# CodeQL's migration matrix without the connected-results check (U7-11).
expect_failure --migration-results migration-results-dropped "
import sys
s = open(sys.argv[1]).read()
old = './scripts/check-connected-test-results.sh'
assert s.count(old) == 1, 'the migration step changed; update this test'
open(sys.argv[2], 'w').write(s.replace(old, 'true'))"

# The iOS device slice and the darwin Go tests dropped again (IOS-5, IOS-7): the compile or the
# framework link for iosArm64, the device SDK, signing back on, or the Go tests not on darwin.
expect_failure --ios iosarm64-compile-dropped "
import sys
s = open(sys.argv[1]).read()
old = ':shared:compileKotlinIosArm64'
assert s.count(old) == 1, 'the iOS compile step changed; update this test'
open(sys.argv[2], 'w').write(s.replace(old, ':shared:compileKotlinIosSimulatorArm64'))"
expect_failure --ios ios-framework-link-dropped "
import sys
s = open(sys.argv[1]).read()
old = ':shared:linkDebugFrameworkIosArm64'
assert s.count(old) == 1, 'the iOS compile step changed; update this test'
open(sys.argv[2], 'w').write(s.replace(old, ':shared:linkDebugFrameworkIosSimulatorArm64'))"
expect_failure --ios ios-device-build-is-simulator "
import sys
s = open(sys.argv[1]).read()
old = '-sdk iphoneos'
assert s.count(old) == 1, 'the iOS device build step changed; update this test'
open(sys.argv[2], 'w').write(s.replace(old, '-sdk iphonesimulator'))"
expect_failure --ios ios-device-build-signed "
import sys
s = open(sys.argv[1]).read()
old = 'CODE_SIGNING_ALLOWED=NO \\\\\n            build\n'
assert s.count(old) == 1, 'the iOS device build step changed; update this test'
open(sys.argv[2], 'w').write(s.replace(old, 'build\n'))"
expect_failure --ios darwin-go-tests-dropped "
import sys
s = open(sys.argv[1]).read()
old = 'run: ./scripts/test-tunnel.sh'
assert s.count(old) == 1, 'the darwin Go test step changed; update this test'
open(sys.argv[2], 'w').write(s.replace(old, 'run: true'))"
expect_failure --ios darwin-go-tests-not-darwin "
import sys
s = open(sys.argv[1]).read()
old = 'GOOS: darwin'
assert s.count(old) == 1, 'the darwin Go test step changed; update this test'
open(sys.argv[2], 'w').write(s.replace(old, 'GOOS: linux'))"

echo "test-workflow-guards: workflow wiring checks passed"
