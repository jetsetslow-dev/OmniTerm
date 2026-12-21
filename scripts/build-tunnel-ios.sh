#!/usr/bin/env bash
# Builds the Go tunnel library (tunnel/) into an iOS XCFramework for the iOS app, with the
# repository's pinned Go toolchain (scripts/go-toolchain.sh) and gomobile at the version
# tunnel/go.mod pins. This is the iOS sibling of scripts/build-tunnel.sh (which builds the
# Android AAR): same module, same build tags (tunnel/build-tags.txt), same stripped linker
# flags, so what is tested on Android is what would ship on iOS. It can only run on macOS
# with Xcode installed, because gomobile binds against the iOS SDKs; the iOS Check workflow
# (.github/workflows/ios-pr-check.yml, macos-26 runner) runs it on every tunnel/ change.
#
#   ./scripts/build-tunnel-ios.sh [output.xcframework]
#
# Default output is tunnel/build/ios/OmniTunnel.xcframework, built for ios/arm64 (device)
# and iossimulator/arm64 (Apple Silicon simulators); OMNITUNNEL_IOS_TARGETS narrows or
# widens the gomobile targets (for example ios/arm64 alone, or adding iossimulator/amd64).
#
# The output is verified before it takes its place: the XCFramework's Info.plist must list
# a slice for every requested target kind. There is deliberately no Access-fixture variant
# here: that seam exists only in the Android test library (scripts/build-tunnel.sh
# --access-fixture), and an iOS build must never carry it.
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
PRODUCTION="$ROOT/tunnel/build/ios/OmniTunnel.xcframework"
OUT="${1:-$PRODUCTION}"
TARGETS="${OMNITUNNEL_IOS_TARGETS:-ios/arm64,iossimulator/arm64}"

if [[ "$(uname -s)" != "Darwin" ]]; then
  echo "build-tunnel-ios: gomobile can only bind for iOS on macOS with Xcode installed; this host is $(uname -s)" >&2
  echo "build-tunnel-ios: the iOS Check workflow builds it on a macos runner" >&2
  exit 1
fi
if ! command -v xcodebuild >/dev/null 2>&1; then
  echo "build-tunnel-ios: xcodebuild not found; install Xcode (the iOS SDKs gomobile binds against)" >&2
  exit 1
fi
case "$OUT" in
  *.xcframework) ;;
  *)
    echo "build-tunnel-ios: output must be an .xcframework path, got $OUT" >&2
    exit 1
    ;;
esac

eval "$("$ROOT/scripts/go-toolchain.sh")"
cd "$ROOT/tunnel"
mkdir -p "$GOPATH/bin" "$(dirname "$OUT")"
# Same arrangement as scripts/build-tunnel.sh: gomobile and gobind are built from the
# versions tunnel/go.mod and go.sum pin, and every step that may touch the network goes
# through scripts/retry-network.sh (gomobile's own `go mod tidy` asks sum.golang.org
# about the whole module graph on every clean build).
RETRY="$ROOT/scripts/retry-network.sh"
"$RETRY" go build -trimpath -o "$GOPATH/bin/gomobile" golang.org/x/mobile/cmd/gomobile
"$RETRY" go build -trimpath -o "$GOPATH/bin/gobind" golang.org/x/mobile/cmd/gobind

tmp="$OUT.tmp.xcframework"
rm -rf "$tmp"
trap 'rm -rf "$tmp"' EXIT
# The tags that ship (tunnel/build-tags.txt): gomobile is given them itself too, not only
# in GOFLAGS, exactly as the Android build does.
TAGS="$(grep -v '^#' "$ROOT/tunnel/build-tags.txt" | tr -d '[:space:]')"
case ",$TAGS," in
  *",omniterm_access_fixture,"*)
    echo "build-tunnel-ios: tunnel/build-tags.txt carries omniterm_access_fixture; an iOS build must never ship the Access test seam" >&2
    exit 1
    ;;
esac
"$RETRY" gomobile bind \
  -target="$TARGETS" \
  -tags="$TAGS" \
  -trimpath \
  -ldflags="-s -w -buildid=" \
  -o "$tmp" \
  ./omnitunnel

# Checked before the built framework takes the output's place: gomobile must have produced
# a slice for the device and, when requested, for the simulator (the XCFramework
# Info.plist's AvailableLibraries LibraryIdentifier values).
if [[ ! -f "$tmp/Info.plist" ]]; then
  echo "build-tunnel-ios: $tmp has no Info.plist; gomobile did not produce an XCFramework" >&2
  rm -rf "$tmp"
  exit 1
fi
check_slice() {
  if ! grep -q "<string>$1</string>" "$tmp/Info.plist"; then
    echo "build-tunnel-ios: $tmp is missing the $2 slice ($1 in Info.plist) for targets $TARGETS" >&2
    rm -rf "$tmp"
    exit 1
  fi
}
IFS=',' read -ra requested <<<"$TARGETS"
for target in "${requested[@]}"; do
  case "$target" in
    ios|ios/arm64) check_slice "ios-arm64" "device" ;;
    iossimulator/arm64) check_slice "ios-arm64-simulator" "simulator arm64" ;;
    iossimulator/amd64) check_slice "ios-x86_64-simulator" "simulator amd64" ;;
    iossimulator)
      grep -qE '<string>ios-(arm64|x86_64)-simulator</string>' "$tmp/Info.plist" || {
        echo "build-tunnel-ios: $tmp is missing a simulator slice in Info.plist for targets $TARGETS" >&2
        rm -rf "$tmp"
        exit 1
      }
      ;;
    *) echo "build-tunnel-ios: unknown iOS target $target in $TARGETS" >&2; exit 1 ;;
  esac
done

python3 -I -B "$ROOT/scripts/check-tunnel-seam.py" "$tmp"

rm -rf "$OUT"
mv "$tmp" "$OUT"
echo "build-tunnel-ios: wrote $OUT ($TARGETS)"
