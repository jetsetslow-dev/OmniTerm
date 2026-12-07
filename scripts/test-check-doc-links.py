#!/usr/bin/env python3
"""Pins scripts/check-doc-links.py: a link to a missing file fails, and web addresses, anchors,
existing files (with a #section) and links shown as code pass."""
import importlib.util
import pathlib
import tempfile

HERE = pathlib.Path(__file__).resolve().parent
spec = importlib.util.spec_from_file_location("check_doc_links", HERE / "check-doc-links.py")
check = importlib.util.module_from_spec(spec)
spec.loader.exec_module(check)


def expect(got, want, what):
    if got != want:
        raise SystemExit(f"check-doc-links: {what}: expected {want!r}, got {got!r}")


with tempfile.TemporaryDirectory() as tmp:
    root = pathlib.Path(tmp)
    check.ROOT = root
    (root / "docs").mkdir()
    (root / "docs/RUNBOOK.md").write_text("# Runbook\n")
    (root / "logo.png").write_text("")
    (root / "README.md").write_text(
        "[runbook](docs/RUNBOOK.md#normal-flow) ![logo](logo.png) [site](https://example.org/x.md)\n"
        "[mail](mailto:a@example.org) [here](#top) [spaced](docs/RUNBOOK.md \"title\")\n"
        "`[shown](not/there.md)` and\n```\n[also shown](not/there.md)\n```\n"
    )
    expect(check.broken("README.md"), [], "links that resolve, web addresses, anchors and code")
    (root / "docs/GUIDE.md").write_text("See [the runbook](RUNBOOK.md) and [the old one](OLD.md#x).\n"
                                        "From the root: [readme](/README.md), [gone](/gone.md).\n")
    expect(check.broken("docs/GUIDE.md"), ["docs/GUIDE.md:1: OLD.md#x does not exist",
                                           "docs/GUIDE.md:2: /gone.md does not exist"],
           "relative to the page, or to the repository with a leading slash")

print("check-doc-links checks passed.")
