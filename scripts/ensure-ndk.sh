#!/usr/bin/env bash
# Installs the pinned NDK with sdkmanager and verifies the result, deleting a partial install
# and installing it once more when verification fails. A corrupt NDK download was reported as
# installed and only failed later, in :app:buildGoTunnel ("Error reading Zip content from a
# SeekableByteChannel"); this is an infrastructure retry only, never a build or test retry.
#   scripts/ensure-ndk.sh <ndk-dir> <version> <sdkmanager>
# Sourcing the file defines ndk_install_complete and ensure_ndk without running anything.

ndk_install_complete() {
  local dir="${1:-}" version="${2:-}"
  [[ -n "$dir" && -n "$version" && -f "$dir/source.properties" ]] || return 1
  grep -qxF "Pkg.Revision = $version" "$dir/source.properties" || return 1
  [[ -d "$dir/toolchains/llvm/prebuilt" && -x "$dir/ndk-build" ]]
}

ensure_ndk() {
  local dir="${1:-}" version="${2:-}" sdkmanager="${3:-}"
  if ndk_install_complete "$dir" "$version"; then
    return 0
  fi
  if [[ -z "$dir" || "$dir" == "/" ]]; then
    echo "ensure-ndk: refusing to install NDK $version into '${dir:-<empty>}'" >&2
    return 1
  fi
  local attempt
  for attempt in 1 2; do
    rm -rf "$dir"
    if "$sdkmanager" --install "ndk;$version" >/dev/null && ndk_install_complete "$dir" "$version"; then
      return 0
    fi
    echo "ensure-ndk: NDK $version install attempt $attempt of 2 did not verify complete" >&2
  done
  echo "ensure-ndk: NDK $version is still incomplete after 2 installs" >&2
  return 1
}

if [[ "${BASH_SOURCE[0]}" == "$0" ]]; then
  set -euo pipefail
  if [[ $# -ne 3 ]]; then
    echo "usage: $0 <ndk-dir> <version> <sdkmanager>" >&2
    exit 64
  fi
  ensure_ndk "$1" "$2" "$3"
fi
