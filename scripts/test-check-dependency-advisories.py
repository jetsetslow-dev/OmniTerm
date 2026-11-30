#!/usr/bin/env python3
"""Pins scripts/check-dependency-advisories.py without the network: an unrated advisory fails, a low
one warns, an advisory naming a Go package is matched at its module's version, and an exception
suppresses only its own ID, with the suppression still printed. GitHub's answers are faked."""
import contextlib
import importlib.util
import io
import json
import pathlib
import sys
import tempfile

HERE = pathlib.Path(__file__).resolve().parent
spec = importlib.util.spec_from_file_location("check_dependency_advisories", HERE / "check-dependency-advisories.py")
check = importlib.util.module_from_spec(spec)
spec.loader.exec_module(check)


def expect(got, want, what):
    if got != want:
        raise SystemExit(f"check-dependency-advisories: {what}: expected {want!r}, got {got!r}")


def advisory(ghsa, severity, package, fixed="1.20.2", cve=None):
    return {"ghsa_id": ghsa, "cve_id": cve, "severity": severity, "summary": f"{ghsa} summary", "withdrawn_at": None,
            "vulnerabilities": [{"package": {"name": package}, "first_patched_version": fixed}]}


def run(answers, exceptions=""):
    """(exit status, output) of main() over a go.mod requiring example.com/mod v1.0.0, with GitHub
    answering [answers] and [exceptions] as the exceptions file."""
    with tempfile.TemporaryDirectory() as work:
        go_mod, toml = pathlib.Path(work) / "go.mod", pathlib.Path(work) / "exceptions.toml"
        go_mod.write_text("module x\n\ngo 1.27\n\nrequire example.com/mod v1.0.0\n")
        toml.write_text(exceptions)
        check.query = lambda ecosystem, batch: answers
        sys.argv = ["check-dependency-advisories.py", "--go-mod", str(go_mod), "--exceptions", str(toml)]
        out = io.StringIO()
        status = 0
        with contextlib.redirect_stdout(out):
            try:
                check.main()
            except SystemExit as stop:
                status, message = 1, stop.code
                print(message)
        return status, out.getvalue()


# An unrated advisory ("unknown", or no severity at all) fails, as moderate and above do.
for severity in ("unknown", None, "medium", "high", "critical"):
    status, out = run([advisory("GHSA-1111-1111-1111", severity, "example.com/mod")])
    expect(status, 1, f"a {severity} advisory fails")
    expect("example.com/mod@1.0.0: GHSA-1111-1111-1111" in out, True, f"a {severity} advisory is named")
status, out = run([advisory("GHSA-1111-1111-1111", "unknown", "example.com/mod", fixed=None)])
expect("(unrated, no fixed version yet)" in out, True, "an unrated advisory says so, and that it has no fix")

# A low one is printed as a warning and does not fail.
status, out = run([advisory("GHSA-2222-2222-2222", "low", "example.com/mod")])
expect(status, 0, "a low advisory passes")
expect("Warning (low, not failed): example.com/mod@1.0.0: GHSA-2222-2222-2222 (low, fixed in 1.20.2)" in out, True,
       "a low advisory is warned about")

# A withdrawn advisory, or one for another package, is not counted.
withdrawn = {**advisory("GHSA-3333-3333-3333", "high", "example.com/mod"), "withdrawn_at": "2026-11-01T00:00:00Z"}
expect(run([withdrawn, advisory("GHSA-4444-4444-4444", "high", "example.com/other")])[0], 0,
       "withdrawn and other packages' advisories")

ENTRY = """[[exception]]
id = "{id}"
reason = "No release fixes it yet."
reachable = "n/a"
impact = "Test entry."
fixed-in = "none"
added = 2026-11-20
expires = {expires}
approved-by = "maintainer (@sbvino)"
"""
LATER = "2099-01-01"
# An exception suppresses only its own ID (or the advisory's CVE), and the suppression is printed.
two = [advisory("GHSA-5555-5555-5555", "high", "example.com/mod"),
       advisory("GHSA-6666-6666-6666", "high", "example.com/mod", cve="CVE-2026-0006")]
status, out = run(two, ENTRY.format(id="GHSA-5555-5555-5555", expires=LATER))
expect(status, 1, "an exception for one of two advisories")
expect("GHSA-5555-5555-5555 (high, fixed in 1.20.2) GHSA-5555-5555-5555 summary [suppressed by exception "
       "GHSA-5555-5555-5555, expires 2099-01-01]" in out, True, "the suppressed advisory is still printed")
expect("1 advisory match(es)" in out and "1 suppressed by exceptions" in out, True, "only the other one fails")
status, out = run(two, ENTRY.format(id="GHSA-5555-5555-5555", expires=LATER) + ENTRY.format(id="CVE-2026-0006", expires=LATER))
expect(status, 0, "both suppressed, one by its CVE")
# An expired exception fails the check, whatever it was for.
status, out = run([], ENTRY.format(id="GHSA-5555-5555-5555", expires="2026-11-25"))
expect((status, "expired on 2026-11-25" in out), (1, True), "an expired exception fails")

# A Go advisory naming a package matches the package at its module's version (GO-2026-6865 was
# GHSA-fpmh-frq8-7rj8 on github.com/klauspost/compress/zstd), and batches hold one version each.
asked = []
def fake(ecosystem, batch):
    asked.append(batch)
    return [advisory("GHSA-fpmh-frq8-7rj8", "high", "github.com/klauspost/compress/zstd")]
check.query = fake
found = check.advisories("go", [("github.com/klauspost/compress", "1.20.1"), ("github.com/klauspost/compress/zstd", "1.20.1"),
                                ("github.com/klauspost/compress/zstd", "1.20.2")])
expect(sorted(found), [("github.com/klauspost/compress/zstd", "1.20.1"), ("github.com/klauspost/compress/zstd", "1.20.2")],
       "the package's advisory, at each version asked about")
expect(len(asked), 2, "two versions of one package go in two requests")

# The weekly run's input: Maven packages in GitHub's SPDX export of the dependency graph.
with tempfile.TemporaryDirectory() as work:
    sbom = pathlib.Path(work) / "sbom.json"
    sbom.write_text(json.dumps({"sbom": {"packages": [
        {"externalRefs": [{"referenceType": "purl", "referenceLocator": "pkg:maven/com.squareup.okhttp3/okhttp@5.3.2"}]},
        {"externalRefs": [{"referenceType": "purl", "referenceLocator": "pkg:golang/golang.org/x/net@0.63.0"}]},
        {"externalRefs": [{"referenceType": "cpe23Type", "referenceLocator": "cpe:2.3:a:x"}]},
    ]}}))
    expect(list(check.spdx(sbom)), [("com.squareup.okhttp3:okhttp", "5.3.2")], "Maven packages from SPDX")

print("test-check-dependency-advisories: unrated, low, Go package and exception handling pinned")
