#!/usr/bin/env python3
"""Which checks a pull request need not run again, because nothing they cover has changed.

  already-passed.py plan [MERGE]
      MERGE (default HEAD) is what a pull request's workflow checks out: its last commit merged
      into main. For GITHUB_OUTPUT, one line each:
        passed=[...]        the checks that passed on an earlier commit with the same input files
        only={name: ...}    test parts that need just these classes, everything else being the same
        repeat_base=SHA     what "changed test" is measured from in the one-processor repeats
      Any doubt (no answer from GitHub, a branch behind main, an unusual file) means "run it", with
      the reason on stderr. It never fails.
  already-passed.py checks SHA
      the checks that passed on that commit, one per line. scripts/pr-already-tested.sh uses it.

A check's inputs are every file in the repository except those listed for it below, so a new folder
counts until someone shows it cannot matter. .github/ and the scripts CI runs are always inputs: a
commit that changes how a check works, or adds a workflow that reports under its name, never
vouches for the next one. The earlier commit is main's (it takes only commits that passed every
required check) or one of the pull request's own on which GitHub Actions reported success. Such a
success may itself rest on an earlier one; the files are the same all the way down.
The secret scan, CodeQL, the dependency review and the release checks are not here: they always run.
"""
import argparse
import importlib.util
import json
import os
import pathlib
import re
import subprocess
import sys
import zlib

HERE = pathlib.Path(__file__).resolve().parent
spec = importlib.util.spec_from_file_location("change_scope", HERE / "change-scope.py")
scope = importlib.util.module_from_spec(spec)
spec.loader.exec_module(scope)

UNIT_TESTS = "app/src/test/java/"
# Files no check below reads: documents, the iOS app, and the scripts that only the device suites,
# the tooling job, the release or a developer runs. scripts/test-already-passed.py fails when a
# script or build file that does count names one of these.
UNRELATED = [
    "docs/**", "iosApp/**", "assets/**", "*.md", "LICENSE",
    "scripts/test-*.sh", "scripts/test-*.py", "scripts/test-hosts/**", "scripts/os-lab/**",
    "scripts/device-sweep.sh", "scripts/device-suites.toml", "scripts/crash-smoke.sh",
    "scripts/adb-root.sh", "scripts/backup-restore-settings.sh", "scripts/local-*.sh",
    "scripts/check-actions-allowlist.py", "scripts/check-dependency-*.py", "scripts/check-doc-links.py",
    "scripts/check-duplicates.py", "scripts/duplicate-code-baseline.json",
    "scripts/check-go-vulnerabilities.py", "scripts/check-licenses.py", "scripts/check-pinned-images.py",
    "scripts/vulnerability_checks.py", "scripts/verify-*.py", "scripts/generate-release-sboms.sh",
    "scripts/collect-release-apks.sh", "scripts/release*.sh", "scripts/wait-for-rekor.sh",
    "scripts/app-changed.py", "scripts/restart-unstarted-jobs.py", "scripts/pr-already-tested.sh",
    "scripts/refresh-verification-metadata.sh",
    "scripts/secret-scan.sh", "scripts/gen_logo.py", "scripts/generate-unicode-width.py",
]
DEVICE_TESTS = "app/src/androidTest/**"
APP_TESTS = ["app/src/test/**", "app/src/testOpenSource/**", "app/src/testPlayStore/**"]
# Unit tests that read a file outside the app's own sources: when only such files changed, only
# their readers run. scripts/test-already-passed.py finds readers missing here.
READERS = {
    "README.md": ["ReadmeSchemaVersionTest", "ToolsPathTextRobolectricTest"],
    DEVICE_TESTS: ["E2eScreenshotBlockStaysSharedTest", "TerminalNavigationRobolectricTest"],
    "scripts/test-hosts/**": ["ComposeLargeStackFixtureTest"],
}
REPEATS = "Repeat changed tests on one processor"
# The check names it reports under, one per machine (android-pr-check.yml, repeat-one-cpu).
REPEAT_PARTS = [f"{REPEATS} {part}/3" for part in (1, 2, 3)]
MIGRATIONS = "Validate Room migrations"
IOS = "iOS build and tests"
# How many of the pull request's own commits to ask GitHub about, newest first.
LOOK_BACK = 30


def gate_parts():
    """The parts of the test gate: check name to Gradle tasks."""
    text = (scope.ROOT / ".github/workflows/test-gate.yml").read_text()
    parts = re.findall(r"^          - name: (.+)\n            tasks: (.+)$", text, re.M)
    return {f"Tests / {name}": tasks for name, tasks in parts}


def unrelated_to(check, tasks=""):
    """The globs of files that cannot change [check]'s result."""
    if check == REPEATS or "testShard" in tasks:
        return UNRELATED
    if check == MIGRATIONS:
        # The E2e suites compile into the same test app; CodeQL's job compiles them on every change.
        return UNRELATED + APP_TESTS + ["app/src/androidTest/java/**/E2e*.kt"]
    if check == IOS:
        # The iOS app carries Android's own fonts (iosApp/project.yml) and texts (shared/build.gradle.kts).
        carried = ["!app/src/main/res/values/strings.xml"]
        return UNRELATED + ["!iosApp/**", "!scripts/test-tunnel.sh", "app/**", *carried, "benchmark/**"]
    # Lint, which leaves test code out (app/build.gradle.kts, ignoreTestSources).
    return UNRELATED + APP_TESTS + [DEVICE_TESTS]


def related(paths, globs):
    """The paths [globs] do not take out; "!glob" puts files back in."""
    return sorted(set(paths) - set(scope.selected(paths, globs)))


def differing_paths(old, new):
    return scope.git("diff", "--name-only", "--no-renames", "-z", old, new).split("\0")[:-1]


def test_class(path, old, new):
    """The class of a test file whose change can only change its own result, or None."""
    name = pathlib.PurePosixPath(path).stem
    dotted = path.removeprefix(UNIT_TESTS).removesuffix(".kt").replace("/", ".")
    if not path.endswith("Test.kt") or not re.fullmatch(r"\w+(\.\w+)+", dotted, re.A):
        return None
    text = scope.git("show", f"{new}:{path}", check=False)
    package = re.search(r"^package ([\w.]+)$", text, re.M)
    if "@Test" not in text or not package or f"{package.group(1)}.{name}" != dotted:
        return None
    # Whatever else the file declares must be private to it: another file could use it.
    declared = re.findall(
        r"^((?:@[\w.]+(?:\(.*?\))? )*(?:[a-z]+ )*?)(?:fun|val|var|class|object|interface|typealias)\b(?: <[^>]*>)?\s+([\w.`]+)",
        text, re.M)
    if [n for m, n in declared if "private" not in m.split()] != [name]:
        return None
    users = scope.git("grep", "-lw", "-e", name, new, "--", "app/src/test", "app/src/testOpenSource",
                      "app/src/testPlayStore", check=False).split()
    return dotted if users == [f"{new}:{path}"] else None


def only_these(paths, old, new):
    """The test classes to run when nothing but [paths] changed, or None for all of them."""
    classes = set()
    for path in paths:
        reader = next((r for g, r in READERS.items() if scope.matches(path, [g])), None)
        if reader:
            classes |= {f"com.jetsetslow.omniterm.{r}" for r in reader}
        elif path.startswith(UNIT_TESTS) and (found := test_class(path, old, new)):
            classes.add(found)
        else:
            return None
    return sorted(classes)


def passed_checks(sha):
    """The checks GitHub Actions reported as passed on [sha]; None when GitHub gives no answer.
    Passed: at least one success under that name, and nothing but success and the skipped twin
    that reports for changes with nothing to build."""
    repo = os.environ["GITHUB_REPOSITORY"]
    answer = subprocess.run(
        [os.environ.get("OMNITERM_GH", "gh"), "api", "--paginate",
         f"repos/{repo}/commits/{sha}/check-runs?filter=latest&per_page=100", "--jq",
         '.check_runs[] | select(.app.slug == "github-actions") | [.name, (.conclusion // "running")] | @tsv'],
        capture_output=True, text=True)
    if answer.returncode != 0:
        return None
    results = {}
    for line in answer.stdout.splitlines():
        name, _, conclusion = line.rpartition("\t")
        results.setdefault(name, set()).add(conclusion)
    return {n for n, r in results.items() if "success" in r and r <= {"success", "skipped"}}


def covered(check, results):
    """Whether [check] is among the passed checks [results], in every part it reports in."""
    return set(REPEAT_PARTS if check == REPEATS else [check]) <= results


def in_part(name, tasks):
    """Whether test class [name] belongs to the part of the tests that [tasks] runs, by the rule of
    app/build.gradle.kts (omniterm.testShard)."""
    part, parts = map(int, re.search(r"testShard=(\d+)/(\d+)", tasks).groups())
    return zlib.crc32(name.replace(".", "/").encode()) % parts == part - 1


def plan(merge):
    """(passed, only, repeat_base) for the pull request whose merge into main is commit [merge]."""
    parts = gate_parts()
    if not parts:
        raise ValueError("test-gate.yml names no parts")
    merge, base, head = (scope.git("rev-parse", "--verify", f"{merge}{of}^{{commit}}").strip() for of in ("", "^1", "^2"))
    # main passed every required check, whatever the branch looks like. The branch's own commits
    # were tested merged into the main of their day: on the same files as now only if they, and
    # the branch today, hold main's newest commit.
    earlier = []
    if scope.git("merge-base", base, head).strip() == base:
        earlier = scope.git("rev-list", "--ancestry-path", f"--max-count={LOOK_BACK + 1}", f"{base}..{head}").split()
        earlier.remove(head)
    else:
        print("The branch does not hold main's newest commit: its earlier results do not count", file=sys.stderr)
    # The iOS check is not required, so main says nothing about it.
    results = {base: {*parts, *REPEAT_PARTS, MIGRATIONS}}
    changed = {}
    passed, only, repeat_base = [], {}, base
    for check, tasks in {**parts, REPEATS: "", MIGRATIONS: "", IOS: ""}.items():
        runs_tests = "testShard" in tasks or check == REPEATS
        for sha in earlier + [base]:
            if sha not in results:
                results[sha] = passed_checks(sha)
                if results[sha] is None:
                    print(f"GitHub did not give the checks of {sha}", file=sys.stderr)
                    results[sha] = set()
            if not covered(check, results[sha]):
                continue
            if sha not in changed:
                changed[sha] = differing_paths(sha, merge)
            left = related(changed[sha], unrelated_to(check, tasks))
            if runs_tests:
                left = sorted(set(left) | {p for p in changed[sha] if scope.matches(p, list(READERS))})
            if not left:
                passed.append(check)
                print(f"{check}: passed on {sha[:12]}, and nothing it covers has changed since", file=sys.stderr)
                break
            narrow = only_these(left, sha, merge) if runs_tests else None
            if narrow and check == REPEATS:
                repeat_base = sha
                print(f"{check}: only the classes changed since {sha[:12]}", file=sys.stderr)
                break
            if narrow:
                mine = [name for name in narrow if in_part(name, tasks)]
                if mine:
                    only[check] = " ".join(mine)
                else:
                    passed.append(check)
                print(f"{check}: passed on {sha[:12]}; since then only {only.get(check, 'classes of other parts')}", file=sys.stderr)
                break
        else:
            print(f"{check}: runs in full", file=sys.stderr)
    return passed, only, repeat_base


def main():
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    sub = parser.add_subparsers(dest="command", required=True)
    p = sub.add_parser("plan")
    p.add_argument("merge", nargs="?", default="HEAD")
    p = sub.add_parser("checks")
    p.add_argument("sha")
    args = parser.parse_args()
    if args.command == "checks":
        names = passed_checks(args.sha)
        if names is None:
            sys.exit(f"already-passed: GitHub did not give the checks of {args.sha}")
        print("\n".join(sorted(names)))
        return
    try:
        passed, only, repeat_base = plan(args.merge)
    except (Exception, SystemExit) as problem:  # scope.git exits on a failed git command
        print(f"Running every check: {problem}", file=sys.stderr)
        passed, only = [], {}
        repeat_base = scope.git("rev-parse", "--verify", "--quiet", f"{args.merge}^1", check=False).strip()
    print(f"passed={json.dumps(passed)}")
    print(f"only={json.dumps(only)}")
    print(f"repeat_base={repeat_base}")


if __name__ == "__main__":
    main()
