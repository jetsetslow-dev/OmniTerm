#!/usr/bin/env python3
"""Fails when a Markdown page links to a file in the repository that is not there.

The push gate's docs check (scripts/local-pr-check.sh): a renamed or deleted file leaves links to
it in README.md, AGENTS.md and docs/ that nothing else notices. It reads Markdown links and images,
[text](target) and ![alt](target), whose target is a relative path; web addresses, mail links and
in-page anchors are left alone, and a "#section" after a path is ignored. Fenced and inline code is
skipped, so a link shown as an example is not followed.

Usage: check-doc-links.py [FILE.md ...]   (default: every tracked Markdown file)
"""
import pathlib
import re
import subprocess
import sys
import urllib.parse

ROOT = pathlib.Path(__file__).resolve().parent.parent
LINK = re.compile(r"!?\[(?:[^\]\[]|\[[^\]]*\])*\]\(\s*<?([^)\s>]+)>?(?:\s+\"[^\"]*\")?\s*\)")
FENCE = re.compile(r"^\s*(```|~~~)")
INLINE_CODE = re.compile(r"`+[^`]*`+")


def targets(text):
    """(line number, target) for each relative link outside code."""
    fenced = False
    for number, line in enumerate(text.splitlines(), 1):
        if FENCE.match(line):
            fenced = not fenced
            continue
        if fenced:
            continue
        for match in LINK.finditer(INLINE_CODE.sub("", line)):
            target = match.group(1)
            if re.match(r"^[a-z][a-z0-9+.-]*:", target, re.I) or target.startswith(("#", "//")):
                continue
            yield number, target


def broken(path):
    page = ROOT / path
    found = []
    for number, target in targets(page.read_text(encoding="utf-8", errors="replace")):
        file_part = urllib.parse.unquote(target.split("#", 1)[0].split("?", 1)[0])
        if not file_part:
            continue
        resolved = (ROOT / file_part.lstrip("/")) if file_part.startswith("/") else (page.parent / file_part)
        if not resolved.exists():
            found.append(f"{path}:{number}: {target} does not exist")
    return found


def main():
    files = sys.argv[1:] or subprocess.run(["git", "ls-files", "*.md", "**/*.md"], cwd=ROOT, capture_output=True,
                                           text=True, check=True).stdout.split()
    files = [f for f in files if f.endswith(".md") and (ROOT / f).exists()]
    problems = [p for f in files for p in broken(f)]
    for p in problems:
        print(p)
    if problems:
        sys.exit(f"check-doc-links: {len(problems)} link(s) to missing files in {len(files)} page(s)")
    print(f"check-doc-links: {len(files)} page(s), every relative link resolves")


if __name__ == "__main__":
    main()
