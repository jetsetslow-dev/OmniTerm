#!/usr/bin/env python3
"""Pins scripts/change-scope.py: which device suites a change needs (scripts/device-suites.toml),
when a gate step's inputs count as unchanged, and the map's own consistency check, each rule also
shown failing."""
import base64
import contextlib
import copy
import importlib.util
import io
import json
import os
import pathlib
import shutil
import subprocess
import tempfile

HERE = pathlib.Path(__file__).resolve().parent
# The push gate exports its own snapshot of the repository for change-scope.py; the scratch
# repositories below must be read as they are, not as that snapshot.
os.environ.pop("OMNITERM_GATE_SNAPSHOT", None)
spec = importlib.util.spec_from_file_location("change_scope", HERE / "change-scope.py")
scope = importlib.util.module_from_spec(spec)
spec.loader.exec_module(scope)
CONFIG = scope.load_map()
APP = "app/src/main/java/com/jetsetslow/omniterm/"
SHARED = "shared/src/commonMain/kotlin/com/jetsetslow/omniterm/data/"


def expect(got, want, what):
    if got != want:
        raise SystemExit(f"change-scope: {what}: expected {want!r}, got {got!r}")


# Globs: * and ? stay in one folder, ** crosses folders (and none).
expect(bool(scope.glob_regex("*.md").match("README.md")), True, "* at the top")
expect(bool(scope.glob_regex("*.md").match("docs/a.md")), False, "* stays in one folder")
expect(bool(scope.glob_regex("**/*.md").match("README.md")), True, "**/ matches no folder")
expect(bool(scope.glob_regex("tunnel/**").match("tunnel/omnitunnel/a/b.go")), True, "** crosses folders")
expect(scope.selected(["app/a.kt", "app/src/test/T.kt", "docs/x.md"], ["app/**", "!app/src/test/**"]), ["app/a.kt"],
       "!glob leaves files out")


def suites(paths, libraries=()):
    return scope.ordered(scope.suites_for(scope.areas_for(paths, list(libraries), CONFIG), CONFIG), CONFIG)


TUNNELS = scope.ordered(CONFIG["area"]["tunnels"]["suites"], CONFIG)
SMOKE = scope.ordered(CONFIG["area"]["smoke"]["suites"], CONFIG)
SHARES = [s for s in scope.ordered(CONFIG["area"]["shares"]["suites"], CONFIG) if s != "crash-smoke"]
# A tunnel change selects the tunnel suites (the negative control the gate's brief asks for), and
# its Go modules do too, unless it is govulncheck's tools module.
expect(suites(["tunnel/omnitunnel/tailscale.go"]), TUNNELS, "a tunnel change")
expect(suites(["tunnel/go.mod", "tunnel/go.sum"]), TUNNELS, "a Go module update")
expect(suites([APP + "data/tunnel/TunnelManager.kt"]), scope.ordered(TUNNELS + SMOKE, CONFIG),
       "the app's tunnel code (and its screens' smoke set)")
expect(suites(["tunnel/tools/go.mod"]), [], "govulncheck's module")
expect(suites([APP + "data/shares/SmbFsClient.kt"]), SHARES + ["crash-smoke"], "shares code")
expect(suites(["shared/src/commonMain/kotlin/com/jetsetslow/omniterm/data/LanScan.kt"]), ["discovery", "crash-smoke"], "Host Scan")
# The crash smoke: every area with screens runs it, last; the Go library alone does not; a change
# to the script itself runs it.
expect([a for a, e in CONFIG["area"].items() if "crash-smoke" not in e["suites"]], ["tunnels"],
       "the areas without the crash smoke")
expect(suites(["scripts/crash-smoke.sh"]), ["crash-smoke"], "a change to the crash smoke script")
expect(scope.suite_line("crash-smoke", CONFIG).split("\t"), ["crash-smoke", "scripts/crash-smoke.sh", "0", "-", "-", "-"],
       "a script suite's line")
for path in ("scripts/backup-restore-settings.sh", scope.ANDROID_TEST + "E2eBackupRestoreSettingsTest.kt"):
    expect("backup-restore-settings" in suites([path]), True, f"{path} selects its script suite")
expect(suites(["README.md", "docs/RELEASE_RUNBOOK.md", "scripts/local-pr-check.sh", ".github/dependabot.yml",
               "app/src/test/java/com/jetsetslow/omniterm/XTest.kt"]), [], "docs, tooling and JVM tests")
expect(suites([APP + "ui/SomethingNew.kt"]), SMOKE, "an unknown path gets the smoke set")
expect(suites(["app/src/androidTest/java/com/jetsetslow/omniterm/E2eVpnTunnelTest.kt"]), ["vpn"],
       "a changed suite runs itself")
# OC-U7-ci-tests-3: each namesake production file selects the suite written for its component.
expect("mcp" in suites([APP + "mcp/McpService.kt"]), True, "McpService selects mcp")
expect("mcp" in suites([APP + "data/mcp/McpHttpServer.kt"]), True, "data/mcp selects mcp")
expect("mcp" in suites([APP + "ui/McpScreen.kt"]), True, "McpScreen selects mcp")
expect("incoming" in suites([APP + "incoming/IncomingActivity.kt"]), True, "IncomingActivity selects incoming")
expect("key-install" in suites([SHARED + "KeyInstall.kt"]), True, "KeyInstall selects key-install")
expect("backup-checks" in suites([SHARED + "BackupChecks.kt"]), True, "BackupChecks selects backup-checks")
expect("host-checks" in suites([SHARED + "HostChecks.kt"]), True, "HostChecks selects host-checks")
expect("script-check" in suites([SHARED + "ScriptChecks.kt"]), True, "ScriptChecks selects script-check")
for path in (SHARED + "PartialReads.kt", SHARED + "ui/PartialNote.kt", SHARED + "data/SystemSpecs.kt", SHARED + "RemoteParsers.kt"):
    expect("partial-reads" in suites([path]), True, f"{path} selects partial-reads")
expect("remote-files-stress" in suites([APP + "ui/SftpScreen.kt"]), True, "SftpScreen selects a shares suite")
expect(suites(["app/src/androidTest/java/com/jetsetslow/omniterm/E2eShareTunnelTest.kt"]),
       ["share-wireguard", "share-tailscale", "share-nebula"], "every suite that runs a changed class")
# OC-U7-ci-tests-15: the crash-capture suite is selected by its own class and by CrashLog.
expect(suites(["app/src/androidTest/java/com/jetsetslow/omniterm/E2eCrashCaptureStressTest.kt"]),
       ["crash-capture"], "a changed crash-capture class")
expect("crash-capture" in suites([APP + "data/CrashLog.kt"]), True, "CrashLog selects crash-capture")
# OC-U7-ci-tests-16: the fleet compose file's services route to the areas they serve.
COMPOSE_SUITES = suites(["scripts/test-hosts/docker-compose.yml"])
for expected_suite in ("vpn", "remote-files-stress", "snmp", "proxmox"):
    expect(expected_suite in COMPOSE_SUITES, True, f"docker-compose.yml selects {expected_suite}")
# OC-U7-ci-tests-17: the screenshots area is reachable from theme code and its own sources.
expect("docs-screenshots" in suites([APP + "ui/theme/Theme.kt"]), True, "theme code selects screenshots")
expect("docs-screenshots" in suites(["app/src/androidTest/java/com/jetsetslow/omniterm/E2eScreenshots.kt"]), True,
       "the screenshot helper selects screenshots")
# OC-U7-ci-tests-18: the harness files themselves select smoke, never nothing.
for harness_path in ("scripts/device-suites.toml", "scripts/change-scope.py", "scripts/test-hosts.sh",
                     "scripts/device-sweep.sh"):
    expect(suites([harness_path]), SMOKE, f"the harness file {harness_path} selects smoke")
expect(scope.selected(["scripts/device-suites.toml"], scope.HARNESS_LOGIC),
       ["scripts/device-suites.toml"], "the map is harness logic")
# Libraries from the version catalog: a runtime library runs its feature's suites, a tool none, and
# anything unknown (the Android Gradle Plugin included) the smoke set.
expect(suites([], ["com.hierynomus:smbj"]), SHARES + ["crash-smoke"], "SMB library")
expect(suites([], ["io.github.takahirom.roborazzi:roborazzi", "junit:junit"]), [], "test tools")
expect(suites([], ["com.android.application"]), SMOKE, "the Android Gradle Plugin")
# OC-U7-ci-tests-4: the shared module's files route to the areas they serve, not smoke alone.
expect("auto-refresh" in suites([SHARED + "RefreshOutcome.kt"]), True, "shared RefreshOutcome selects monitor")
expect("host-checks" in suites([SHARED + "HealthScoring.kt"]), True, "shared HealthScoring selects monitor")
expect("terminal" in suites([SHARED + "SshConfig.kt"]), True, "shared SshConfig selects terminal")
# The order device-sweep.sh needs: suites that must not meet the lab host first, then the Access
# fixture library's, then scripts, which may install the app again.
order = scope.ordered(["crash-smoke", "access", "app-surfaces", "host-sort", "vpn"], CONFIG)
expect(order, ["host-sort", "app-surfaces", "vpn", "access", "crash-smoke"], "run order")
# The tab-separated line keeps every field, "-" for an empty one.
expect(scope.suite_line("host-sort", CONFIG).split("\t")[2:5], ["0", "-", ",".join(CONFIG["suite"]["host-sort"]["fixtures"])],
       "suite line")
# U7-5: JSch's generic "connection is closed by foreign host" is not a setup failure:
# its fixture cause (PerSourcePenalties on runtime-host) is fixed, and the string is
# also the app's own error text for real regressions the rerun would mask.
expect("connection is closed by foreign host" in CONFIG["setup_failures"], False,
       "the foreign-host setup failure pattern")

catalog = '''[versions]
agp = "9.5.3"
smbj = "0.15.0"
[libraries]
smbj = { group = "com.hierynomus", name = "smbj", version.ref = "smbj" }
direct = { module = "x.y:z", version = "2.0" }
short = "a.b:c:1.0"
[plugins]
app = { id = "com.android.application", version.ref = "agp" }
'''
expect(scope.catalog_coordinates(catalog), {"com.hierynomus:smbj": "0.15.0", "x.y:z": "2.0", "a.b:c": "1.0",
                                            "com.android.application": "9.5.3"}, "catalog coordinates")

# The map's consistency check passes on the repository, and fails for each kind of mistake.
expect(scope.map_problems(CONFIG), [], "the repository's map")


def broken(change):
    config = copy.deepcopy(CONFIG)
    change(config)
    return scope.map_problems(config)


expect(any("no app/src/androidTest" in p for p in broken(lambda c: c["suite"]["vpn"].update(run="E2eNoSuchTest"))),
       True, "a suite whose class is gone")
expect(any("never reads omniterm_e2e_nope" in p for p in broken(lambda c: c["suite"]["vpn"]["args"].append("omniterm_e2e_nope=yes"))),
       True, "an opt-in the class never reads")
expect(any("does not fill in secret_thing" in p for p in broken(lambda c: c["suite"]["vpn"]["args"].append("secret_thing"))),
       True, "a fixture name test-hosts.sh does not know")
expect(any("never reads host" in p for p in broken(lambda c: c["suite"]["ux-screens"]["args"].append("host"))),
       True, "a bare argument the class never reads")
expect(any("omniterm_e2e_vpn must be exactly yes" in p
           for p in broken(lambda c: c["suite"]["vpn"].update(
               args=["omniterm_e2e_vpn=Yes" if a.startswith("omniterm_e2e_vpn=") else a
                     for a in c["suite"]["vpn"]["args"]]))),
       True, "an opt-in passed with a value other than yes")
expect(any("no suite ghost" in p for p in broken(lambda c: c["area"]["tunnels"]["suites"].append("ghost"))),
       True, "an area naming no suite")
expect(any("not both or neither" in p for p in broken(lambda c: c["suite"]["crash-smoke"].update(run="E2eVpnTunnelTest"))),
       True, "a suite with both a class and a script")
expect(any("a script suite runs scripts/<name>.sh" in p
           for p in broken(lambda c: c["suite"]["crash-smoke"]["args"].append("ts_key"))), True, "a script suite given a secret")
expect(any("never runs E2eGoneTest" in p
           for p in broken(lambda c: c["suite"]["backup-restore-settings"].update(test="E2eGoneTest"))), True,
       "a script suite for a class its script does not run")
expect(any("a script suite runs scripts/<name>.sh" in p
           for p in broken(lambda c: c["suite"]["crash-smoke"].update(script="/tmp/x.sh"))), True, "a script outside scripts/")
expect(any("no [area.smoke]" in p for p in broken(lambda c: c["area"].pop("smoke"))), True, "no smoke area")
expect(any("matches no tracked file" in p
           for p in broken(lambda c: c["rule"].append({"paths": ["no/such/file.kt"], "areas": ["smoke"]}))), True,
       "a rule pattern matching no tracked file")


def drop_crash_capture(c):
    c["suite"].pop("crash-capture", None)
    c["area"]["smoke"]["suites"] = [s for s in c["area"]["smoke"]["suites"] if s != "crash-capture"]


expect(any("E2eCrashCaptureStressTest" in p and "no suite runs" in p for p in broken(drop_crash_capture)), True,
       "an E2e test class no suite runs")


def drop_screenshots(c):
    for r in c["rule"]:
        r["areas"] = [a for a in r["areas"] if a != "screenshots"]
    c["rule"] = [r for r in c["rule"] if r["areas"]]


expect(any("area screenshots" in p and "no rule or library names it" in p for p in broken(drop_screenshots)), True,
       "an area no rule or library names")
expect(any("short_lived ts_key" in p for p in broken(lambda c: c["short_lived"][0].update(renew="rm -rf state"))),
       True, "a short-lived credential renewed other than by test-hosts.sh")
expect(any("short_lived nebula_config" in p for p in broken(lambda c: c["short_lived"][1].update(expires="age:3"))),
       True, "a short-lived credential whose end cannot be read")

# Short-lived fixture credentials: when each ends is read from the fixture state (a recorded time,
# or the Nebula certificates' NotAfter), and a suite taking one is listed when it ends before the
# suites could finish; suites taking neither, never. Nothing about the credential itself is printed.
def nebula_pem(not_after):
    tlv = lambda tag, body: bytes([tag]) + (bytes([len(body)]) if len(body) < 128 else bytes([0x81, len(body)])) + body
    details = tlv(0x80, b"OmniTerm disposable lab CA") + tlv(0x85, (not_after - 86400).to_bytes(4, "big")) + tlv(0x86, not_after.to_bytes(4, "big"))
    der = tlv(0x30, tlv(0xA0, details) + tlv(0x82, bytes(32)) + tlv(0x83, bytes(64)))
    return "-----BEGIN NEBULA CERTIFICATE V2-----\n" + base64.b64encode(der).decode() + "\n-----END NEBULA CERTIFICATE V2-----\n"


def expired(root, names, now):
    saved, scope.ROOT = scope.ROOT, root
    out = io.StringIO()
    try:
        with contextlib.redirect_stdout(out):
            scope.cmd_expired(names, now=now)
    finally:
        scope.ROOT = saved
    return [line.split("\t")[:2] for line in out.getvalue().splitlines()]


NOW = 1_800_000_000
expect(scope.nebula_not_after(nebula_pem(NOW + 5)), NOW + 5, "a Nebula V2 certificate's NotAfter")
with tempfile.TemporaryDirectory() as tmp:
    root = pathlib.Path(tmp)
    (root / "scripts/test-hosts/.nebula").mkdir(parents=True)
    phone = root / "scripts/test-hosts/.nebula/phone.json"
    env = root / "scripts/test-hosts/.env"
    NEBULA = ["nebula_config", "./scripts/test-hosts.sh nebula"]
    KEY = ["ts_key", "./scripts/test-hosts.sh tailnet-phone"]
    expect(expired(root, ["nebula", "tailscale"], NOW), [KEY, NEBULA], "missing fixture state")
    phone.write_text(json.dumps({"pki": {"ca": nebula_pem(NOW - 60), "cert": nebula_pem(NOW + 82800)}}))
    env.write_text(f"OMNITERM_TEST_TS_PHONE_KEY_EXPIRES={NOW + 86400}\n")
    expect(expired(root, ["nebula", "tailscale", "vpn"], NOW), [NEBULA], "an expired Nebula CA")
    expect(expired(root, ["vpn", "app-surfaces", "crash-smoke"], NOW), [], "suites taking no short-lived credential")
    phone.write_text(json.dumps({"pki": {"ca": nebula_pem(NOW + 86400), "cert": nebula_pem(NOW + 600)}}))
    expect(expired(root, ["share-nebula"], NOW), [NEBULA], "a certificate that ends before the suite could finish")
    phone.write_text(json.dumps({"pki": {"ca": nebula_pem(NOW + 86400), "cert": nebula_pem(NOW + 82800)}}))
    expect(expired(root, ["nebula", "share-nebula"], NOW), [], "fresh Nebula certificates")
    phone.write_text(json.dumps({"pki": {"ca": "-----BEGIN NEBULA CERTIFICATE V2-----\nAAAA\n", "cert": ""}}))
    expect(expired(root, ["nebula"], NOW), [NEBULA], "a Nebula configuration that cannot be read")
    phone.write_text("{")
    expect(expired(root, ["nebula"], NOW), [NEBULA], "a Nebula configuration that is not JSON")
    env.write_text(f"OMNITERM_TEST_TS_PHONE_KEY_EXPIRES={NOW - 1}\n")
    expect(expired(root, ["tailscale", "proxmox-tailnet"], NOW), [KEY], "an expired tailnet key")
    env.write_text("OMNITERM_TEST_TS_PHONE_KEY=x\n")
    os.utime(env, (NOW - 3600, NOW - 3600))
    expect(expired(root, ["tailscale"], NOW), [KEY],
           "a tailnet key with no recorded end counts as expired, whatever the file's age")

with tempfile.TemporaryDirectory() as tmp:
    text = (HERE.parent / ".github/dependabot.yml").read_text()
    dropped = pathlib.Path(tmp) / "dropped.yml"
    dropped.write_text(text.replace('          - "io.mockk:*"\n', "", 1))
    expect(any("are not the tooling list" in p for p in scope.dependabot_tooling_problems(CONFIG, dropped)), True,
           "a tooling group that differs from the others")
    everywhere = pathlib.Path(tmp) / "everywhere.yml"
    everywhere.write_text(text.replace('          - "io.mockk:*"\n', '          - "io.mockk:*"\n          - "com.hierynomus:*"\n'))
    expect(any("com.hierynomus:smbj is in a Dependabot tooling group but ships" in p
               for p in scope.dependabot_tooling_problems(CONFIG, everywhere)), True, "a runtime library in tooling")
    config = copy.deepcopy(CONFIG)
    config["library"][-1]["match"].remove("io.mockk:*")
    expect(any("io.mockk:mockk is in a Dependabot tooling group but ships" in p
               for p in scope.dependabot_tooling_problems(config)), True, "a tool the map forgets")

# Gate steps in a scratch repository: a step skips when none of its inputs differ from the base or
# changed since it passed here, and runs when one did; --fresh always runs it.
with tempfile.TemporaryDirectory() as tmp:
    repo = pathlib.Path(tmp)
    (repo / "scripts").mkdir()
    for name in ("change-scope.py", "device-suites.toml"):
        shutil.copy(HERE / name, repo / "scripts" / name)
    git = lambda *a: subprocess.run(["git", *a], cwd=repo, check=True, capture_output=True, text=True).stdout
    git("init", "-q")
    git("config", "user.email", "test@example.invalid")
    git("config", "user.name", "test")
    git("config", "commit.gpgsign", "false")
    for path, text in {"app/a.kt": "a\n", "docs/b.md": "b\n", "tunnel/x.go": "x\n", "gradle/libs.versions.toml": "[versions]\n"}.items():
        (repo / path).parent.mkdir(parents=True, exist_ok=True)
        (repo / path).write_text(text)
    git("add", "-A")
    git("commit", "-qm", "base")
    state = repo / ".git/gate"
    cli = ["python3", "-I", "-B", str(repo / "scripts/change-scope.py")]

    def step(action, *extra, env=None):
        result = subprocess.run(cli + ["step", action, "app", "--state", str(state), *extra, "--", "app/**"],
                                cwd=repo, capture_output=True, text=True, env=env)
        if result.returncode:
            raise SystemExit(f"change-scope: step {action}: {result.stderr}")
        return result.stdout.split("\t")[0]

    expect(step("decide", "--base", "HEAD"), "skip", "inputs no different from the base")
    (repo / "docs/b.md").write_text("b2\n")
    expect(step("decide", "--base", "HEAD"), "skip", "only a file it does not read changed")
    (repo / "app/a.kt").write_text("a2\n")
    expect(step("decide", "--base", "HEAD"), "run", "an input differs from the base")
    step("record")
    expect(step("decide", "--base", "HEAD"), "skip", "unchanged since it passed")
    expect(step("decide", "--base", "HEAD", "--fresh"), "run", "--fresh ignores the pass")
    (repo / "docs/b.md").write_text("b3\n")
    expect(step("decide", "--base", "HEAD"), "skip", "a docs change after the pass")
    (repo / "app/new.kt").write_text("new\n")
    expect(step("decide", "--base", "HEAD"), "run", "an untracked input after the pass")
    # A snapshot taken at the start is what a pass records, not a file edited while the step ran.
    snapshot = repo / "snap.json"
    env = dict(os.environ, OMNITERM_GATE_SNAPSHOT=str(snapshot))
    subprocess.run(cli + ["snapshot", str(snapshot)], cwd=repo, check=True)
    (repo / "app/new.kt").write_text("edited while the step ran\n")
    step("record", env=env)
    expect(step("decide", "--base", "HEAD"), "run", "an edit made during the run is not taken as passed")
    expect(step("decide", "--base", "HEAD", env=env), "skip", "the snapshot itself passed")
    expect(json.loads((state / "passes.json").read_text())["step:app"]["commit"], git("rev-parse", "HEAD").strip(),
           "the record names the commit")

    # Suites: one that passed is left out until a path it covers, or the build, changes.
    os.remove(snapshot)
    git("add", "-A")
    git("commit", "-qm", "the app changes above")
    (repo / "tunnel/x.go").write_text("x2\n")
    run_suites = lambda: subprocess.run(cli + ["suites", "--base", "HEAD", "--state", str(state)], cwd=repo,
                                        check=True, capture_output=True, text=True).stdout.split("\n")
    names = lambda: [line.split("\t")[0] for line in run_suites() if line]
    expect(names(), TUNNELS, "a tunnel change before any pass")
    subprocess.run(cli + ["step", "record-suites", "--state", str(state), *TUNNELS], cwd=repo, check=True)
    expect(names(), [], "every tunnel suite passed since")
    (repo / "docs/b.md").write_text("b4\n")
    expect(names(), [], "a docs fix after the pass reruns no suite")
    (repo / "tunnel/x.go").write_text("x3\n")
    expect(names(), TUNNELS, "a tunnel fix after the pass reruns them")
    subprocess.run(cli + ["step", "record-suites", "--state", str(state), *TUNNELS], cwd=repo, check=True)
    (repo / "gradle/libs.versions.toml").write_text("[versions]\nx = \"1\"\n")
    expect(names(), TUNNELS, "a build change after the pass reruns them")

# OC-U7-ci-tests-18: a harness change after a suite passed keeps that suite rerunning, even
# though no path it covers changed (its definition may be what changed).
with tempfile.TemporaryDirectory() as tmp:
    repo = pathlib.Path(tmp)
    (repo / "scripts").mkdir()
    for name in ("change-scope.py", "device-suites.toml"):
        shutil.copy(HERE / name, repo / "scripts" / name)
    git = lambda *a: subprocess.run(["git", *a], cwd=repo, check=True, capture_output=True, text=True).stdout
    git("init", "-q")
    git("config", "user.email", "test@example.invalid")
    git("config", "user.name", "test")
    git("config", "commit.gpgsign", "false")
    (repo / "tunnel").mkdir()
    (repo / "tunnel/x.go").write_text("x\n")
    git("add", "-A")
    git("commit", "-qm", "base")
    state = repo / ".git/gate"
    subprocess.run(["python3", "-I", "-B", str(repo / "scripts/change-scope.py"), "step", "record-suites",
                    "--state", str(state), *TUNNELS], cwd=repo, check=True)
    saved_root, saved_map = scope.ROOT, scope.MAP
    scope.ROOT, scope.MAP = repo, repo / "scripts/device-suites.toml"
    try:
        config = scope.load_map()
        expect(scope.since_last_pass(TUNNELS, scope.State(state), config), [],
               "recorded tunnel suites drop with nothing changed")
        (repo / "scripts/device-suites.toml").write_text(
            (repo / "scripts/device-suites.toml").read_text() + "# harness change\n")
        expect(scope.since_last_pass(TUNNELS, scope.State(state), config), TUNNELS,
               "a harness change after the pass reruns them")
    finally:
        scope.ROOT, scope.MAP = saved_root, saved_map

print("change-scope checks passed.")
