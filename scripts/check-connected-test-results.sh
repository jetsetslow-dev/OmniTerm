#!/usr/bin/env bash
# Fails when a connected-test run produced no result XMLs, or executed nothing. A Gradle exit
# code of 0 is not enough: a filtered or miswired run can finish "successfully" with nothing
# executed, which would turn a device gate green while no test actually ran. Point it at the
# results directory Gradle wrote.
set -euo pipefail

DIR="${1:-app/build/outputs/androidTest-results/connected}"
if [[ ! -d "$DIR" ]]; then
  echo "Device test results missing: $DIR does not exist (no connected tests ran)" >&2
  exit 1
fi
count="$(find "$DIR" -name 'TEST-*.xml' -type f | wc -l | tr -d ' ')"
if [[ "$count" -lt 1 ]]; then
  echo "Device test results missing: no TEST-*.xml files under $DIR (no connected tests ran)" >&2
  exit 1
fi
# Files alone prove nothing (U7-12): a run whose XMLs report tests="0", or every test
# skipped by its opt-in, executed nothing. Sum the suites and require tests - skipped > 0.
read -r executed skipped <<<"$(python3 -I - "$DIR" <<'PY'
import pathlib, sys, xml.etree.ElementTree as ET
tests = skipped = 0
for f in pathlib.Path(sys.argv[1]).rglob("TEST-*.xml"):
    try:
        root = ET.parse(f).getroot()
    except ET.ParseError as e:
        print(f"Device test results: cannot parse {f}: {e}", file=sys.stderr)
        sys.exit(1)
    tests += int(root.get("tests", 0))
    skipped += int(root.get("skipped", 0))
print(tests - skipped, skipped)
PY
)"
if [[ "$executed" -lt 1 ]]; then
  echo "Device test results: $count TEST-*.xml file(s) under $DIR, but no executed tests ($skipped skipped)" >&2
  exit 1
fi
echo "Device test results: $count TEST-*.xml file(s) under $DIR ($executed executed, $skipped skipped)"
