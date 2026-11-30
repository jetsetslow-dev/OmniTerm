#!/usr/bin/env python3
"""Fails on a dependency with a known vulnerability, on every pull request and before a push.

Dependabot alerts and the pull request's Dependency review (fail-on-severity: moderate) both read
GitHub's advisory database, but Dependency review looks only at the dependencies a pull request
changes. This asks the same database, through `gh api`, about everything the app ships: the release
runtime classpaths that dependency-submission.yml reports (as CycloneDX SBOMs, or GitHub's SPDX
export of main's dependency graph in the weekly run), the Go modules tunnel/go.mod requires and the
pinned GitHub Actions. A Go advisory can name a package (github.com/klauspost/compress/zstd) rather
than its module, so with --go-package the packages the tunnel library compiles in are asked about
too, at their modules' versions. Asking about the modules alone missed GO-2026-6865 (GHSA-fpmh-frq8-7rj8).

A moderate, high or critical advisory fails, and so does one with no severity rating yet
("unknown"), since unrated is not harmless. A low one is printed as a warning. An entry in
.github/vulnerability-exceptions.toml (scripts/vulnerability_checks.py) lets one ID pass until it
expires; what it suppresses is still printed. check-go-vulnerabilities.py is the Go vulnerability
database's view of the tunnel library.

Run --go-package with the repository's Go toolchain on PATH (eval "$(./scripts/go-toolchain.sh)").

Usage: check-dependency-advisories.py [--cyclonedx bom.json]... [--spdx sbom.json]... [--go-mod go.mod]...
                                      [--go-package tunnel]... [--actions .github] [--exceptions FILE]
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

ROOT = pathlib.Path(__file__).resolve().parent.parent
spec = importlib.util.spec_from_file_location("vulnerability_checks", ROOT / "scripts/vulnerability_checks.py")
shared = importlib.util.module_from_spec(spec)
spec.loader.exec_module(shared)

FAILING = {"medium", "high", "critical", "unknown"}
WARNING = {"low"}
BATCH = 40


def cyclonedx(path):
    for c in json.loads(pathlib.Path(path).read_text()).get("components", []):
        # The project's own modules appear too, as unversioned components with a project path.
        if c.get("purl", "").startswith("pkg:maven/") and "project_path=" not in c["purl"]:
            yield f'{c["group"]}:{c["name"]}', c["version"]


MAVEN_PURL = re.compile(r"^pkg:maven/([^/]+)/([^@]+)@([^?#]+)")


def spdx(path):
    """The Maven packages in an SPDX SBOM, such as GitHub's export of a repository's dependency graph."""
    for package in json.loads(pathlib.Path(path).read_text()).get("sbom", {}).get("packages", []):
        for ref in package.get("externalRefs", []):
            m = MAVEN_PURL.match(ref.get("referenceLocator", "")) if ref.get("referenceType") == "purl" else None
            if m:
                yield f"{m.group(1)}:{m.group(2)}", m.group(3)


def go_requires(path):
    """(module, version) for each module a go.mod requires, in one-line or block form. The advisory
    database writes Go versions without the leading v."""
    text = re.sub(r"//[^\n]*", "", pathlib.Path(path).read_text())
    blocks = re.findall(r"^require\s*\((.*?)^\)", text, re.MULTILINE | re.DOTALL)
    lines = [l for b in blocks for l in b.splitlines()] + re.findall(r"^require\s+([^(\s].*)$", text, re.MULTILINE)
    for line in lines:
        parts = line.split()
        if len(parts) >= 2:
            yield parts[0], parts[1].removeprefix("v")


def go_packages(module):
    """(package, version) for each package of another module that [module]'s shipped package compiles
    in, for the app's Android build (vulnerability_checks.py), at its module's version."""
    if not shutil.which("go"):
        sys.exit('check-dependency-advisories: --go-package needs go on PATH (eval "$(./scripts/go-toolchain.sh)")')
    result = subprocess.run(
        ["go", "list", "-deps", "-tags", shared.go_tags(module),
         "-f", "{{with .Module}}{{if not .Main}}{{$.ImportPath}} {{.Version}}{{end}}{{end}}", shared.GO_PACKAGE],
        cwd=module, capture_output=True, text=True, env={**os.environ, **shared.GO_TARGET},
    )
    if result.returncode != 0:
        sys.exit(f"check-dependency-advisories: go list failed in {module}:\n{result.stderr.strip()}")
    for line in result.stdout.split("\n"):
        if line.strip():
            name, version = line.split()
            yield name, version.removeprefix("v")


PINNED = re.compile(r"uses:\s*([\w.-]+/[\w.-]+)(?:/[^@\s]*)?@([0-9a-f]{40})\s*#\s*v?([\w.-]+)")


def pins(root):
    """(repository, commit, version, file) for each Action pinned to a commit, version in a comment.
    check-dependency-updates.py reads the same pins."""
    for path in sorted(pathlib.Path(root).rglob("*.y*ml")):
        for m in PINNED.finditer(path.read_text()):
            yield m.group(1), m.group(2), m.group(3), path


def actions(root):
    for repo, _, version, _ in pins(root):
        yield repo, version


def query(ecosystem, batch):
    """GitHub's advisories affecting any (name, version) in [batch]."""
    result = subprocess.run(
        ["gh", "api", "-X", "GET", "/advisories", "--paginate",
         "-f", f"ecosystem={ecosystem}", "-f", "per_page=100",
         "-f", "affects=" + ",".join(f"{n}@{v}" for n, v in batch),
         "--jq", ".[] | {ghsa_id, cve_id, severity, summary, withdrawn_at, vulnerabilities}"],
        capture_output=True, text=True,
    )
    if result.returncode != 0:
        sys.exit(f"Could not query GitHub's advisory database: {result.stderr.strip()}")
    return [json.loads(line) for line in result.stdout.splitlines()]


def advisories(ecosystem, packages):
    """{(name, version): {ghsa: advisory}} for the advisories affecting any of [packages] (name,
    version) at those versions, of any severity."""
    # The answer names the affected package but not which of its versions matched, so a request
    # holds at most one version of each package: rounds of first versions, second versions, ...
    by_name = {}
    for name, version in packages:
        by_name.setdefault(name, []).append(version)
    rounds = [
        [(name, versions[k]) for name, versions in by_name.items() if k < len(versions)]
        for k in range(max(map(len, by_name.values()), default=0))
    ]
    batches = [r[i:i + BATCH] for r in rounds for i in range(0, len(r), BATCH)]
    found = {}
    for batch in batches:
        for advisory in query(ecosystem, batch):
            if advisory["withdrawn_at"]:
                continue
            affected = {v["package"]["name"] for v in advisory["vulnerabilities"] or []}
            for name, version in batch:
                if name in affected:
                    found.setdefault((name, version), {})[advisory["ghsa_id"]] = advisory
    return found


def fixed_in(advisory, name):
    """The first patched version the advisory gives for [name], or None."""
    return next((v.get("first_patched_version") for v in advisory["vulnerabilities"] or []
                 if v["package"]["name"] == name and v.get("first_patched_version")), None)


def verdicts(hits, entries):
    """(lines, failing, warnings, suppressed) for [hits] (advisories()'s answer) under the exception
    [entries]. failing, warnings and suppressed count (package, advisory) pairs."""
    lines, failing, warnings, suppressed = [], 0, 0, 0
    for (name, version), found in sorted(hits.items()):
        for ghsa, a in sorted(found.items()):
            severity = a["severity"] or "unknown"
            if severity not in FAILING | WARNING:
                continue
            rating = "unrated" if severity == "unknown" else severity
            fixed = fixed_in(a, name)
            fix = f"fixed in {fixed}" if fixed else "no fixed version yet"
            line = f"{name}@{version}: {ghsa} ({rating}, {fix}) {a['summary']}"
            entry = shared.matching(entries, [ghsa, a.get("cve_id")])
            if entry:
                suppressed += 1
                lines.append(f"{line} [{shared.suppressed(entry)}]")
            elif severity in WARNING:
                warnings += 1
                lines.append(f"Warning (low, not failed): {line}")
            else:
                failing += 1
                lines.append(line)
    return lines, failing, warnings, suppressed


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--cyclonedx", action="append", default=[])
    parser.add_argument("--spdx", action="append", default=[])
    parser.add_argument("--go-mod", action="append", default=[])
    parser.add_argument("--go-package", action="append", default=[], help="a Go module directory")
    parser.add_argument("--actions")
    parser.add_argument("--exceptions", default=ROOT / ".github/vulnerability-exceptions.toml")
    args = parser.parse_args()

    entries, problems, expiring = shared.load(args.exceptions)
    inputs = {
        "maven": sorted({p for f in args.cyclonedx for p in cyclonedx(f)} | {p for f in args.spdx for p in spdx(f)}),
        "go": sorted({p for f in args.go_mod for p in go_requires(f)} | {p for d in args.go_package for p in go_packages(d)}),
        "actions": sorted(set(actions(args.actions))) if args.actions else [],
    }
    hits = {}
    for ecosystem, packages in inputs.items():
        if packages:
            hits.update(advisories(ecosystem, packages))
    checked = ", ".join(f"{len(p)} {e}" for e, p in inputs.items() if p)
    if not checked:
        sys.exit("No dependencies found to check.")
    lines, failing, warnings, suppressed = verdicts(hits, entries)
    for line in lines:
        print(line)
    for warning in expiring:
        shared.warn(warning)
    for problem in problems:
        print(f"Vulnerability exceptions: {problem}")
    also = "".join([f", {warnings} low (warned)" if warnings else "", f", {suppressed} suppressed by exceptions" if suppressed else ""])
    if failing or problems:
        what = [f"{failing} advisory match(es) at moderate or above or unrated"] if failing else []
        what += [f"{len(problems)} problem(s) in the exceptions file"] if problems else []
        sys.exit(f"Dependency advisories: {', '.join(what)}{also} ({checked} checked).")
    print(f"Dependency advisories: none at moderate or above or unrated{also} ({checked} checked).")


if __name__ == "__main__":
    main()
