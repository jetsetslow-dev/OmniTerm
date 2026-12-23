#!/usr/bin/env bash
# Builds the CycloneDX SBOMs of the two release runtime classpaths the release workflow ships
# (playStoreReleaseRuntimeClasspath and openSourceReleaseRuntimeClasspath, through
# .github/cyclonedx.init.gradle.kts), checks each against its native-library baseline, and keeps each
# as build/reports/cyclonedx/<configuration>.bom.json for scripts/check-dependency-advisories.py.
# PR Check's SBOM job and the release workflow's vulnerability scan both run it, so the release is
# scanned with the code every pull request proves.
#
# cyclonedxBom only resolves the release graphs; it never signs or packages anything. A throwaway
# keystore, removed on exit, and Google's published sample AdMob IDs configure the release build, so
# no secret is read: real ones stay in android-release.yml's publishing job.
#   scripts/generate-release-sboms.sh [extra Gradle arguments...]
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$ROOT"
work="$(mktemp -d)"
trap 'rm -rf "$work"' EXIT

(umask 077 && keytool -genkeypair -keystore "$work/release-check.keystore" -storepass android -keypass android \
  -alias androidcheckkey -dname CN=Android-SBOM-Check -keyalg RSA -keysize 2048 -validity 1 >/dev/null)
export ADMOB_APP_ID="ca-app-pub-0000000000000000~0000000000"
export ADMOB_BANNER_UNIT_ID="ca-app-pub-0000000000000000/0000000000"
export KEYSTORE_PATH="$work/release-check.keystore" STORE_PASSWORD=android KEY_ALIAS=androidcheckkey KEY_PASSWORD=android

group() { [[ "${GITHUB_ACTIONS:-}" == true ]] && echo "::$1::${2:-}" || true; }
# The default 3 Gradle HTTP attempts with a 1 s backoff give up within seconds on a Maven
# Central 429 and disable the repository; 8 attempts doubling from 2 s outlast that window.
HTTP_RETRY_ARGS=(-Dorg.gradle.internal.repository.max.tentatives=8 -Dorg.gradle.internal.repository.initial.backoff=2000)
for config in playStoreReleaseRuntimeClasspath openSourceReleaseRuntimeClasspath; do
  group group "cyclonedxBom ($config)"
  SBOM_CONFIGURATION="$config" \
    "$ROOT/scripts/gradle-with-offline-fallback.sh" cyclonedxBom --init-script .github/cyclonedx.init.gradle.kts --no-daemon "${HTTP_RETRY_ARGS[@]}" "$@"
  python3 scripts/verify-native-sbom-baselines.py build/reports/cyclonedx/bom.json --configuration "$config"
  # The next graph overwrites bom.json.
  cp build/reports/cyclonedx/bom.json "build/reports/cyclonedx/$config.bom.json"
  group endgroup
done
echo "generate-release-sboms: build/reports/cyclonedx/{playStore,openSource}ReleaseRuntimeClasspath.bom.json"
