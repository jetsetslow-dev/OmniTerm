#!/usr/bin/env bash
# Runs the CodeQL analyses of .github/workflows/codeql.yml on this working tree, Java/Kotlin and the
# Go tunnel library, so an alert or a broken analysis shows up before a push instead of on the pull
# request or, for test code, on main. main has no open alerts, so any result fails.
#
# The CLI version follows the workflow's github/codeql-action pin (its src/defaults.json
# "cliVersion"); bump CODEQL_VERSION and both bundle digests together with that pin.
#
# Both bundles are the workflow's own, fetched on first use into the repository's gitignored
# toolchain folder beside the Go toolchain (outside what the Java extractor indexes) and checked
# against their digests: nothing is installed on the host. OMNITERM_CODEQL and OMNITERM_CODEQL_GO
# point at an existing CLI of the same version instead; an existing ~/sdks/codeql-<version> is used
# as it is. --fetch-only fetches and checks both, then stops.
set -euo pipefail

ROOT="$(cd "$(dirname "$0")/.." && pwd)"
cd "$ROOT"

CODEQL_VERSION=2.27.6
CODEQL_JAVA_BUNDLE_SHA256=8682d0809eb607a4f08bd2038bde129463908bb8465dda9ae3f790b45b84e599
CODEQL_GO_BUNDLE_SHA256=518c5c2797288c133f5f55126f5f456b9f5ad059ba326413171c7bf139ad23d5
CODEQL_CACHE="${OMNITERM_CODEQL_CACHE:-$ROOT/.go-toolchain}"
CODEQL_JAVA_DIR="$CODEQL_CACHE/codeql-java-$CODEQL_VERSION"
CODEQL_GO_DIR="$CODEQL_CACHE/codeql-$CODEQL_VERSION"
if [[ -n "${OMNITERM_CODEQL:-}" ]]; then
  CODEQL="$OMNITERM_CODEQL"
elif [[ -x "$HOME/sdks/codeql-$CODEQL_VERSION/codeql/codeql" ]]; then
  CODEQL="$HOME/sdks/codeql-$CODEQL_VERSION/codeql/codeql"
else
  CODEQL="$CODEQL_JAVA_DIR/codeql/codeql"
fi
CODEQL_GO="${OMNITERM_CODEQL_GO:-$CODEQL_GO_DIR/codeql/codeql}"
FETCH_ONLY=false
[[ "${1:-}" != --fetch-only ]] || FETCH_ONLY=true

fetch_bundle() { # fetch_bundle <language> <bundle digest> <folder> <variable that overrides it>
  local language=$1 digest=$2 dir=$3 override=$4 fetch bundle actual tool
  if [[ -n "${!override:-}" ]]; then
    echo "CodeQL $CODEQL_VERSION for $language is not at ${!override} ($override); point it at the workflow's version." >&2
    exit 1
  fi
  if [[ "$(uname -s)-$(uname -m)" != Linux-x86_64 ]]; then
    echo "CodeQL $CODEQL_VERSION for $language: the workflow's bundle is for Linux x86_64; point $override at a $CODEQL_VERSION CLI for this host." >&2
    exit 1
  fi
  for tool in curl sha256sum tar zstd; do
    command -v "$tool" >/dev/null || {
      echo "CodeQL $CODEQL_VERSION for $language: fetching the workflow's bundle needs $tool; or point $override at a $CODEQL_VERSION CLI." >&2
      exit 1
    }
  done
  bundle="codeql-bundle-$language-linux64.tar.zst"
  echo "Fetching CodeQL $CODEQL_VERSION for $language, the workflow's version, into ${dir#"$ROOT"/}"
  fetch="$(mktemp -d)"
  curl -fsSL --retry 3 --max-time 900 -o "$fetch/$bundle" \
    "https://github.com/github/codeql-action/releases/download/codeql-bundle-v$CODEQL_VERSION/$bundle"
  actual="$(sha256sum "$fetch/$bundle" | cut -d' ' -f1)"
  if [[ "$actual" != "$digest" ]]; then
    rm -rf "$fetch"
    echo "$bundle has SHA-256 $actual, expected $digest; not unpacked." >&2
    exit 1
  fi
  mkdir -p "$fetch/unpacked"
  tar --zstd -xf "$fetch/$bundle" -C "$fetch/unpacked"
  rm -rf "$dir"
  mkdir -p "$(dirname "$dir")"
  mv "$fetch/unpacked" "$dir"
  rm -rf "$fetch"
}
[[ -x "$CODEQL" ]] || fetch_bundle java "$CODEQL_JAVA_BUNDLE_SHA256" "$CODEQL_JAVA_DIR" OMNITERM_CODEQL
[[ -x "$CODEQL_GO" ]] || fetch_bundle go "$CODEQL_GO_BUNDLE_SHA256" "$CODEQL_GO_DIR" OMNITERM_CODEQL_GO
for cli in "$CODEQL" "$CODEQL_GO"; do
  installed="$("$cli" version --format=terse)"
  if [[ "$installed" != "$CODEQL_VERSION" ]]; then
    echo "CodeQL $installed found at $cli; the workflow runs $CODEQL_VERSION." >&2
    exit 1
  fi
done
if [[ "$FETCH_ONLY" == true ]]; then
  echo "CodeQL $CODEQL_VERSION, the workflow's version: $CODEQL and $CODEQL_GO"
  exit 0
fi

work="$(mktemp -d)"
trap 'rm -rf "$work"' EXIT

# The extractor sees only what the compiler actually runs, and a fresh CI checkout compiles
# everything. Without the clean, up-to-date Kotlin tasks would leave the database nearly empty.
./gradlew clean --no-daemon --quiet
# The workflow traces scripts/ci-gradle-gate.sh; on a pull request that is the compile of both
# variants and nothing else. main's run also compiles the tests: its unit tests, lint and the Room
# migration suite run under the same tracer. So an alert in test code showed only after a merge,
# and alert 39 (ssh-keygen by relative path in SshSignInLiveTest) sat on main for six days. This
# traces the pull request's compile and then the test sources main's run compiles.
cat > "$work/build.sh" <<EOF
#!/usr/bin/env bash
set -euo pipefail
GITHUB_EVENT_NAME=pull_request "$ROOT/scripts/ci-gradle-gate.sh"
"$ROOT/gradlew" --no-daemon --no-build-cache --no-configuration-cache --quiet \\
  :app:compileOpenSourceDebugUnitTestKotlin :app:compilePlayStoreDebugUnitTestKotlin \\
  :app:compileOpenSourceDebugAndroidTestKotlin
EOF
chmod +x "$work/build.sh"
# The repo-local Go toolchain's module cache (.go-toolchain/, ignored by git) holds gomobile's
# example apps, whose manifests would read as five alerts of our own. The Java extractor indexes
# XML files by these filters (its own `exclude` option does not reach XML); the workflow sets the
# same.
export LGTM_INDEX_FILTERS='exclude:.go-toolchain/**'
"$CODEQL" database create "$work/db" \
  --language=java-kotlin --source-root="$ROOT" --overwrite \
  --command="$work/build.sh"
"$CODEQL" database analyze "$work/db" codeql/java-queries:codeql-suites/java-security-extended.qls \
  --format=sarif-latest --output="$work/results.sarif" --threads=0 --ram=8192

# Green with nothing extracted would mean no analysis ran, not that the code is clean.
lines_of_code() {
  local found
  found="$("$1" database print-baseline "$2" | grep -oE '[0-9]+ lines of code' | head -1)"
  if [[ -z "$found" || "$found" == "0 lines of code" ]]; then
    echo "CodeQL extracted no $3 code; the analysis did not run." >&2
    exit 1
  fi
  echo "$found"
}
java_baseline="$(lines_of_code "$CODEQL" "$work/db" "Kotlin or Java")"

# The Go job as the workflow runs it: the pinned toolchain on PATH before CodeQL starts, the source
# root limited to tunnel/, and `go build ./...` traced with a cold build cache, as on a fresh runner.
(
  eval "$("$ROOT/scripts/go-toolchain.sh")"
  export GOCACHE="$work/go-cache"
  "$CODEQL_GO" database create "$work/go-db" \
    --language=go --source-root="$ROOT/tunnel" --working-dir="$ROOT/tunnel" --overwrite \
    --command="go build ./..."
)
"$CODEQL_GO" database analyze "$work/go-db" codeql/go-queries:codeql-suites/go-security-extended.qls \
  --format=sarif-latest --output="$work/go-results.sarif" --threads=0 --ram=8192
go_baseline="$(lines_of_code "$CODEQL_GO" "$work/go-db" "Go")"

python3 -I - "$work/results.sarif" "$work/go-results.sarif" "$java_baseline of Kotlin/Java" "$go_baseline of Go" <<'PY'
import json, sys
results = [r for f in sys.argv[1:3] for run in json.load(open(f))["runs"] for r in run.get("results", [])]
for r in results:
    loc = r["locations"][0]["physicalLocation"]
    line = loc.get("region", {}).get("startLine", "?")
    print(f'{r["ruleId"]}: {loc["artifactLocation"]["uri"]}:{line}\n  {r["message"]["text"]}')
if results:
    sys.exit(f"CodeQL: {len(results)} alert(s) the pull request would add.")
print(f"CodeQL: no alerts ({sys.argv[3]} and {sys.argv[4]} analysed).")
PY
