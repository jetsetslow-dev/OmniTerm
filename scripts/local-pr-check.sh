#!/usr/bin/env bash
set -euo pipefail

ROOT="$(cd "$(dirname "$0")/.." && pwd)"
cd "$ROOT"

# GitHub's runners use the C.UTF-8 locale. A desktop locale such as en_US.UTF-8 sorts and compares
# text differently, which once let a check pass here and fail in CI, so the gate runs in CI's.
export LC_ALL=C.UTF-8

MODE="${1:---full}"
case "$MODE" in
  --quick|--full) ;;
  *)
    echo "Usage: $0 [--quick|--full]" >&2
    exit 2
    ;;
esac

OS_NAME="$(uname -s)"
ARCH_NAME="$(uname -m)"
LINUX_ARM64=false
if [[ "$OS_NAME" == "Linux" && ( "$ARCH_NAME" == "aarch64" || "$ARCH_NAME" == "arm64" ) ]]; then
  LINUX_ARM64=true
fi

CREATED_DEBUG_KEYSTORE=false
GENERATED_THROWAWAY_KEYSTORE=false
cleanup() {
  # Only a throwaway generated key is removed. A keystore restored from the repo's committed
  # debug.keystore.base64 is kept so repeat runs — and the test device — keep the same signature.
  # (debug.keystore is gitignored, so keeping it never risks committing a credential.)
  if [[ "$CREATED_DEBUG_KEYSTORE" == "true" && "$GENERATED_THROWAWAY_KEYSTORE" == "true" ]]; then
    rm -f "$ROOT/debug.keystore"
  fi
}
trap cleanup EXIT

if [[ ! -f "$ROOT/debug.keystore" ]]; then
  umask 077
  if [[ -f "$ROOT/debug.keystore.base64" ]]; then
    # Prefer the repo's stable debug key. Generating a throwaway key instead gives every run a
    # DIFFERENT signature, so an APK already installed on a test device can no longer be updated
    # (INSTALL_FAILED_UPDATE_INCOMPATIBLE) and has to be uninstalled — losing its data — every time.
    #
    # This intentionally DIFFERS from android-pr-check.yml, which always generates an ephemeral key:
    # CI runs untrusted PR code and must not expose a stable signing key, and its verification APKs
    # never need signing continuity. Locally the opposite is true — the same trusted developer keeps
    # re-installing onto one test device, so continuity is the whole point.
    base64 -d "$ROOT/debug.keystore.base64" > "$ROOT/debug.keystore"
  else
    keytool -genkeypair -keystore "$ROOT/debug.keystore" -storepass android -keypass android \
      -alias androiddebugkey -dname CN=Android-Debug -keyalg RSA -keysize 2048 -validity 1 \
      >/dev/null 2>&1
    GENERATED_THROWAWAY_KEYSTORE=true
  fi
  CREATED_DEBUG_KEYSTORE=true
fi

echo "Preflight host: $OS_NAME/$ARCH_NAME"
if [[ "$MODE" == "--full" ]]; then
  # First, what Dependabot's weekly run would open a pull request for: newer Gradle dependencies,
  # plugins, wrapper, pinned Actions and Go modules, under .github/dependabot.yml's holds. Taken
  # here, they ship in this change instead of arriving as automated PRs. It reads only the build
  # files and the module lists, nothing a build makes, so it runs before everything else: a release
  # that came out since the last run fails the gate in seconds. At the end it failed the release
  # unit's fourth run after 50 minutes (Roborazzi 1.80.0, 2026-11-30).
  python3 ./scripts/check-dependency-updates.py
fi
git diff --check
./scripts/test-secret-scan.sh
./scripts/secret-scan.sh
# A third-party action outside the repository's Actions allowlist makes GitHub refuse to start the
# workflow: no check run exists, every visible check stays green and a required check never reports.
# Local-only by necessity — CI's token cannot read that setting — so it warns when it cannot ask.
python3 ./scripts/check-actions-allowlist.py
# A copy-pasted block is extracted into shared code instead of kept twice. The baseline lists the
# known copies, so only a new one fails; CI runs the same check.
./scripts/test-check-duplicates.sh
./scripts/test-repeat-changed-tests.sh
python3 -B ./scripts/test-check-dependency-updates.py
python3 -I -B ./scripts/test-check-licenses.py
# The vulnerability checks' rules: unrated advisories fail, low ones warn, govulncheck fails only on
# code the library can call, and the exceptions file's rules (each shown failing).
python3 -I -B ./scripts/test-vulnerability-checks.py
python3 -I -B ./scripts/test-check-dependency-advisories.py
python3 -I -B ./scripts/test-check-go-vulnerabilities.py
# Scorecard's Dockerfile rule: base images pinned by digest, one digest per image. Scorecard only
# annotates the pull request, so an unpinned image was seen after the push.
python3 -I -B ./scripts/test-check-pinned-images.py
python3 -I -B ./scripts/check-pinned-images.py
# Workflow wiring that only shows on GitHub, such as the CodeQL Go job's step order.
./scripts/test-workflow-guards.sh
python3 ./scripts/check-duplicates.py --baseline scripts/duplicate-code-baseline.json \
  app/src/main/java app/src/playStore/java app/src/openSource/java benchmark/src
./scripts/test-release-version.sh
./scripts/test-ci-gradle-gate.sh
# The Go tunnel library: gofmt, vet and its handshake tests (CI's PR Check runs the same), and
# the network retry its build uses.
./scripts/test-retry-network.sh
./scripts/test-tunnel.sh
# The Cloudflare Access test seam ships in no library or app (scripts/check-tunnel-seam.py).
python3 -I -B ./scripts/test-check-tunnel-seam.py
# The check the release workflow runs on its APKs and bundle, refusing a release with one file wrong.
python3 -I -B ./scripts/test-verify-release-apks.py
# Dependency review's licence policy on the Go modules, from the same allow-licenses list: the
# library's and the tools module's (govulncheck), which Dependency review sees too.
(eval "$(./scripts/go-toolchain.sh)" && python3 -I ./scripts/check-licenses.py &&
  python3 -I ./scripts/check-licenses.py --module tunnel/tools)

GRADLE_ARGS=(
  --no-daemon
  --no-configuration-cache
  -Pomniterm.lowResourceBuild=false
)

if [[ "$LINUX_ARM64" == "true" ]]; then
  # Stay inside a Raspberry Pi-class host's memory budget. build.gradle.kts automatically excludes
  # only the Robolectric classes whose native runtime is unavailable on Linux ARM64.
  GRADLE_ARGS+=(--max-workers=2 "-Dorg.gradle.jvmargs=-Xmx2g -Dfile.encoding=UTF-8")
  echo "Robolectric native-runtime classes: unsupported on Linux ARM64; deferred to x86_64 CI"
else
  # Match the hosted PR/release test gate (scripts/ci-gradle-gate.sh): 4 workers and 4 GiB, the
  # shape of a public-repo standard runner (4 vCPU / 16 GiB). The 2 GiB default has previously made
  # coroutine-heavy Robolectric tests miss their wall-clock budgets under GC pressure.
  GRADLE_ARGS+=(--max-workers=4 "-Dorg.gradle.jvmargs=-Xmx4g -Dfile.encoding=UTF-8")
fi

./gradlew \
  testOpenSourceDebugUnitTest testPlayStoreDebugUnitTest \
  lintOpenSourceDebug lintPlayStoreDebug \
  "${GRADLE_ARGS[@]}"
# As PR Check does: the test classes this branch adds or changes, committed or not, five more
# times, so one that passes only some of the time fails here rather than on main. On one processor:
# a test racing a thread it starts can win every time on a desktop and lose on a CI runner. PR #147's
# tunnel test failed 3 of 13 runs on one processor here, and none of 5 on two.
./scripts/repeat-changed-tests.sh --base "${OMNITERM_BASE_REF:-origin/main}" --worktree --runs 5 --cpus 1 -- \
  "${GRADLE_ARGS[@]}"

if [[ "$MODE" == "--full" ]]; then
  if [[ "$LINUX_ARM64" == "true" ]]; then
    OMNITERM_DEPENDENCY_JVMARGS="-Xmx2g -Dfile.encoding=UTF-8" \
      ./scripts/refresh-verification-metadata.sh --verify
  else
    ./scripts/refresh-verification-metadata.sh --verify
  fi
  # The CI vulnerability scans, before the push: GitHub's advisory database on the release graphs
  # just resolved, the Go modules and the packages the tunnel library compiles in, and the pinned
  # actions (Dependency review's job and PR Check's SBOM job run the same); then govulncheck on the
  # tunnel library (Dependency review's job). Moderate and above fail, and so do unrated advisories,
  # as GO-2026-6865 was in the Go database; low ones warn. Only an entry in
  # .github/vulnerability-exceptions.toml, under its rules, lets a finding pass.
  (eval "$(./scripts/go-toolchain.sh)" &&
    python3 -I ./scripts/check-dependency-advisories.py \
      --cyclonedx build/reports/cyclonedx/playStoreReleaseRuntimeClasspath.bom.json \
      --cyclonedx build/reports/cyclonedx/openSourceReleaseRuntimeClasspath.bom.json \
      --go-mod tunnel/go.mod \
      --go-package tunnel \
      --actions .github &&
    python3 -I ./scripts/check-go-vulnerabilities.py)
  # The update check runs first, at the top: it needs no build. These two stay here, after the
  # release graphs are resolved, because the advisory check reads those graphs.
fi

if command -v adb >/dev/null 2>&1 &&
  adb devices | awk 'NR > 1 && $2 == "device" { found=1 } END { exit !found }'; then
  # Run the WHOLE instrumentation package, not just `...data`. Filtering to the data layer meant no
  # UI instrumentation test ever ran here, so a screen could crash on first open with the preflight
  # still green -- exactly how an ICU-only regex defect in ComposeBuilder reached a release. The
  # lab-dependent `E2e*` suites self-skip through `assumeTrue` when their instrumentation arguments
  # are absent, so this stays runnable on a bare emulator; see AGENTS.md for running them for real.
  ./gradlew connectedOpenSourceDebugAndroidTest "${GRADLE_ARGS[@]}"
else
  echo "Device matrix (Room migrations + UI instrumentation): no Android device/emulator available; deferred to PR CI"
fi
if [[ "$MODE" == "--full" ]]; then
  # The release build only main's release workflow made before: R8 on both flavors, the Play bundle
  # and one open-source APK per architecture plus the universal one, collected and checked as the
  # workflow does before it uploads. Signed with the debug key and the workflow's dry-run AdMob
  # placeholders; a local build is version 0.0.0-dev, code 1.
  KEYSTORE_PATH="$ROOT/debug.keystore" STORE_PASSWORD=android KEY_ALIAS=androiddebugkey KEY_PASSWORD=android \
    ADMOB_APP_ID="ca-app-pub-0000000000000000~0000000000" ADMOB_BANNER_UNIT_ID="ca-app-pub-0000000000000000/0000000000" \
    VERSION_NAME=0.0.0-dev VERSION_CODE=1 \
    ./gradlew :app:bundlePlayStoreRelease :app:assembleOpenSourceRelease -Pomniterm.abiSplits=true "${GRADLE_ARGS[@]}"
  RELEASE_APKS="$(mktemp -d)"
  ./scripts/collect-release-apks.sh v0.0.0-dev "$RELEASE_APKS"
  python3 -I ./scripts/verify-release-apks.py --label v0.0.0-dev --version-code 1 --apks "$RELEASE_APKS" \
    --bundle app/build/outputs/bundle/playStoreRelease/app-playStore-release.aab
  rm -rf "$RELEASE_APKS"
fi
# The tunnel library and every app built above: none holds the Access fixture's seam.
python3 -I -B ./scripts/check-tunnel-seam.py --built

if [[ "$MODE" == "--full" ]]; then
  # Last, because it cleans the build to compile everything under the extractor.
  ./scripts/local-codeql.sh
fi

echo "Local PR preflight passed ($MODE)."
