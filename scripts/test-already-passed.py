#!/usr/bin/env python3
"""Tests scripts/already-passed.py: what it leaves out on made-up pull requests with a stand-in for
gh, and that its lists still fit this repository."""
import importlib.util
import json
import os
import pathlib
import re
import shutil
import subprocess
import sys
import tempfile

ROOT = pathlib.Path(__file__).resolve().parent.parent
spec = importlib.util.spec_from_file_location("already_passed", ROOT / "scripts/already-passed.py")
lookup = importlib.util.module_from_spec(spec)
spec.loader.exec_module(lookup)
scope = lookup.scope
failures = []


def check(ok, what):
    if not ok:
        failures.append(what)


# --- the lists against this repository -------------------------------------------------------------
tracked = scope.git("ls-files", "-z").split("\0")[:-1]
unrelated = set(scope.selected(tracked, lookup.UNRELATED))
unrelated_to_ios = set(scope.selected(tracked, lookup.unrelated_to(lookup.IOS)))
pr_check = (ROOT / ".github/workflows/android-pr-check.yml").read_text()


def job(name):
    found = re.search(rf"^  {name}:\n(?:(?:    .*|\s*#.*)?\n)*", pr_check, re.M)
    check(found, f"android-pr-check.yml has no job {name}")
    return found.group(0) if found else ""


def code_of(text):
    return "\n".join(line for line in text.splitlines() if not line.lstrip().startswith(("#", "//", "*", "/*")))


# Whatever the covered checks run must not call a file that is said not to matter to them.
runs = {f"job {name}": job(name) for name in ("repeat-one-cpu", "migration-test")}
for path in tracked:
    if path in (".github/workflows/test-gate.yml", ".github/workflows/ios-pr-check.yml") \
            or path.startswith(".github/actions/") or path.endswith(".gradle.kts") \
            or (path.startswith("scripts/") and path not in unrelated and path != "scripts/already-passed.py"
                and pathlib.Path(path).suffix in (".sh", ".py")):
        runs[path] = (ROOT / path).read_text()
for path in sorted(unrelated):
    if path.startswith("scripts/") and not path.startswith(("scripts/test-hosts/", "scripts/os-lab/")):
        for where, text in runs.items():
            if where.endswith("/ios-pr-check.yml") and path not in unrelated_to_ios:
                continue
            # change-scope.py holds the names of the device scripts for the local gate only.
            if where != "scripts/change-scope.py" and re.search(rf"(?<![\w-]){re.escape(pathlib.Path(path).name)}", code_of(text)):
                check(False, f"{where} uses {path}, which UNRELATED says no check reads")

# Unit tests that read a file outside the app's sources must be listed as its readers.
OUTSIDE = re.compile(r'"(?!/)[^"\n]*(README\.md|androidTest|scripts/|docs/|iosApp|assets/logo|CHANGELOG|LICENSE)[^"\n]*"')
sources = {p: (ROOT / p).read_text() for p in tracked if p.startswith("app/src/test") and p.endswith(".kt")}
listed = {name for names in lookup.READERS.values() for name in names}
classes = {pathlib.Path(p).stem for p in sources}
for name in sorted(listed - classes):
    check(False, f"READERS names {name}, which is no test")
for path, text in sources.items():
    if "assumeTrue(\"opt in with " in text:
        continue  # a live test: never runs in these checks
    if not (OUTSIDE.search(code_of(text)) and re.search(r"\b(File|Path|Paths|Files|readText|repoFile)\b", text)):
        continue
    name = pathlib.Path(path).stem
    users = {name} if "@Test" in text else {
        pathlib.Path(p).stem for p, other in sources.items() if p != path and re.search(rf"\b{name}\b", other)}
    for user in sorted(users - listed):
        check(False, f"{user} reads {OUTSIDE.search(code_of(text)).group(0)} but is not in READERS")

check(re.search(r"^        part: \[1/3, 2/3, 3/3\]$", job("repeat-one-cpu"), re.M) and len(lookup.REPEAT_PARTS) == 3,
      "REPEAT_PARTS does not match the parts of repeat-one-cpu")
check(f"    name: {lookup.REPEATS} ${{{{ matrix.part }}}}\n" in job("repeat-one-cpu"), "repeat-one-cpu reports under another name")
check(f"    name: {lookup.MIGRATIONS}\n" in job("migration-test"), "migration-test reports under another name")
check(f"    name: {lookup.IOS}\n" in (ROOT / ".github/workflows/ios-pr-check.yml").read_text(), "the iOS job reports under another name")
build = (ROOT / "app/build.gradle.kts").read_text()
check("update(file.path.removeSuffix(\".class\").substringBefore('$').toByteArray())\n        value % parts != part - 1\n" in build,
      "app/build.gradle.kts shares the tests out by another rule than in_part")
check(re.search(r"^    ignoreTestSources = true$", build, re.M), "lint reads the tests, which the lookup says it does not")

# --- made-up pull requests -------------------------------------------------------------------------
PKG = "app/src/test/java/com/jetsetslow/omniterm/"


def test_source(name, body="1", package="com.jetsetslow.omniterm"):
    return f"package {package}\n\nclass {name} {{\n    @Test fun works() = check({body})\n}}\n"


FILES = {
    "app/src/main/java/App.kt": "val app = 1\n",
    "shared/src/androidMain/res/font/face.ttf": "face\n",
    "app/src/main/res/values/strings.xml": "<resources/>\n",
    "app/src/androidTest/java/com/jetsetslow/omniterm/E2eThingTest.kt": "class E2eThingTest\n",
    "app/src/androidTest/java/com/jetsetslow/omniterm/MigrationTest.kt": "class MigrationTest\n",
    "iosApp/App.swift": "// app\n", "shared/build.gradle.kts": "// shared\n", "docs/guide.md": "guide\n", "README.md": "readme\n",
    PKG + "OneTest.kt": test_source("OneTest"), PKG + "TwoTest.kt": test_source("TwoTest"),
    PKG + "Helper.kt": "package com.jetsetslow.omniterm\n\ninternal fun helper() = 1\n",
    PKG + "SharedTest.kt": test_source("SharedTest") + "\ninternal fun sharedByOthers() = 1\n",
    PKG + "BaseTest.kt": "package com.jetsetslow.omniterm\n\nopen class BaseTest {\n    @Test fun works() = Unit\n}\n",
    PKG + "ChildTest.kt": "package com.jetsetslow.omniterm\n\nclass ChildTest : BaseTest()\n",
}
work = pathlib.Path(tempfile.mkdtemp())
repo = work / "repo"
env = {**os.environ, "GIT_CONFIG_GLOBAL": "/dev/null", "GIT_CONFIG_SYSTEM": "/dev/null", "GITHUB_REPOSITORY": "o/r",
       "OMNITERM_GH": str(work / "gh"), "ANSWERS": str(work / "answers")}
for who in ("AUTHOR", "COMMITTER"):
    env |= {f"GIT_{who}_NAME": "test", f"GIT_{who}_EMAIL": "test@example.invalid"}


def git(*args):
    return subprocess.run(["git", "-C", repo, *args], env=env, check=True, capture_output=True, text=True).stdout.strip()


def commit(changes):
    for path, text in changes.items():
        target = repo / path
        if text is None:
            target.unlink()
        else:
            target.parent.mkdir(parents=True, exist_ok=True)
            target.write_text(text)
    git("add", "-A")
    git("commit", "-qm", "change")
    return git("rev-parse", "HEAD")


def answer(sha, results):
    rows = [{"name": n, "conclusion": c, "app": {"slug": app}} for n, c, app in results]
    (work / "answers" / sha).write_text(json.dumps({"check_runs": rows}))


def plan(ref=None):
    """What the lookup says for the branch as it stands, merged into main as GitHub does it."""
    git("checkout", "-q", "--detach", "main")
    git("merge", "-q", "--no-ff", "-m", "merge", "branch")
    out = subprocess.run([sys.executable, "-I", "-B", repo / "scripts/already-passed.py", "plan", *([ref] if ref else [])],
                         cwd=repo, env=env, capture_output=True, text=True)
    git("checkout", "-q", "branch")
    check(out.returncode == 0, f"the lookup failed: {out.stderr}")
    said = dict(line.split("=", 1) for line in out.stdout.splitlines())
    check(sorted(said) == ["only", "passed", "repeat_base"], f"the lookup printed {out.stdout!r}")
    return set(json.loads(said["passed"])), json.loads(said["only"]), said["repeat_base"]


gate = lookup.gate_parts()
SHARDS = [n for n, t in gate.items() if "testShard" in t]
LINTS = [n for n in gate if n not in SHARDS]
EVERY = [*gate, *lookup.REPEAT_PARTS, lookup.MIGRATIONS, lookup.IOS]
ALL = {*gate, lookup.REPEATS, lookup.MIGRATIONS, lookup.IOS}
GREEN = [(n, "success", "github-actions") for n in EVERY]


def narrowed(*names):
    """(parts with nothing to run, what the others run) when only these test classes changed."""
    only = {n: " ".join(f"com.jetsetslow.omniterm.{c}" for c in sorted(names)
                        if lookup.in_part(f"com.jetsetslow.omniterm.{c}", gate[n])) for n in SHARDS}
    return {n for n, c in only.items() if not c}, {n: c for n, c in only.items() if c}


try:
    (work / "answers").mkdir()
    (work / "gh").write_text('#!/usr/bin/env bash\nset -euo pipefail\nfor a in "$@"; do case "$a" in repos/*) p="$a" ;; esac; done\n'
                             'p="${p#repos/o/r/commits/}"; jq -r "${!#}" "$ANSWERS/${p%%/*}"\n')
    (work / "gh").chmod(0o755)
    repo.mkdir()
    for path in ("scripts/already-passed.py", "scripts/change-scope.py", ".github/workflows/test-gate.yml"):
        (repo / path).parent.mkdir(parents=True, exist_ok=True)
        shutil.copy(ROOT / path, repo / path)
    git("init", "-q", "-b", "main")
    main = commit(FILES)

    def case(what, changes, passed, only=None, repeats_from=None, results=GREEN, first=None):
        """A pull request whose first commit changes the app and gets [results]; then [changes]."""
        git("checkout", "-q", "-B", "branch", "main")
        tested = commit(first or {"app/src/main/java/App.kt": "val app = 2\n"})
        if results is None:
            (work / "answers" / tested).unlink(missing_ok=True)
        else:
            answer(tested, results)
        commit(changes)
        got = plan()
        want = (set(passed), only or {}, {"main": main, "tested": tested}[repeats_from or "main"])
        check(got == want, f"{what}:\n  got    {got}\n  wanted {want}")

    idle, few = narrowed("OneTest")
    idle2, few2 = narrowed("OneTest", "TwoTest")
    rest = {*LINTS, lookup.MIGRATIONS, lookup.IOS}
    case("documents only", {"docs/guide.md": "new\n"}, ALL)
    case("one test class", {PKG + "OneTest.kt": test_source("OneTest", "2")}, rest | idle, few, "tested")
    case("two test classes", {PKG + "OneTest.kt": test_source("OneTest", "2"), PKG + "TwoTest.kt": test_source("TwoTest", "2")},
         rest | idle2, few2, "tested")
    case("the app", {"app/src/main/java/App.kt": "val app = 3\n"}, {lookup.IOS})
    case("a font both apps carry", {"shared/src/androidMain/res/font/face.ttf": "new\n"}, [])
    case("the texts both apps carry", {"app/src/main/res/values/strings.xml": "<resources></resources>\n"}, [])
    case("a shared build file", {"shared/build.gradle.kts": "// new\n"}, [])
    case("a new folder", {"new/file.txt": "new\n"}, [])
    case("a workflow", {".github/workflows/other.yml": "name: other\n"}, [])
    case("the lookup itself", {"scripts/change-scope.py": (ROOT / "scripts/change-scope.py").read_text() + "\n"}, [])
    case("the iOS app", {"iosApp/App.swift": "// new\n"}, ALL - {lookup.IOS})
    case("a test helper", {PKG + "Helper.kt": FILES[PKG + "Helper.kt"].replace("1", "2")}, rest)
    case("a test file others use", {PKG + "SharedTest.kt": FILES[PKG + "SharedTest.kt"].replace("= 1", "= 2")}, rest)
    case("a test class others extend", {PKG + "BaseTest.kt": FILES[PKG + "BaseTest.kt"] + "// new\n"}, rest)
    case("a deleted test", {PKG + "TwoTest.kt": None}, rest)
    case("a class in the wrong package", {PKG + "OneTest.kt": test_source("OneTest", "2", "com.example")}, rest)
    device = narrowed(*lookup.READERS[lookup.DEVICE_TESTS])
    case("a device suite", {"app/src/androidTest/java/com/jetsetslow/omniterm/E2eThingTest.kt": "class E2eThingTest // new\n"},
         rest | device[0], device[1], "tested")
    case("a migration test", {"app/src/androidTest/java/com/jetsetslow/omniterm/MigrationTest.kt": "class MigrationTest // new\n"},
         (rest - {lookup.MIGRATIONS}) | device[0], device[1], "tested")
    readme = narrowed(*lookup.READERS["README.md"])
    case("the README", {"README.md": "new\n"}, rest | readme[0], readme[1], "tested")

    # What counts as passed. The document change after it touches nothing any check covers.
    docs = {"docs/guide.md": "new\n"}
    case("no answer from GitHub", docs, [], results=None)
    case("nothing ran", docs, [], results=[])
    for bad in ("failure", "cancelled", "timed_out", None):
        case(f"a part ended {bad}", docs, ALL - {SHARDS[1]}, results=[r for r in GREEN if r[0] != SHARDS[1]] + [(SHARDS[1], bad, "github-actions")])
    case("a skipped twin beside the success", docs, ALL, results=GREEN + [(lookup.MIGRATIONS, "skipped", "github-actions")])
    case("only skipped", docs, ALL - {lookup.MIGRATIONS},
         results=[r for r in GREEN if r[0] != lookup.MIGRATIONS] + [(lookup.MIGRATIONS, "skipped", "github-actions")])
    case("reported by another app", docs, ALL - {SHARDS[0]}, results=[r for r in GREEN if r[0] != SHARDS[0]] + [(SHARDS[0], "success", "other")])
    case("one repeat part failed", docs, ALL - {lookup.REPEATS},
         results=[r for r in GREEN if r[0] != lookup.REPEAT_PARTS[2]] + [(lookup.REPEAT_PARTS[2], "failure", "github-actions")])

    # Against main: a branch that changes nothing a check covers, and says nothing itself.
    case("documents only, straight from main", docs, ALL - {lookup.IOS}, results=[], first={"docs/other.md": "new\n"})

    # A class that failed in its own part runs again there, however the later commits look.
    git("checkout", "-q", "-B", "branch", "main")
    one = commit({"app/src/main/java/App.kt": "val app = 2\n"})
    answer(one, GREEN)
    two = commit({PKG + "OneTest.kt": test_source("OneTest", "2")})
    answer(two, [(n, "failure" if n in few else c, a) for n, c, a in GREEN])
    commit(docs)
    check(plan()[:2] == (rest | {lookup.REPEATS} | idle, few), f"a failed class is not run again: {plan()}")

    # A failure stopped the checks after it: they never ran on these files, so they run now, although
    # they passed on the commit before. The same when a newer push cancelled them.
    held_up = {SHARDS[2], LINTS[0], lookup.MIGRATIONS, lookup.REPEATS}
    for stopped in ("skipped", "cancelled", "absent"):
        git("checkout", "-q", "-B", "branch", "main")
        answer(commit({"app/src/main/java/App.kt": "val app = 2\n"}), GREEN)
        answer(commit({"app/src/main/java/App.kt": f"val app = 3 // {stopped}\n"}),
               [(n, "failure" if n == SHARDS[1] else stopped if n in held_up or n in lookup.REPEAT_PARTS else c, a)
                for n, c, a in GREEN if not (stopped == "absent" and (n in held_up or n in lookup.REPEAT_PARTS))])
        commit(docs)
        got = plan()
        check(got == (ALL - held_up - {SHARDS[1]}, {}, main), f"checks {stopped} after a failure do not all run: {got}")

    # main moved on: the branch's own results were for other files.
    git("checkout", "-q", "-B", "branch", "main")
    answer(commit({"app/src/main/java/App.kt": "val app = 2\n"}), GREEN)
    commit(docs)
    git("checkout", "-q", "main")
    commit({"app/src/main/java/Other.kt": "val other = 1\n"})
    check(plan()[0] == set(), f"a branch behind main reuses its results: {plan()}")
    git("reset", "-q", "--hard")
    check(plan("no-such-commit")[:2] == (set(), {}), "an unknown commit does not run everything")
finally:
    shutil.rmtree(work)

for failure in failures:
    print(f"test-already-passed: {failure}", file=sys.stderr)
if failures:
    sys.exit(1)
print("already-passed checks passed.")
