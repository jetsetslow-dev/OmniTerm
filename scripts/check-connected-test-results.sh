#!/usr/bin/env bash
# Fails when a connected-test run produced no result XMLs. A Gradle exit code of 0 is not enough:
# a filtered or miswired run can finish "successfully" with nothing executed, which would turn a
# device gate green while no test actually ran. Point it at the results directory Gradle wrote.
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
echo "Device test results: $count TEST-*.xml file(s) under $DIR"
