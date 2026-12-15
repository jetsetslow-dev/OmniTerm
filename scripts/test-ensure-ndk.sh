#!/usr/bin/env bash
# Checks scripts/ensure-ndk.sh against fake NDK installs: the completeness check accepts a good
# NDK and rejects a missing, truncated or wrong-revision one, and the installer deletes a partial
# NDK and installs it once more (never more) before failing.
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
# shellcheck source=ensure-ndk.sh
source "$ROOT/scripts/ensure-ndk.sh"

VERSION="28.2.13676358"
work="$(mktemp -d)"
trap 'rm -rf "$work"' EXIT

failed=0
check() {
  local name="$1" want="$2" got="$3"
  if [[ "$got" == "$want" ]]; then
    echo "ok   $name"
  else
    echo "FAIL $name: expected $want, got $got" >&2
    failed=1
  fi
}

make_good() {
  mkdir -p "$1/toolchains/llvm/prebuilt/linux-x86_64/bin"
  printf 'Pkg.Desc = Android NDK\nPkg.Revision = %s\n' "$VERSION" >"$1/source.properties"
  printf '#!/bin/sh\n' >"$1/ndk-build"
  chmod +x "$1/ndk-build"
}

make_broken() {
  mkdir -p "$1"
  printf 'Pkg.Desc = Android NDK\nPkg.Revision = %s\n' "$VERSION" >"$1/source.properties"
}

# The completeness check alone: one broken variant per check it makes.
candidates="$work/candidates"
mkdir -p "$candidates"

make_good "$candidates/good"
if ndk_install_complete "$candidates/good" "$VERSION"; then got=pass; else got=fail; fi
check "a complete NDK verifies" pass "$got"

if ndk_install_complete "$candidates/missing" "$VERSION"; then got=pass; else got=fail; fi
check "a missing NDK does not verify" fail "$got"

make_good "$candidates/wrong-revision"
printf 'Pkg.Desc = Android NDK\nPkg.Revision = 28.2.13676357\n' >"$candidates/wrong-revision/source.properties"
if ndk_install_complete "$candidates/wrong-revision" "$VERSION"; then got=pass; else got=fail; fi
check "a wrong Pkg.Revision does not verify" fail "$got"

make_broken "$candidates/truncated"
if ndk_install_complete "$candidates/truncated" "$VERSION"; then got=pass; else got=fail; fi
check "an NDK without toolchains/llvm does not verify" fail "$got"

make_good "$candidates/no-ndk-build"
rm "$candidates/no-ndk-build/ndk-build"
if ndk_install_complete "$candidates/no-ndk-build" "$VERSION"; then got=pass; else got=fail; fi
check "an NDK without an executable ndk-build does not verify" fail "$got"

# A fake sdkmanager: counts its calls and creates the NDK its mode names for that call. The
# broken edit is a truncated extraction (source.properties only); the good edit is make_good.
export FAKE_CALLS="$work/calls" FAKE_VERSION="$VERSION"
cat >"$work/sdkmanager" <<'EOF'
#!/usr/bin/env bash
n=$(( $(cat "$FAKE_CALLS" 2>/dev/null || echo 0) + 1 ))
echo "$n" >"$FAKE_CALLS"
create_broken() {
  mkdir -p "$FAKE_NDK_DIR"
  printf 'Pkg.Revision = %s\n' "$FAKE_VERSION" >"$FAKE_NDK_DIR/source.properties"
}
create_good() {
  mkdir -p "$FAKE_NDK_DIR/toolchains/llvm/prebuilt/linux-x86_64/bin"
  printf 'Pkg.Desc = Android NDK\nPkg.Revision = %s\n' "$FAKE_VERSION" >"$FAKE_NDK_DIR/source.properties"
  printf '#!/bin/sh\n' >"$FAKE_NDK_DIR/ndk-build"
  chmod +x "$FAKE_NDK_DIR/ndk-build"
}
case "$FAKE_MODE:$n" in
  good:*) create_good ;;
  broken-then-good:1) create_broken ;;
  broken-then-good:*) create_good ;;
  always-broken:*) create_broken ;;
  fail-then-good:1) create_broken; echo "Error reading Zip content from a SeekableByteChannel" >&2; exit 1 ;;
  fail-then-good:*) create_good ;;
  *) echo "fake sdkmanager: unknown mode $FAKE_MODE" >&2; exit 1 ;;
esac
EOF
chmod +x "$work/sdkmanager"

expect_ensure() {
  local name="$1" want_status="$2" want_calls="$3"
  rm -f "$FAKE_CALLS"
  local status=0
  "$ROOT/scripts/ensure-ndk.sh" "$FAKE_NDK_DIR" "$VERSION" "$work/sdkmanager" \
    >"$work/out" 2>&1 || status=$?
  local got_status=fail
  [[ $status -eq 0 ]] && got_status=pass
  check "$name: exit" "$want_status" "$got_status"
  local calls=0
  [[ -f "$FAKE_CALLS" ]] && calls="$(cat "$FAKE_CALLS")"
  check "$name: installs" "$want_calls" "$calls"
}

export FAKE_NDK_DIR="$work/case-good/ndk" FAKE_MODE=good
mkdir -p "$(dirname "$FAKE_NDK_DIR")"
make_good "$FAKE_NDK_DIR"
expect_ensure "an already-complete NDK is left alone" pass 0

export FAKE_NDK_DIR="$work/case-missing/ndk" FAKE_MODE=good
expect_ensure "a missing NDK is installed once" pass 1

export FAKE_NDK_DIR="$work/case-retry/ndk" FAKE_MODE=broken-then-good
make_broken "$FAKE_NDK_DIR"
expect_ensure "a partial NDK is deleted and reinstalled once" pass 2

export FAKE_NDK_DIR="$work/case-zip-fail/ndk" FAKE_MODE=fail-then-good
expect_ensure "a failed sdkmanager install is tried once more" pass 2

export FAKE_NDK_DIR="$work/case-always-broken/ndk" FAKE_MODE=always-broken
expect_ensure "an NDK that never verifies fails after one reinstall" fail 2
if grep -q "NDK $VERSION" "$work/out"; then got=pass; else got=fail; fi
check "the failure names the NDK version" pass "$got"

exit "$failed"
