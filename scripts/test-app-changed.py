#!/usr/bin/env python3
"""Tests for scripts/app-changed.py: when main's automatic prerelease is skipped, on a made-up
repository with a stand-in for gh, and that its list still fits this repository."""
import importlib.util
import json
import os
import pathlib
import re
import subprocess
import sys
import tempfile

ROOT = pathlib.Path(__file__).resolve().parent.parent
SCRIPT = ROOT / "scripts/app-changed.py"
spec = importlib.util.spec_from_file_location("app_changed", SCRIPT)
app = importlib.util.module_from_spec(spec)
spec.loader.exec_module(app)
failures = []


def check(ok, what):
    if not ok:
        failures.append(what)


# --- the list against this repository --------------------------------------------------------------
tracked = app.git("-C", str(ROOT), "ls-files", "-z").split("\0")[:-1]
left_out = set(app.scope.selected(tracked, app.NOT_IN_APP))


def uses(text):
    """The scripts and .github files, other workflows aside, that a file names outside its comments."""
    text = re.sub(r'""".*?"""', "", text, flags=re.S)
    code = "\n".join(line for line in text.splitlines() if not line.lstrip().startswith(("#", "//")))
    return {p for p in tracked if p.startswith(("scripts/", ".github/")) and "/workflows/" not in p
            # A script may be named without its folder ("$HERE/x.sh"), a file further down may not.
            and re.search(rf"(?<![\w-]){re.escape(p.removeprefix('scripts/'))}(?![\w-])", code)}


# Whatever builds the app counts, and so does what that uses in turn. The steps that only check or
# publish a release do not, nor does the question itself.
start = [p for p in tracked if p.endswith(".gradle.kts") and not p.startswith(".github/")]
start += ["scripts/build-tunnel.sh", "scripts/release-version.sh", "scripts/gradle-with-offline-fallback.sh"]
seen, waiting = set(), list(start)
while waiting:
    path = waiting.pop()
    if path in seen:
        continue
    seen.add(path)
    waiting += [p for p in uses((ROOT / path).read_text())
                if not p.startswith("scripts/test-") and p != "scripts/app-changed.py"]
for path in sorted(seen & left_out):
    check(False, f"the build uses {path}, which NOT_IN_APP leaves out")
for path in ("app/src/main/AndroidManifest.xml", "app/build.gradle.kts", "app/proguard-rules.pro", "build.gradle.kts",
             "gradle/libs.versions.toml", "gradle.properties", "settings.gradle.kts", "tunnel/go.mod",
             "shared/build.gradle.kts", "scripts/build-tunnel.sh", "scripts/release-version.sh"):
    check(path in tracked and path not in left_out, f"{path} must count as part of the app")
for path in (".github/workflows/android-release.yml", ".github/actions/setup-android-gradle/action.yml",
             "scripts/wait-for-rekor.sh", "scripts/verify-release-apks.py"):
    check(path in left_out, f"{path} only checks or publishes, so it must not publish the same app again")
check(any(p.startswith("app/src/main/") for p in tracked)
      and not any(p.startswith(("app/src/main/", "app/src/openSource", "app/src/playStore", "shared/src/commonMain/"))
                  for p in left_out), "the app's own sources must count")
gradle = (ROOT / app.BUILD_FILE).read_text()
removed = "".join(m.group(0) for m in app.CHECKS_ONLY.finditer(gradle) if not m.group(0).lstrip().startswith("//"))
check("  lint {\n" in removed and "  testOptions {" in removed and "maxParallelForks" in removed,
      "CHECKS_ONLY no longer finds the lint and test settings of app/build.gradle.kts")
kept = app.CHECKS_ONLY.sub("", gradle)
for word in ("versionCode = versionCodeValue", "buildTypes {", "proguardFiles(", "signingConfigs {", "splits {",
             "val goTunnelAar", "dependencies {", 'implementation(project(":shared"))'):
    check(word in gradle and word in kept, f"CHECKS_ONLY takes out '{word}', which shapes the app")

# --- on a made-up repository -----------------------------------------------------------------------
with tempfile.TemporaryDirectory() as folder:
    work = pathlib.Path(folder)
    repo = work / "repo"
    repo.mkdir()
    (work / "bin").mkdir()
    fake = work / "bin/gh"
    fake.write_text('#!/bin/sh\n[ -f "$RELEASES" ] || exit 1\n'
                    'while [ "$1" != --jq ]; do shift; done\nexec jq -r "$2" "$RELEASES"\n')
    fake.chmod(0o755)
    env = {"PATH": f"{work / 'bin'}:{os.environ['PATH']}", "HOME": folder, "GH_REPO": "o/r", "RELEASES": str(work / "releases"),
           "GIT_CONFIG_GLOBAL": os.devnull, "GIT_CONFIG_NOSYSTEM": "1",
           **{f"GIT_{who}_{what}": "t@example.invalid" for who in ("AUTHOR", "COMMITTER") for what in ("NAME", "EMAIL")}}

    def git(*args):
        return subprocess.run(["git", *args], cwd=repo, env=env, check=True, capture_output=True, text=True).stdout.strip()

    def commit(**files):
        for path, text in files.items():
            target = repo / path
            target.parent.mkdir(parents=True, exist_ok=True)
            target.write_text(text)
        git("add", ".")
        git("commit", "-q", "--allow-empty", "-m", "c")
        return git("rev-parse", "HEAD")

    def released(*lines):
        (work / "releases").write_text(json.dumps([
            {"draft": day is None, "published_at": day and f"2026-01-0{day}T00:00:00Z", "tag_name": tag} for day, tag in lines]))

    def expect(answer, commit_id, what, why=""):
        done = subprocess.run([sys.executable, "-I", "-B", str(SCRIPT), commit_id], cwd=repo, env=env,
                              capture_output=True, text=True)
        check(done.returncode == 0 and done.stdout == f"app={answer}\n" and why in done.stderr,
              f"{what}: expected app={answer} {why!r}, got {done.returncode} {done.stdout!r} {done.stderr!r}")

    git("init", "-q", "-b", "main")
    build = "android {\n  lint {\n    disable += \"A\"\n  }\n  testOptions { unitTests { x = true } }\n  minSdk = 24\n}\n"
    source, kt = "app/src/main/A.kt", "app/src/test/ATest.kt"
    first = commit(**{app.BUILD_FILE: build, source: "one", kt: "one", "README.md": "one"})
    git("tag", "v1.0.0-main.1")
    released((1, "v1.0.0-main.1"))
    expect("false", first, "the released commit itself", "nothing in the app has changed since v1.0.0-main.1")
    checks = commit(**{kt: "two", "README.md": "two", "docs/x.md": "x", ".github/workflows/codeql.yml": "x",
                       ".github/workflows/android-release.yml": "x",
                       app.BUILD_FILE: build.replace('"A"\n', '"A"\n    // why\n    ignoreTestSources = true\n')})
    expect("false", checks, "documents, tests, a check's and the release's workflow and the lint settings")
    changed = commit(**{source: "two"})
    expect("true", changed, "a source file", f"changed since v1.0.0-main.1: {source}")
    after = commit(**{"docs/x.md": "y"})
    expect("true", after, "a document after an app change that was never published", source)
    git("tag", "v1.0.1-main.1", changed)
    released((None, "v1.0.1-main.1"), (1, "v1.0.0-main.1"))
    expect("true", after, "the same document while that change is only a draft", source)
    released((1, "v1.0.0-main.1"), (2, "v1.0.1-main.1"))
    expect("false", after, "the same document once that change is out", "v1.0.1-main.1")
    expect("true", first, "a commit older than the newest release", "not an earlier version")
    expect("true", commit(**{app.BUILD_FILE: build.replace("24", "26")}), "a setting of the app in the build file", app.BUILD_FILE)
    expect("true", commit(**{"new-folder/x": "x"}), "a file nobody has listed", "new-folder/x")
    git("rm", "-q", source)
    expect("true", commit(), "a deleted source file", source)
    released((3, "v9.9.9-main.1"))
    expect("true", after, "a release whose tag is missing", "could not compare")
    released()
    expect("true", after, "no release yet", "could not compare")
    (work / "releases").unlink()
    expect("true", after, "no answer from GitHub", "could not compare")

for failure in failures:
    print(f"test-app-changed: {failure}", file=sys.stderr)
sys.exit(1 if failures else 0)
