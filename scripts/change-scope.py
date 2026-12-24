#!/usr/bin/env python3
"""What a change touches, for the push gate (scripts/local-pr-check.sh) and scripts/device-sweep.sh.

  change-scope.py paths [--base REF]
      the paths this branch changes from the merge base with REF (default origin/main), committed,
      staged, unstaged and untracked (not ignored), deleted ones included.
  change-scope.py suites [--base REF] [--state DIR] [--area A]... [--suite S]... [--all] [--explain]
      the device suites those paths need, from scripts/device-suites.toml, one per line as
      name<TAB>run<TAB>lab_host<TAB>tunnel_library<TAB>fixtures<TAB>arguments ("-" when empty), as
      device-sweep.sh runs them: suites that need no lab host first, then the Access fixture
      library's, then script suites (run is then the script's path, scripts/...sh). --area,
      --suite and --all choose instead of the paths. With --state, a suite that has
      passed since is left out unless a path it covers, or the build, changed after that pass.
  change-scope.py step decide|record <step> --state DIR [--base REF] [--fresh] -- <glob>...
      whether a gate step's inputs (the files the globs match; "!glob" leaves files out) changed
      since the step last passed here, or differ from the merge base at all: prints
      "run<TAB>why" or "skip<TAB>why". record notes that the step passed on the current files.
  change-scope.py step record-suites --state DIR <suite>...
      notes that these suites passed on the current files.
  change-scope.py snapshot FILE
      writes every file's blob ID now to FILE. With OMNITERM_GATE_SNAPSHOT=FILE, the commands above
      use it instead of the files as they are, so a gate records what it checked at its start even
      if a file is edited while it runs.
  change-scope.py setup-failures
      the output lines that mean the device, not the app, failed a suite (device-sweep.sh reruns
      such a suite once, labelled).
  change-scope.py expired <suite>...
      the short-lived fixture credentials (short_lived in the map) those suites take that end before
      they could finish (their seconds and a build margin from now), one per line as
      arg<TAB>renew command<TAB>when it ends (local time, "missing" or "unreadable").
      device-sweep.sh does not run a suite that takes one. Prints no credential.
  change-scope.py check
      the map's own consistency: every suite's class and opt-ins exist, every fixture name is one
      scripts/test-hosts.sh fills in, every area and suite named is defined, and the libraries it
      calls test or build tools are exactly those .github/dependabot.yml puts in a tooling group.

The state (DIR, under .git, never committed) holds each step's and suite's last pass: the commit,
the time and every file's Git blob ID at that moment, so a later run can say what changed since.
"""
import argparse
import base64
import datetime
import fnmatch
import hashlib
import json
import os
import pathlib
import re
import subprocess
import sys
import tomllib

ROOT = pathlib.Path(__file__).resolve().parent.parent
MAP = ROOT / "scripts/device-suites.toml"
ANDROID_TEST = "app/src/androidTest/java/com/jetsetslow/omniterm/"
CATALOG = "gradle/libs.versions.toml"
# Whatever builds the app: a change here reruns every step and suite that builds or installs it.
BUILD_LOGIC = [
    "gradle/**", "*.gradle.kts", "**/*.gradle.kts", "gradle.properties", "gradlew", "gradlew.bat",
    "app/proguard-rules.pro", "tunnel/go.mod", "tunnel/go.sum",
]
# E2e*Test classes no suite runs, on purpose: E2eLabSeedTest seeds a physical lab by hand.
UNMAPPED_E2E_TESTS = {"E2eLabSeedTest"}
# Whatever selects and runs the suites: a change here after a suite passed invalidates that
# pass (its definition may be what changed), like BUILD_LOGIC does for the build itself.
HARNESS_LOGIC = [
    "scripts/device-suites.toml", "scripts/change-scope.py", "scripts/test-hosts.sh",
    "scripts/device-sweep.sh",
    ANDROID_TEST + "E2e*.kt", ANDROID_TEST + "E2e*.java",
    ANDROID_TEST + "AutomationProbe.kt", ANDROID_TEST + "TunnelDeviceActions.kt",
]


def git(*args, check=True):
    result = subprocess.run(["git", *args], cwd=ROOT, capture_output=True, text=True)
    if check and result.returncode != 0:
        sys.exit(f"change-scope: git {' '.join(args)}: {result.stderr.strip()}")
    return result.stdout


def glob_regex(pattern):
    """A glob where * and ? stay inside one folder and ** crosses folders."""
    out, i = [], 0
    while i < len(pattern):
        if pattern.startswith("**/", i):
            out.append("(?:.*/)?")
            i += 3
        elif pattern.startswith("**", i):
            out.append(".*")
            i += 2
        elif pattern[i] == "*":
            out.append("[^/]*")
            i += 1
        elif pattern[i] == "?":
            out.append("[^/]")
            i += 1
        else:
            out.append(re.escape(pattern[i]))
            i += 1
    return re.compile("".join(out) + r"\Z")


def matches(path, patterns):
    return any(glob_regex(p).match(path) for p in patterns)


def selected(paths, globs):
    """The paths [globs] take in: any plain glob matches and no "!glob" does."""
    take = [g for g in globs if not g.startswith("!")]
    drop = [g[1:] for g in globs if g.startswith("!")]
    return sorted(p for p in paths if matches(p, take) and not matches(p, drop))


def merge_base(base):
    found = git("merge-base", base, "HEAD", check=False).strip()
    return found or git("rev-parse", "--verify", f"{base}^{{commit}}").strip()


def changed_paths(base):
    start = merge_base(base)
    paths = set(git("diff", "--name-only", "--no-renames", start, "HEAD").split())
    paths |= set(git("diff", "--name-only", "--no-renames", "HEAD").split())
    paths |= set(git("ls-files", "--others", "--exclude-standard").split())
    return sorted(paths), start


def manifest_now():
    """Every file the checkout holds (tracked or untracked, not ignored) and its blob ID."""
    snapshot = os.environ.get("OMNITERM_GATE_SNAPSHOT")
    if snapshot and pathlib.Path(snapshot).exists():
        return json.loads(pathlib.Path(snapshot).read_text())
    entries = {}
    for line in git("ls-files", "-s").splitlines():
        meta, path = line.split("\t", 1)
        entries[path] = meta.split()[1]
    deleted = set(git("ls-files", "-d").splitlines())
    for path in deleted:
        entries.pop(path, None)
    rehash = sorted(set(git("ls-files", "-m").splitlines()) - deleted)
    rehash += git("ls-files", "--others", "--exclude-standard").splitlines()
    if rehash:
        ids = subprocess.run(["git", "hash-object", "--stdin-paths"], cwd=ROOT, input="\n".join(rehash) + "\n",
                             capture_output=True, text=True, check=True).stdout.split()
        entries.update(zip(rehash, ids))
    return entries


def manifest_at(commit):
    entries = {}
    for line in git("ls-tree", "-r", "--full-tree", commit).splitlines():
        meta, path = line.split("\t", 1)
        entries[path] = meta.split()[2]
    return entries


def differing(a, b):
    return sorted(p for p in set(a) | set(b) if a.get(p) != b.get(p))


def digest(entries):
    return hashlib.sha256("".join(f"{entries[p]} {p}\n" for p in sorted(entries)).encode()).hexdigest()


class State:
    """Each step's and suite's last pass, with the files as they were then."""

    def __init__(self, directory):
        self.dir = pathlib.Path(directory)
        self.file = self.dir / "passes.json"
        self.passes = json.loads(self.file.read_text()) if self.file.exists() else {}

    def manifest(self, key):
        record = self.passes.get(key)
        if not record:
            return None
        path = self.dir / "manifests" / f"{record['manifest']}.json"
        return json.loads(path.read_text()) if path.exists() else None

    def record(self, keys, entries, inputs=None):
        (self.dir / "manifests").mkdir(parents=True, exist_ok=True)
        ident = digest(entries)
        (self.dir / "manifests" / f"{ident}.json").write_text(json.dumps(entries, sort_keys=True))
        commit = git("rev-parse", "HEAD").strip()
        when = datetime.datetime.now().astimezone().isoformat(timespec="seconds")
        for key in keys:
            self.passes[key] = {"manifest": ident, "commit": commit, "date": when,
                                "inputs": digest(inputs) if inputs is not None else ident}
        kept = {r["manifest"] for r in self.passes.values()}
        for old in (self.dir / "manifests").glob("*.json"):
            if old.stem not in kept:
                old.unlink()
        self.file.write_text(json.dumps(self.passes, indent=1, sort_keys=True) + "\n")

    def when(self, key):
        record = self.passes[key]
        return f"{record['commit'][:9]} at {record['date']}"


# The sweep's builds (the app, its tests, the Access fixture library) before the suites start.
BUILD_MARGIN_SECONDS = 15 * 60


def der(data, i=0):
    """One DER element at i: (tag, contents, index after it)."""
    tag, length = data[i], data[i + 1]
    i += 2
    if length & 0x80:
        size = length & 0x7F
        length = int.from_bytes(data[i:i + size], "big")
        i += size
    return tag, data[i:i + length], i + length


def nebula_not_after(pem):
    """A Nebula V2 certificate's NotAfter, in Unix seconds: [6] in the details ([0], its first element)."""
    body = base64.b64decode("".join(l for l in pem.splitlines() if l and not l.startswith("-----")))
    _, certificate, _ = der(body)
    _, details, _ = der(certificate)
    i = 0
    while i < len(details):
        tag, value, i = der(details, i)
        if tag == 0x86:
            return int.from_bytes(value, "big", signed=True)
    raise ValueError("a Nebula certificate without NotAfter")


def credential_end(entry):
    """When a short-lived fixture credential ends (Unix seconds), or None when it is missing."""
    kind, _, where = entry["expires"].partition(":")
    if kind == "env":
        env = ROOT / "scripts/test-hosts/.env"
        if not env.exists():
            return None
        for line in env.read_text().splitlines():
            name, _, value = line.partition("=")
            if name.strip() == where and value.strip().isdigit():
                return int(value.strip())
        # No recorded end counts as missing, never as the file's age: set_env rewrites .env
        # after minting, so mtime + lifetime can outlive the real key.
        return None
    if kind == "nebula":
        config = ROOT / where
        if not config.exists():
            return None
        pki = json.loads(config.read_text())["pki"]
        return min(nebula_not_after(pki[k]) for k in ("ca", "cert"))
    raise ValueError(f"short_lived {entry['arg']}: unknown expires kind {kind}")


def cmd_expired(names, now=None):
    config = load_map()
    suites = [config["suite"][n] for n in names]
    taken = {arg for s in suites for arg in s.get("args", [])}
    deadline = (now or datetime.datetime.now().timestamp()) + sum(s.get("seconds", 0) for s in suites) + BUILD_MARGIN_SECONDS
    for entry in config.get("short_lived", []):
        if entry["arg"] not in taken:
            continue
        try:
            end = credential_end(entry)
        except (ValueError, KeyError, IndexError, TypeError):  # json and base64 errors are ValueErrors
            print("\t".join([entry["arg"], entry["renew"], "unreadable"]))
            continue
        if end is None or end < deadline:
            when = "missing" if end is None else datetime.datetime.fromtimestamp(end).strftime("%Y-%m-%d %H:%M")
            print("\t".join([entry["arg"], entry["renew"], when]))


def load_map():
    return tomllib.loads(MAP.read_text())


def runner(suite):
    """What a suite runs: its instrumentation class (and #method), or the path of its script."""
    return suite.get("run") or suite["script"]


def test_class(suite):
    """The E2e class a suite is for: its `run`, or the one a script suite names as `test`; else None."""
    return suite.get("run", suite.get("test", "")).split("#")[0] or None


def catalog_coordinates(text):
    """{"group:name" or plugin id: version} from a version catalog."""
    if text is None:
        return {}
    data = tomllib.loads(text)
    versions = data.get("versions", {})

    def version(entry):
        if isinstance(entry, str):
            return entry.rsplit(":", 1)[-1]
        v = entry.get("version")
        if isinstance(v, dict):
            v = versions.get(v.get("ref"), v.get("ref"))
        return v

    found = {}
    for entry in data.get("libraries", {}).values():
        if isinstance(entry, str):
            coordinate = entry.rsplit(":", 1)[0]
        elif "module" in entry:
            coordinate = entry["module"]
        else:
            coordinate = f"{entry['group']}:{entry['name']}"
        found[coordinate] = version(entry)
    for entry in data.get("plugins", {}).values():
        if isinstance(entry, str):
            found[entry.split(":")[0]] = entry.split(":")[-1]
        else:
            found[entry["id"]] = version(entry)
    return found


def changed_libraries(start):
    old = git("show", f"{start}:{CATALOG}", check=False) or None
    new_path = ROOT / CATALOG
    new = new_path.read_text() if new_path.exists() else None
    before, after = catalog_coordinates(old), catalog_coordinates(new)
    return sorted(c for c in set(before) | set(after) if before.get(c) != after.get(c))


def areas_for(paths, libraries, config):
    """{area: [why...]} for changed paths and libraries."""
    found = {}

    def add(area, why):
        found.setdefault(area, []).append(why)

    runs = {name: test_class(suite) for name, suite in config["suite"].items()}
    scripts = {suite["script"]: name for name, suite in config["suite"].items() if "script" in suite}
    for path in paths:
        if path in scripts:
            add(f"suite:{scripts[path]}", path)
            continue
        if path.startswith(ANDROID_TEST) and pathlib.PurePath(path).name.startswith("E2e"):
            cls = pathlib.PurePath(path).stem
            own = [name for name, run in runs.items() if run == cls]
            for name in own:
                add(f"suite:{name}", path)
            if own:
                continue
        rule = next((r for r in config["rule"] if matches(path, r["paths"])), None)
        if rule is None:
            add("smoke", f"{path} (no rule)")
        for area in (rule or {}).get("areas", []):
            add(area, path)
    for library in libraries:
        rule = next((r for r in config["library"] if any(fnmatch.fnmatchcase(library, m) for m in r["match"])), None)
        if rule is None:
            add("smoke", f"{library} (no library rule)")
        for area in (rule or {}).get("areas", []):
            add(area, library)
    return found


def suites_for(found, config):
    names = []
    for area in found:
        members = [area[6:]] if area.startswith("suite:") else config["area"][area]["suites"]
        names += [n for n in members if n not in names]
    return names


def ordered(names, config):
    suites = config["suite"]

    def key(name):
        # A script may install the app again, which would drop the lab host: script suites go last.
        s = suites[name]
        group = 2 if "script" in s else 1 if s.get("tunnel_library") else 0
        return (group, 1 if s.get("lab_host") else 0, list(suites).index(name))

    return sorted(set(names), key=key)


def suite_line(name, config):
    s = config["suite"][name]
    # "-" for an empty field: a shell reading tab-separated fields merges empty ones away.
    return "\t".join([name, runner(s), "1" if s.get("lab_host") else "0", s.get("tunnel_library") or "-",
                      ",".join(s.get("fixtures", [])) or "-", " ".join(s["args"]) or "-"])


def cmd_suites(args):
    config = load_map()
    if args.all:
        names = list(config["suite"])
    elif args.area or args.suite:
        names = [n for a in args.area for n in config["area"][a]["suites"]] + list(args.suite)
        unknown = [n for n in names if n not in config["suite"]]
        if unknown:
            sys.exit(f"change-scope: no such suite: {', '.join(unknown)}")
    else:
        paths, start = changed_paths(args.base)
        found = areas_for(paths, changed_libraries(start), config)
        if args.explain:
            for area, why in found.items():
                print(f"{area}: {', '.join(why[:4])}{' ...' if len(why) > 4 else ''}", file=sys.stderr)
        names = suites_for(found, config)
        if args.state:
            names = since_last_pass(names, State(args.state), config)
    for name in ordered(names, config):
        print(suite_line(name, config))


def since_last_pass(names, state, config):
    """[names] less those that passed since, unless what they cover or the build changed after."""
    now = manifest_now()
    keep = []
    for name in names:
        before = state.manifest(f"suite:{name}")
        if before is None:
            keep.append(name)
            continue
        changed = differing(now, before)
        if selected(changed, BUILD_LOGIC) or selected(changed, HARNESS_LOGIC) or \
                name in suites_for(areas_for(changed, [], config), config):
            keep.append(name)
        else:
            print(f"{name}: passed on {state.when(f'suite:{name}')}, and nothing it covers changed since",
                  file=sys.stderr)
    return keep


def cmd_step(args):
    state = State(args.state)
    now = manifest_now()
    if args.action == "record-suites":
        state.record([f"suite:{n}" for n in args.globs], now)
        return
    inputs = {p: now[p] for p in selected(now, args.globs)}
    key = f"step:{args.name}"
    if args.action == "record":
        state.record([key], now, inputs)
        return
    if args.fresh:
        print("run\t--fresh: earlier passes are not used")
        return
    before = state.manifest(key)
    if before is not None:
        changed = selected(differing(now, before), args.globs)
        if not changed:
            print(f"skip\tits inputs are unchanged since it passed on {state.when(key)}")
            return
        print(f"run\t{len(changed)} of its inputs changed since it passed on {state.when(key)}, such as {changed[0]}")
        return
    if args.base:
        start = merge_base(args.base)
        changed = selected(differing(now, manifest_at(start)), args.globs)
        if not changed:
            print(f"skip\tnone of its inputs differ from {args.base} ({start[:9]})")
            return
        print(f"run\t{len(changed)} of its inputs differ from {args.base}, such as {changed[0]}")
        return
    print("run\tno earlier pass")


def check_map():
    config = load_map()
    problems = map_problems(config)
    for p in problems:
        print(f"device-suites.toml: {p}")
    if problems:
        sys.exit(1)
    print(f"device-suites.toml: {len(config['suite'])} suites, {len(config['area'])} areas, consistent")


def map_problems(config, dependabot=None):
    problems = []
    hosts = (ROOT / "scripts/test-hosts.sh").read_text()
    known = set()
    for function in ("fixture_value", "fixture_file"):
        body = re.search(rf"^{function}\(\) {{\n(.*?)^}}", hosts, re.M | re.S)
        if body is None:
            problems.append(f"test-hosts.sh has no {function}()")
            continue
        for labels in re.findall(r"^    ([a-z0-9_]+(?: \| [a-z0-9_]+)*)\)", body.group(1), re.M):
            known |= set(labels.split(" | "))
    for name, suite in config["suite"].items():
        if ("run" in suite) == ("script" in suite):
            problems.append(f"suite {name}: needs either run (a class) or script, not both or neither")
            continue
        if "script" in suite:
            # The script may not be on this branch yet (the sweep and the gate then skip it, saying so),
            # but it must be a repository script that can take nothing it is not given.
            if not re.fullmatch(r"scripts/[\w.-]+\.sh", suite["script"]) or suite["args"] or suite.get("lab_host"):
                problems.append(f"suite {name}: a script suite runs scripts/<name>.sh, with no args and no lab host")
            elif "test" in suite and suite["test"] not in (
                    (ROOT / suite["script"]).read_text() if (ROOT / suite["script"]).exists() else ""):
                problems.append(f"suite {name}: {suite['script']} never runs {suite['test']}")
            continue
        cls = suite["run"].split("#")[0]
        source = ROOT / ANDROID_TEST / f"{cls}.kt"
        if not source.exists():
            problems.append(f"suite {name}: no {source.relative_to(ROOT)}")
            continue
        text = source.read_text()
        if "#" in suite["run"] and f"fun {suite['run'].split('#')[1]}(" not in text:
            problems.append(f"suite {name}: {cls} has no test {suite['run'].split('#')[1]}")
        for arg in suite["args"]:
            key, sep, value = arg.partition("=")
            if f'"{key}"' not in text:
                problems.append(f"suite {name}: {cls} never reads {key}")
            if sep and re.search(rf'(?:getString\("{re.escape(key)}"\)\s*==\s*"yes"|\.on\("{re.escape(key)}"\))', text) \
                    and value != "yes":
                problems.append(f"suite {name}: {key} must be exactly yes (the class compares it to \"yes\"), not {value}")
            if not sep and key not in known:
                problems.append(f"suite {name}: test-hosts.sh suite does not fill in {key}")
    runs = {test_class(s) for s in config["suite"].values()}
    for source in sorted((ROOT / ANDROID_TEST).glob("E2e*Test.*")):
        if source.suffix in (".kt", ".java") and source.stem not in runs and source.stem not in UNMAPPED_E2E_TESTS:
            problems.append(f"{source.stem}: an E2e test class no suite runs (add a suite, or allowlist it in change-scope.py)")
    for area, entry in config["area"].items():
        problems += [f"area {area}: no suite {s}" for s in entry["suites"] if s not in config["suite"]]
    for rule in config["rule"] + config["library"]:
        problems += [f"a rule names no such area {a}" for a in rule["areas"] if a not in config["area"]]
    named = {a for rule in config["rule"] + config["library"] for a in rule["areas"]}
    for area in config["area"]:
        if area != "smoke" and area not in named:
            problems.append(f"area {area}: no rule or library names it, so only --area reaches it")
    tracked = set(git("ls-files").splitlines()) - set(git("ls-files", "-d").splitlines())
    tracked |= set(git("ls-files", "--others", "--exclude-standard").splitlines())
    for rule in config["rule"]:
        for pattern in rule["paths"]:
            if not any(glob_regex(pattern).match(path) for path in tracked):
                problems.append(f"a rule pattern {pattern} matches no tracked file")
    for entry in config.get("short_lived", []):
        kind = entry.get("expires", "").partition(":")[0]
        if entry.get("arg") not in known or kind not in ("env", "nebula") or \
                not entry.get("renew", "").startswith("./scripts/test-hosts.sh "):
            problems.append(f"short_lived {entry.get('arg')}: needs a fixture name test-hosts.sh fills in, "
                            "expires = env:<NAME> or nebula:<file>, and a test-hosts.sh renew command")
    if "smoke" not in config["area"]:
        problems.append("no [area.smoke], which a path or library no rule matches gets")
    return problems + dependabot_tooling_problems(config, dependabot)


def dependabot_tooling_problems(config, dependabot=None):
    """A library the map calls a tool (no suites) must be in a Dependabot tooling group, and only those."""
    import yaml  # PyYAML, as check-dependency-updates.py uses

    dependabot = yaml.safe_load((dependabot or ROOT / ".github/dependabot.yml").read_text())
    gradle = next(u for u in dependabot["updates"] if u["package-ecosystem"] == "gradle")
    groups = gradle.get("groups", {})
    tooling_groups = {name: g for name, g in groups.items() if "tooling" in name}
    if not tooling_groups:
        return ["dependabot.yml: the gradle updates have no tooling group"]
    tooling = sorted({p for g in tooling_groups.values() for p in g["patterns"]})
    problems = []
    # Every tooling group lists the same tools, and every other group leaves exactly those out, so
    # a tool never lands in a runtime pull request and a runtime library never in a tooling one.
    for name, group in groups.items():
        listed = sorted(group["patterns"] if name in tooling_groups else group.get("exclude-patterns", []))
        if listed != tooling:
            what = "patterns" if name in tooling_groups else "exclude-patterns"
            problems.append(f"dependabot.yml: group {name}'s {what} are not the tooling list")
    coordinates = set(catalog_coordinates((ROOT / CATALOG).read_text()))
    settings = (ROOT / "settings.gradle.kts").read_text()
    coordinates |= set(re.findall(r'id\("([\w.-]+)"\)\s+version', settings))
    for script in ROOT.glob("*/build.gradle.kts"):
        coordinates |= {f"{g}:{a}" for g, a in re.findall(r'"([\w.-]+):([\w.-]+):\d[\w.-]*"', script.read_text())}
    for coordinate in sorted(coordinates):
        rule = next((r for r in config["library"] if any(fnmatch.fnmatchcase(coordinate, m) for m in r["match"])), None)
        is_tool = rule is not None and not rule["areas"]
        in_tooling = any(fnmatch.fnmatchcase(coordinate, p) for p in tooling)
        if is_tool and not in_tooling:
            problems.append(f"{coordinate} is a test or build tool here but not in a Dependabot tooling group")
        if in_tooling and not is_tool:
            problems.append(f"{coordinate} is in a Dependabot tooling group but ships (or has suites) here")
    return problems


def main():
    parser = argparse.ArgumentParser()
    sub = parser.add_subparsers(dest="command", required=True)
    p = sub.add_parser("paths")
    p.add_argument("--base", default="origin/main")
    p = sub.add_parser("suites")
    p.add_argument("--base", default="origin/main")
    p.add_argument("--state")
    p.add_argument("--area", action="append", default=[])
    p.add_argument("--suite", action="append", default=[])
    p.add_argument("--all", action="store_true")
    p.add_argument("--explain", action="store_true")
    p = sub.add_parser("step")
    p.add_argument("action", choices=["decide", "record", "record-suites"])
    p.add_argument("name", nargs="?")
    p.add_argument("--state", required=True)
    p.add_argument("--base")
    p.add_argument("--fresh", action="store_true")
    p.add_argument("globs", nargs="*")
    p = sub.add_parser("snapshot")
    p.add_argument("file")
    sub.add_parser("setup-failures")
    p = sub.add_parser("expired")
    p.add_argument("names", nargs="*")
    sub.add_parser("check")
    args = parser.parse_args()
    if args.command == "paths":
        print("\n".join(changed_paths(args.base)[0]))
    elif args.command == "suites":
        cmd_suites(args)
    elif args.command == "step":
        if args.action == "record-suites":
            args.globs = ([args.name] if args.name else []) + args.globs
        cmd_step(args)
    elif args.command == "snapshot":
        pathlib.Path(args.file).parent.mkdir(parents=True, exist_ok=True)
        pathlib.Path(args.file).write_text(json.dumps(manifest_now(), sort_keys=True))
    elif args.command == "setup-failures":
        print("\n".join(load_map()["setup_failures"]))
    elif args.command == "expired":
        cmd_expired(args.names)
    else:
        check_map()


if __name__ == "__main__":
    main()
