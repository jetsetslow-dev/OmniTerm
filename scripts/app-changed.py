#!/usr/bin/env python3
"""Whether a main commit holds a different app than the newest published release.

  app-changed.py COMMIT
      For GITHUB_OUTPUT: app=true or app=false, the reason on stderr. Needs gh, signed in,
      GH_REPO=owner/name and the full Git history with its tags.

android-release.yml asks this before it builds main's automatic prerelease: when only documents,
tests or checks changed, the prerelease would be the same app under a new number (2026-12-29).
COMMIT is compared with the commit of the newest published release, not with the commit before it,
so an app change whose own release failed is still published by the next merge. A draft is not
published. Every file counts except those NOT_IN_APP lists, and any doubt means app=true.
A tag or a release started by hand never asks.
"""
import importlib.util
import os
import pathlib
import re
import subprocess
import sys

HERE = pathlib.Path(__file__).resolve().parent
spec = importlib.util.spec_from_file_location("change_scope", HERE / "change-scope.py")
scope = importlib.util.module_from_spec(spec)
spec.loader.exec_module(scope)

# Files that are neither built into the app nor used to build, check or publish it ("!" puts files
# back in). scripts/test-app-changed.py fails when the release run uses one of them.
NOT_IN_APP = [
    "docs/**", "assets/**", "*.md", "LICENSE", ".gitignore",
    "iosApp/**", "shared/src/iosMain/**", "shared/src/commonTest/**",
    "app/src/test/**", "app/src/testOpenSource/**", "app/src/testPlayStore/**", "app/src/androidTest/**",
    "app/src/debug/**", "app/lint.xml", "tunnel/**/*_test.go",
    ".github/**", "!.github/workflows/android-release.yml", "!.github/actions/**",
    "!.github/cyclonedx.init.gradle.kts", "!.github/vulnerability-exceptions.toml",
    "scripts/**",
    "!scripts/build-tunnel.sh", "!scripts/check-tunnel-seam.py", "!scripts/ensure-ndk.sh",
    "!scripts/go-toolchain.sh", "!scripts/retry-network.sh", "!scripts/gradle-with-offline-fallback.sh",
    "!scripts/release-version.sh", "!scripts/collect-release-apks.sh", "!scripts/generate-release-sboms.sh",
    "!scripts/verify-native-sbom-baselines.py", "!scripts/verify-release-apks.py", "!scripts/wait-for-rekor.sh",
    "!scripts/check-dependency-advisories.py", "!scripts/check-go-vulnerabilities.py",
    "!scripts/vulnerability_checks.py",
]
BUILD_FILE = "app/build.gradle.kts"
# The parts of BUILD_FILE that only set up lint and the unit tests, and its comments.
CHECKS_ONLY = re.compile(
    r"^  (?:lint|testOptions) \{(?:[^\n]*\}|.*?\n  \})\n"
    r"|^tasks\.withType<org\.gradle\.api\.tasks\.testing\.Test>\(\)\.configureEach \{\n.*?\n\}\n"
    r"|^ *//[^\n]*\n", re.M | re.S)


def git(*args):
    return subprocess.run(["git", *args], check=True, capture_output=True, text=True).stdout


def newest_release():
    """The tag of the newest published release, a prerelease or not."""
    listed = subprocess.run(
        ["gh", "api", "--paginate", f"repos/{os.environ['GH_REPO']}/releases?per_page=100",
         "--jq", '.[] | select(.draft | not) | "\\(.published_at) \\(.tag_name)"'],
        check=True, capture_output=True, text=True).stdout
    return max(re.findall(r"^(\S+) (v\d+\.\d+\.\d+\S*)$", listed, re.M))[1]


def app_files(old, new):
    """The files that differ between two commits and can change the app."""
    paths = git("diff", "--name-only", "--no-renames", "-z", old, new).split("\0")[:-1]
    left = sorted(set(paths) - set(scope.selected(paths, NOT_IN_APP)))
    if BUILD_FILE in left:
        before, after = (CHECKS_ONLY.sub("", git("show", f"{commit}:{BUILD_FILE}")) for commit in (old, new))
        if before == after:
            left.remove(BUILD_FILE)
    return left


def decide(commit):
    """(whether to build, why)"""
    tag = newest_release()
    released = git("rev-parse", "--verify", f"refs/tags/{tag}^{{commit}}").strip()
    if subprocess.run(["git", "merge-base", "--is-ancestor", released, commit], capture_output=True).returncode:
        return True, f"{tag} is not an earlier version of this commit"
    changed = app_files(released, commit)
    if not changed:
        return False, f"nothing in the app has changed since {tag}, so there is nothing to publish"
    more = f" and {len(changed) - 5} more" if len(changed) > 5 else ""
    return True, f"changed since {tag}: {', '.join(changed[:5])}{more}"


def main():
    if len(sys.argv) != 2:
        sys.exit("usage: app-changed.py COMMIT")
    try:
        app, why = decide(sys.argv[1])
    except Exception as error:  # an unanswered question must never hold back a release
        app, why = True, f"could not compare with the newest release ({type(error).__name__})"
    print(why, file=sys.stderr)
    print(f"app={str(app).lower()}")


if __name__ == "__main__":
    main()
