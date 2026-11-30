#!/usr/bin/env python3
"""Pins scripts/check-go-vulnerabilities.py without the network: which govulncheck findings fail
(only code the library can call), what it prints for each, and how an exception suppresses one ID
and still prints it. govulncheck's JSON output is faked, in the shape v1.10.0 writes."""
import contextlib
import importlib.util
import io
import json
import pathlib
import sys
import tempfile

HERE = pathlib.Path(__file__).resolve().parent
spec = importlib.util.spec_from_file_location("check_go_vulnerabilities", HERE / "check-go-vulnerabilities.py")
check = importlib.util.module_from_spec(spec)
spec.loader.exec_module(check)


def expect(got, want, what):
    if got != want:
        raise SystemExit(f"check-go-vulnerabilities: {what}: expected {want!r}, got {got!r}")


COMPRESS = {"module": "github.com/klauspost/compress", "version": "v1.20.1"}
ENTRY = {"package": "github.com/jetsetslow-dev/omniterm/tunnel/omnitunnel", "function": "Start", "module": "x"}


def finding(osv, *trace, fixed="v1.20.2"):
    return {"finding": {"osv": osv, "fixed_version": fixed, "trace": list(trace)}}


def stream(*findings):
    """govulncheck -format json output: pretty-printed objects one after another."""
    msgs = [
        {"config": {"scanner_version": "v1.10.0", "go_version": "go1.27.4", "db_last_modified": "2026-11-24T15:56:00Z"}},
        {"osv": {"id": "GO-2026-6865", "aliases": ["CVE-2026-116591", "GHSA-fpmh-frq8-7rj8"],
                 "summary": "Panic on two-block frames in github.com/klauspost/compress"}},
        {"osv": {"id": "GO-2026-0002", "aliases": [], "summary": "Another one"}},
        *findings,
    ]
    return "\n".join(json.dumps(m, indent=2) for m in msgs)


ZSTD = {**COMPRESS, "package": "github.com/klauspost/compress/zstd", "function": "Reset", "receiver": "*Decoder"}
HUFF = {**COMPRESS, "package": "github.com/klauspost/compress/huff0", "function": "ReadTable"}
CALLED = [
    finding("GO-2026-6865", COMPRESS),
    finding("GO-2026-6865", {**COMPRESS, "package": "github.com/klauspost/compress/zstd"}),
    finding("GO-2026-6865", HUFF, ZSTD, {**ENTRY, "function": "Error", "receiver": "*confError"}),
    finding("GO-2026-6865", ZSTD, ENTRY),
]
# Only in a required module or an imported package: listed, never failed.
NOT_CALLED = [finding("GO-2026-0002", {"module": "golang.org/x/net", "version": "v0.62.0"}, fixed="v0.63.0"),
              finding("GO-2026-0002", {"module": "golang.org/x/net", "version": "v0.62.0", "package": "golang.org/x/net/html"})]

reachable, other = check.findings(check.messages(stream(*CALLED, *NOT_CALLED)))
expect(sorted(reachable), ["GO-2026-6865"], "only a finding at a function is reachable")
expect(other, {"GO-2026-0002"}, "the rest are counted as not called")
f = reachable["GO-2026-6865"]
expect((f["module"], f["version"], f["fixed"]), ("github.com/klauspost/compress", "v1.20.1", "v1.20.2"), "the module and fix")
expect(f["path"], "omnitunnel.Start -> zstd.Decoder.Reset", "the shortest call path, from the library to the vulnerable code")

lines, failing = check.report(reachable, {}, "tunnel/go.mod")
expect(failing, 1, "an unexcepted reachable finding fails")
expect(lines[0], "GO-2026-6865 (CVE-2026-116591, GHSA-fpmh-frq8-7rj8): Panic on two-block frames in github.com/klauspost/compress",
       "the ID, its aliases and summary")
expect(lines[2], "  Fix: github.com/klauspost/compress v1.20.1 is fixed in v1.20.2: raise it in tunnel/go.mod "
       "(go get github.com/klauspost/compress@v1.20.2, then go mod tidy) and run the tunnel checks.", "the fix in plain words")
expect("scripts/go-toolchain.sh" in check.advice("stdlib", "go1.27.4", "go1.27.5", "tunnel/go.mod"), True,
       "a standard library finding points at the pinned toolchain")
expect("has no fixed version yet" in check.advice("example.com/m", "v1.0.0", "", "tunnel/go.mod"), True,
       "a finding with no fix says so")

ENTRY_TOML = """[[exception]]
id = "{id}"
reason = "No release fixes it yet."
reachable = "yes"
impact = "Test entry."
fixed-in = "none"
added = 2026-11-20
expires = {expires}
approved-by = "maintainer (@sbvino)"
"""


def run(text, exceptions):
    """(exit status, output) of main() with govulncheck answering [text]."""
    with tempfile.TemporaryDirectory() as work:
        toml = pathlib.Path(work) / "exceptions.toml"
        toml.write_text(exceptions)
        check.govulncheck = lambda module, tools, package: text
        sys.argv = ["check-go-vulnerabilities.py", "--exceptions", str(toml)]
        out, status = io.StringIO(), 0
        with contextlib.redirect_stdout(out):
            try:
                check.main()
            except SystemExit as stop:
                status = 1
                print(stop.code)
        return status, out.getvalue()


status, out = run(stream(*CALLED, *NOT_CALLED), "")
expect(status, 1, "a reachable finding fails the check")
expect("Go vulnerabilities: 1 reachable from the tunnel library" in out, True, "the failure's summary")
# An exception for its GHSA alias suppresses it, and says so; one for another ID does not.
status, out = run(stream(*CALLED), ENTRY_TOML.format(id="GHSA-fpmh-frq8-7rj8", expires="2099-01-01"))
expect(status, 0, "suppressed by its GHSA alias")
expect("  Not failed: suppressed by exception GHSA-fpmh-frq8-7rj8, expires 2099-01-01" in out, True, "still printed")
status, out = run(stream(*CALLED), ENTRY_TOML.format(id="GO-2026-0002", expires="2099-01-01"))
expect(status, 1, "an exception for another ID suppresses nothing here")
# An expired exception fails, even with nothing found.
status, out = run(stream(*NOT_CALLED), ENTRY_TOML.format(id="GO-2026-6865", expires="2026-11-01"))
expect((status, "expired on 2026-11-01" in out), (1, True), "an expired exception fails")
status, out = run(stream(*NOT_CALLED), "")
expect((status, "none reachable" in out, "1 more in code the library does not call" in out), (0, True, True),
       "nothing reachable passes")

print("test-check-go-vulnerabilities: reachable findings, messages and exceptions pinned")
