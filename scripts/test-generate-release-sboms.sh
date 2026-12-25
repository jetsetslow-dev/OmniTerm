#!/usr/bin/env bash
# Pins scripts/generate-release-sboms.sh: both release graphs are built, and every Gradle
# invocation carries Gradle's own HTTP retry settings with room for a Maven Central 429. The release
# workflow builds the same graphs with its own component names, so its invocations are pinned too.
set -uo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
WORK="$(mktemp -d)"
trap 'rm -rf "$WORK"' EXIT
fail() { echo "test-generate-release-sboms: $*" >&2; exit 1; }

# The script resolves its checkout from its own path, so run a copy in a throwaway tree with the
# real helper scripts and version catalog, and a stub gradlew that records its arguments.
repo="$WORK/repo"
mkdir -p "$repo/scripts" "$repo/gradle"
cp "$ROOT/scripts/generate-release-sboms.sh" "$ROOT/scripts/gradle-with-offline-fallback.sh" \
  "$ROOT/scripts/verify-native-sbom-baselines.py" "$repo/scripts/"
cp "$ROOT/gradle/libs.versions.toml" "$repo/gradle/"

cat >"$repo/gradlew" <<'EOF'
#!/usr/bin/env bash
{ echo '<invocation>'; echo "config=$SBOM_CONFIGURATION"; printf '%s\n' "$@"; echo '</invocation>'; } >>"$STUB_CALLS"
mkdir -p build/reports/cyclonedx
bcprov="$(sed -n 's/^bcprov = "\(.*\)"/\1/p' gradle/libs.versions.toml)"
printf '{"components":[{"group":"org.bouncycastle","name":"bcprov-jdk18on","version":"%s"}]}\n' "$bcprov" \
  >build/reports/cyclonedx/bom.json
EOF
chmod +x "$repo/gradlew"
export OMNITERM_GRADLEW="$repo/gradlew" STUB_CALLS="$WORK/calls"

"$repo/scripts/generate-release-sboms.sh" >"$WORK/out" 2>&1 || fail "the script failed: $(cat "$WORK/out")"

[[ "$(grep -c '^<invocation>$' "$STUB_CALLS")" -eq 2 ]] ||
  fail "expected 2 Gradle invocations, got $(grep -c '^<invocation>$' "$STUB_CALLS")"
for config in playStoreReleaseRuntimeClasspath openSourceReleaseRuntimeClasspath; do
  grep -Fqx "config=$config" "$STUB_CALLS" || fail "no Gradle invocation for $config"
  [[ -s "$repo/build/reports/cyclonedx/$config.bom.json" ]] || fail "no SBOM kept for $config"
done
for arg in \
  -Dorg.gradle.internal.repository.max.tentatives=8 \
  -Dorg.gradle.internal.repository.initial.backoff=2000; do
  [[ "$(grep -cFx -- "$arg" "$STUB_CALLS")" -eq 2 ]] || fail "'$arg' is not on both Gradle invocations"
done

release="$ROOT/.github/workflows/android-release.yml"
retry_line="$(grep -E '^ *HTTP_RETRY_ARGS=' "$ROOT/scripts/generate-release-sboms.sh" | sed 's/^ *//')"
[[ -n "$retry_line" && "$(sed 's/^ *//' "$release" | grep -cFx -- "$retry_line")" -eq 1 ]] ||
  fail "android-release.yml does not set the same HTTP_RETRY_ARGS"
calls="$(grep -E '^[^#]*cyclonedxBom ' "$release")"
[[ "$(grep -c . <<<"$calls")" -eq 2 ]] || fail "expected 2 cyclonedxBom calls in android-release.yml"
[[ "$(grep -cF '"${HTTP_RETRY_ARGS[@]}"' <<<"$calls")" -eq 2 ]] ||
  fail "a cyclonedxBom call in android-release.yml lacks HTTP_RETRY_ARGS"

# The SBOM plugin's own dependencies come from the mirror settings.gradle.kts uses, asked before the
# plugin portal, which would send them to Maven Central.
mirror="$(grep -oE 'https://maven-central\.[^"]+' "$ROOT/settings.gradle.kts" | sort -u)"
[[ "$(grep -c . <<<"$mirror")" -eq 1 ]] || fail "expected one Maven Central mirror in settings.gradle.kts"
repositories="$(grep -oE 'uri\("[^"]+"\)|gradlePluginPortal\(\)|mavenCentral\(\)' "$ROOT/.github/cyclonedx.init.gradle.kts")"
[[ "$repositories" == "uri(\"$mirror\")"$'\n'"gradlePluginPortal()" ]] ||
  fail "cyclonedx.init.gradle.kts must ask the Maven Central mirror, then the plugin portal; it asks: $repositories"

echo "test-generate-release-sboms: retry settings, repositories and both release graphs checked"
