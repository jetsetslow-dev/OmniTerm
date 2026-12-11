#!/usr/bin/env bash
# Pins scripts/wait-for-rekor.sh: it exits 0 promptly when the log answers, and exits 0
# (never nonzero, so the caller's retry still runs) after the budget when it does not.
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
WORK="$(mktemp -d)"
trap 'rm -rf "$WORK"; kill "$SERVER_PID" 2>/dev/null || true' EXIT
fail() { echo "test-wait-for-rekor: $*" >&2; exit 1; }

python3 -I - "$WORK/port" <<'PY' &
import http.server, sys

class Handler(http.server.BaseHTTPRequestHandler):
    def do_GET(self):
        if self.path == "/api/v1/log":
            body = b'{"logID":{}}'
            self.send_response(200)
            self.send_header("Content-Type", "application/json")
            self.send_header("Content-Length", str(len(body)))
            self.end_headers()
            self.wfile.write(body)
        else:
            self.send_response(404)
            self.end_headers()

    def log_message(self, *args):
        pass

server = http.server.HTTPServer(("127.0.0.1", 0), Handler)
open(sys.argv[1], "w").write(str(server.server_address[1]))
server.serve_forever()
PY
SERVER_PID=$!
for _ in $(seq 1 50); do [[ -s "$WORK/port" ]] && break; sleep 0.1; done
[[ -s "$WORK/port" ]] || fail "stub server did not start"
PORT="$(cat "$WORK/port")"

# Answering log: prompt success.
REKOR_URL="http://127.0.0.1:$PORT" REKOR_WAIT_BUDGET_SECONDS=5 REKOR_WAIT_INTERVAL_SECONDS=1 \
  "$ROOT/scripts/wait-for-rekor.sh" >/dev/null ||
  fail "an answering log must exit 0"

# Silent log (closed port): still exit 0, only after roughly the budget.
START=$(date +%s)
REKOR_URL="http://127.0.0.1:1" REKOR_WAIT_BUDGET_SECONDS=2 REKOR_WAIT_INTERVAL_SECONDS=1 \
  "$ROOT/scripts/wait-for-rekor.sh" >/dev/null ||
  fail "an unanswering log must still exit 0 so the attestation retry decides"
ELAPSED=$(( $(date +%s) - START ))
[[ $ELAPSED -ge 2 ]] || fail "gave up after ${ELAPSED}s, before the 2s budget"

echo "test-wait-for-rekor: wait-for-rekor checks passed"
