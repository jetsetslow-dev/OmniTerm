#!/usr/bin/env python3
"""Fails when the Go tunnel library can reach a known vulnerability, by govulncheck.

govulncheck (golang.org/x/vuln, pinned in tunnel/tools/go.mod) reads the Go vulnerability database
(https://vuln.go.dev) and reports a vulnerability only when the library's code can call the
vulnerable function. It checks the package the app ships (./omnitunnel), built for Android
(GOOS=android GOARCH=arm64, no cgo) with the library's build tags (tunnel/build-tags.txt), as
scripts/build-tunnel.sh builds it. A vulnerable module the library requires but never calls is
counted, not failed. GitHub's advisory database left GO-2026-6865 unrated, so
check-dependency-advisories.py skipped it then; this found it reachable.

An entry in .github/vulnerability-exceptions.toml (scripts/vulnerability_checks.py) lets one ID
pass until it expires; what it suppresses is still printed.

Run with the repository's Go toolchain on PATH:
  (eval "$(./scripts/go-toolchain.sh)" && python3 -I ./scripts/check-go-vulnerabilities.py)

Usage: check-go-vulnerabilities.py [--module tunnel] [--tools tunnel/tools] [--package ./omnitunnel]
                                   [--exceptions .github/vulnerability-exceptions.toml]
"""
import argparse
import importlib.util
import json
import os
import pathlib
import re
import shutil
import subprocess
import sys
import tempfile
import time

ROOT = pathlib.Path(__file__).resolve().parent.parent
spec = importlib.util.spec_from_file_location("vulnerability_checks", ROOT / "scripts/vulnerability_checks.py")
shared = importlib.util.module_from_spec(spec)
spec.loader.exec_module(shared)


def messages(text):
    """The JSON objects in govulncheck's -format json output, one after another."""
    decoder, at, found = json.JSONDecoder(), 0, []
    while True:
        while at < len(text) and text[at].isspace():
            at += 1
        if at == len(text):
            return found
        message, at = decoder.raw_decode(text, at)
        found.append(message)


def frame(f):
    receiver = f.get("receiver", "").lstrip("*")
    package = f.get("package", f.get("module", "")).rsplit("/", 1)[-1]
    return ".".join(p for p in (package, receiver, f.get("function")) if p)


def findings(msgs):
    """(reachable, unreachable): reachable maps each ID the library's code can call to its module,
    version, fixed version, summary, aliases and one call path; unreachable is the set of IDs found
    only in required modules or imported packages."""
    osv = {m["osv"]["id"]: m["osv"] for m in msgs if "osv" in m}
    reachable, other = {}, set()
    for m in msgs:
        if "finding" not in m:
            continue
        f = m["finding"]
        trace = f.get("trace") or [{}]
        if "function" not in trace[0]:
            other.add(f["osv"])
            continue
        entry, seen = osv.get(f["osv"], {}), reachable.get(f["osv"])
        if seen and seen["depth"] <= len(trace):
            continue
        # The shortest call path is the plainest example.
        reachable[f["osv"]] = {
            "module": trace[0].get("module", ""),
            "version": trace[0].get("version", ""),
            "fixed": f.get("fixed_version", ""),
            "summary": entry.get("summary", ""),
            "aliases": entry.get("aliases", []),
            "path": f"{frame(trace[-1])} -> {frame(trace[0])}" if len(trace) > 1 else frame(trace[0]),
            "depth": len(trace),
        }
    return reachable, other - set(reachable)


def advice(module, version, fixed, go_mod):
    if not fixed:
        return (f"{module} {version} has no fixed version yet; only an entry in "
                ".github/vulnerability-exceptions.toml, under its rules, lets it pass.")
    if module in ("stdlib", "toolchain"):
        return (f"the Go standard library ({version}) is fixed in {fixed}: raise GO_VERSION and its "
                "checksums in scripts/go-toolchain.sh.")
    return (f"{module} {version} is fixed in {fixed}: raise it in {go_mod} "
            f"(go get {module}@{fixed}, then go mod tidy) and run the tunnel checks.")


def report(reachable, entries, go_mod):
    """(lines to print, number of findings no exception suppresses)."""
    lines, failing = [], 0
    for vuln, f in sorted(reachable.items()):
        entry = shared.matching(entries, [vuln, *f["aliases"]])
        names = f" ({', '.join(f['aliases'])})" if f["aliases"] else ""
        lines.append(f"{vuln}{names}: {f['summary']}")
        lines.append(f"  Reachable from the tunnel library: {f['path']}")
        lines.append(f"  Fix: {advice(f['module'], f['version'], f['fixed'], go_mod)}")
        lines.append(f"  Details: https://pkg.go.dev/vuln/{vuln}")
        if entry:
            lines.append(f"  Not failed: {shared.suppressed(entry)}")
        else:
            failing += 1
    return lines, failing


def network_failure(text):
    """Whether [text] shows a network failure, by scripts/retry-network.sh's own pattern."""
    pattern = re.search(r"^PATTERN='(.*)'$", (ROOT / "scripts/retry-network.sh").read_text(), re.M).group(1)
    return re.search(pattern, text) is not None


def govulncheck(module, tools, package):
    """govulncheck's JSON output for [package] in [module], built from [tools]'s pinned version."""
    if not shutil.which("go"):
        sys.exit('check-go-vulnerabilities: no go on PATH; run it as (eval "$(./scripts/go-toolchain.sh)" && ...)')
    tags = shared.go_tags(module)
    with tempfile.TemporaryDirectory() as work:
        binary = pathlib.Path(work) / "govulncheck"
        built = subprocess.run(
            [str(ROOT / "scripts/retry-network.sh"), "go", "build", "-o", str(binary), "golang.org/x/vuln/cmd/govulncheck"],
            cwd=tools, capture_output=True, text=True,
        )
        if built.returncode != 0:
            sys.exit(f"check-go-vulnerabilities: could not build govulncheck from {tools}:\n{built.stdout.strip()}")
        for attempt in range(3):
            result = subprocess.run(
                [str(binary), "-format", "json", "-tags", tags, package],
                cwd=module, capture_output=True, text=True, env={**os.environ, **shared.GO_TARGET},
            )
            if result.returncode == 0 or attempt == 2 or not network_failure(result.stderr):
                break
            print("check-go-vulnerabilities: a network failure; trying again", file=sys.stderr)
            time.sleep(15 * (attempt + 1))
    if result.returncode != 0:
        sys.exit(f"check-go-vulnerabilities: govulncheck failed:\n{result.stderr.strip()}")
    return result.stdout


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--module", default=ROOT / "tunnel", type=pathlib.Path)
    parser.add_argument("--tools", default=ROOT / "tunnel/tools", type=pathlib.Path)
    parser.add_argument("--package", default=shared.GO_PACKAGE)
    parser.add_argument("--exceptions", default=ROOT / ".github/vulnerability-exceptions.toml")
    args = parser.parse_args()

    entries, problems, warnings = shared.load(args.exceptions)
    msgs = messages(govulncheck(args.module, args.tools, args.package))
    config = next((m["config"] for m in msgs if "config" in m), {})
    reachable, other = findings(msgs)
    go_mod = "tunnel/go.mod" if args.module.resolve() == (ROOT / "tunnel").resolve() else f"{args.module}/go.mod"
    lines, failing = report(reachable, entries, go_mod)
    for line in lines:
        print(line)
    for warning in warnings:
        shared.warn(warning)
    for problem in problems:
        print(f"Vulnerability exceptions: {problem}")
    scanned = (f"govulncheck {config.get('scanner_version', '?')}, {config.get('go_version', '?')}, "
               f"Go vulnerability database of {config.get('db_last_modified', '?')[:10]}; "
               f"{len(other)} more in code the library does not call")
    if failing or problems:
        what = [f"{failing} reachable from the tunnel library"] if failing else []
        what += [f"{len(problems)} problem(s) in the exceptions file"] if problems else []
        sys.exit(f"Go vulnerabilities: {', '.join(what)} ({scanned}).")
    print(f"Go vulnerabilities: none reachable from the tunnel library"
          f"{f' that no exception covers' if reachable else ''} ({scanned}).")


if __name__ == "__main__":
    main()
