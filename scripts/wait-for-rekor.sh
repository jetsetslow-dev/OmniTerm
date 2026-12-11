#!/usr/bin/env bash
# Wait until the Rekor transparency log answers again, or the budget runs out.
#
# Attestation uploads to rekor.sigstore.dev fail in multi-minute waves (storage-limit
# 500s on entry creation, e.g. 2026-12-11, when three release attempts died at
# successive attestation steps while builds succeeded). The attest actions retry
# internally for under a minute in total, far shorter than such incidents. The
# release workflow therefore waits here between an attestation attempt and its
# retry: probe every REKOR_WAIT_INTERVAL_SECONDS until the log answers or
# REKOR_WAIT_BUDGET_SECONDS passes.
#
# Always exits 0: whether the log recovered is for the retry step to prove by
# succeeding; a non-zero exit here would abort the job before that retry runs.
set -uo pipefail

URL="${REKOR_URL:-https://rekor.sigstore.dev}/api/v1/log"
BUDGET="${REKOR_WAIT_BUDGET_SECONDS:-600}"
INTERVAL="${REKOR_WAIT_INTERVAL_SECONDS:-20}"
deadline=$((SECONDS + BUDGET))

while :; do
  if curl -fsS --max-time 10 -o /dev/null "$URL" 2>/dev/null; then
    echo "wait-for-rekor: $URL is answering"
    exit 0
  fi
  if (( SECONDS >= deadline )); then
    echo "wait-for-rekor: $URL still not answering after ${BUDGET}s; the attestation retry decides" >&2
    exit 0
  fi
  sleep "$INTERVAL"
done
