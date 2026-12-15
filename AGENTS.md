# OmniTerm working agreements

These rules apply to every contributor and automation tool working in this repository.

## GitHub publishing and review identities

- Create human-authored pull requests and push repository changes as `jetsetslow-dev`.
  Reserve `sbvino` for the user's independent reviews; never create a PR or publish a commit
  under that reviewer account, and never use it to submit an automated approval.
- Before creating or updating a PR, verify the authenticated GitHub login is `jetsetslow-dev`.
  Before pushing, verify the repository's actual Git transport authenticates as `jetsetslow-dev`;
  the active GitHub CLI account and Git SSH identity can differ.
- Human commit authors and committers must use the Jetsetslow identity associated with
  `jetsetslow-dev`; preserve legitimate bot attribution and verified signatures. Check the
  published commit's GitHub attribution. Do not rewrite correct history to repair a PR author.
- GitHub cannot change an existing PR's author. Replace a wrongly authored PR, preserve its
  discussion through a link, and require fresh independent review on the final candidate.
  Keep code-owner, stale-review and last-push approval protections intact.

## Pull request lanes (owner, Nov 30)

- **App pull requests**: features and fixes, one per finished unit, opened as soon as the unit is
  done. No dependency update rides along unless the feature needs it; the pull request body then
  says why.
- **Security pull requests**: a reachable vulnerability with a fix ships alone, the same day, ahead
  of everything else. The recipe: the smallest change that takes the fixed version (for a Go module
  `go get <module>@<fixed>` and `go mod tidy` in `tunnel/`; for a Maven library the catalog version
  and `./scripts/refresh-verification-metadata.sh --write`; for an Action its pinned commit), the
  device suites of the areas that library touches (`scripts/device-sweep.sh`, below), the push
  gate, the pull request, CI. Nothing else goes in it.
- **Dependency and tooling pull requests**: Dependabot's own, merged on their own once CI passes.
  Gradle updates arrive as separate pull requests for what ships (`gradle-runtime`,
  `gradle-runtime-major`) and for test and build tools (`gradle-tooling`, `gradle-tooling-major`;
  `scripts/change-scope.py check` keeps that list equal to the map's). A runtime library a feature
  relies on (the tunnel's Go modules, SSH, SMB, FTP and WebDAV, SNMP, biometrics) also runs that
  feature's device suites before the merge: on the pull request's branch,
  `ANDROID_SERIAL=<serial> ./scripts/device-sweep.sh` picks them from the changed paths and
  catalog entries. A test or build tool never blocks an app or security pull request: the push
  gate only reports its update, for this lane.
- Every pull request body has a `Lane:` line: `app`, `security` or `dependency/tooling`.

## Test at the source

- A unit, or a dependency update, runs its own device and fixture suites before it counts as done;
  a release only re-confirms. One command: `ANDROID_SERIAL=<serial> ./scripts/device-sweep.sh`
  (the suites the branch's changes need; `--area <area>`, `--suite <name>` or `--all` choose
  instead, `--list` shows them). It never picks a device, installs from clean, keeps the screen on,
  closes dialogs that steal focus, provisions the lab host once, and prints a table: suite,
  arguments, executed, skipped, failed. It reruns a suite once only for a known device-side setup
  failure (`setup_failures` in the map), labelled in the table; any other failure stands.
- `scripts/device-suites.toml` is the one map from changed paths and libraries to suites, read by
  the sweep and the push gate alike. A new `E2e*` suite, area or covered path goes into it in the
  same pull request; `scripts/change-scope.py check` (in the gate and PR Check) fails on a suite
  whose class, test or opt-in is gone, a fixture name `test-hosts.sh` does not fill in, or a
  Dependabot tooling group that differs from the map.
- The crash smoke, `scripts/crash-smoke.sh` (the crash sweep's fixed monkey seeds, surface stress,
  predictive back, rotation, font scale and process death; it fails on any FATAL exception or ANR),
  is a script suite in the map that every area with screens lists. The sweep runs it last, on its
  own clean install, with `ANDROID_SERIAL` set and no arguments, and never runs it again after a
  failure. Until the script is on the branch, the sweep and the gate say so and skip it.

## Release freeze

- The owner's "release" is the automatic `main` prerelease: a pull request is gated, merged, and
  its `main` commit becomes the prerelease (`docs/RELEASE_RUNBOOK.md`). While that pull request is
  being shipped, a new request goes to the next pull request, except a security fix, or when the
  owner says "in this PR". The release re-confirms what its units already tested; it is not where
  testing starts.
- A stable (production) tag is made only when the owner says "prod release".

## Validate before publishing

- Before each push, run `./scripts/local-pr-check.sh`, the lean push gate. CI runs lint, the unit
  tests and their repeats, the API 29 migration test, the release SBOMs, the scans and CodeQL on
  every pull request; the gate runs what CI cannot, cheapest first, and only what the change
  touches:
  1. the secret scan, the relative links in the docs, the scripts' self-tests and workflow guards,
     the Actions allowlist (read live from the repository settings), the duplicate check, the Go
     library's tests and licences;
  2. the vulnerability scans, blocking: GitHub's advisories on both release graphs, the Go modules
     and packages and the Actions, then govulncheck. They run on every gate; no option, record or
     unchanged input skips them (`scripts/test-local-pr-check.sh` fails if one could);
  3. the update check, which only reports: its list goes to the dependency lane, in
     `$(git rev-parse --git-path omniterm-gate)/dependency-updates.txt`, and never fails the gate;
  4. a compile and every instrumentation test on the API 34+ device `ANDROID_SERIAL` names (API 35
     is the target);
  5. the fixture suites the changed paths need, through `scripts/device-sweep.sh`;
  6. the crash smoke on that device when the change touches an area with screens. It runs last
     because monkey can reach the device's own settings (it once turned airplane mode on and cut
     the network for the suites after it); the smoke now notes the device's settings, keeps the
     notification shade shut, puts everything back and fails if a setting does not go back.
  Docs and the secret checks always run. A step whose inputs (`INPUTS` in the script) do not differ
  from the base, or have not changed since it last passed here, is skipped and the summary says so:
  after a passing run, a fix reruns only what it touches. A change to what builds the app (Gradle
  files, the catalog, `tunnel/go.mod` and `go.sum`) reruns every step that builds. The record of
  passes lives under `.git/`, never committed; `--fresh` ignores it, `--plan` shows what would run
  and why, `--no-suites` leaves step 5 out (say so in the pull request).
- Only a gate whose every step passed, or was skipped with its reason, ends "total | passed" with
  exit 0. A step that fails, a gate that a timeout or a signal stops ("stopped by SIGTERM"), a step
  that ends the gate itself, and a sweep that leaves no passing result for a suite it ran all end
  FAILED with a non-zero exit, in the summary and in `last-run.md`. A step that was not run (no
  device, `--no-suites`) is named in the total ("not run: suites; the rest passed"), never counted
  as passed. `scripts/test-local-pr-check.sh` checks each of these.
- On a machine several agents share, the heavy work (Gradle, an emulator, device suites, a Go build,
  CodeQL, the gate) needs the machine lock. Run the gate with `OMNITERM_MACHINE_LOCK=<lock command>`
  and `OMNITERM_MACHINE_LOCK_OWNER=<your lock name>`. A lock you already hold is used and left
  held, so you keep it for your next heavy job. A free one is taken before the first step and
  released when the gate ends, however it ends. A busy one stops the gate with "nothing ran". The
  command takes `status` (its first line "held by <owner> for ..." while held), `try <owner>` (exit
  0 once the lock is yours) and `release <owner>`. Without those variables the gate takes no lock
  and you must hold it yourself for the whole run. `scripts/device-sweep.sh` never takes one: the gate's
  covers the sweeps it runs, and a sweep you run on its own is yours to cover.
  `scripts/test-local-pr-check.sh` fails if the gate stops taking a free lock first, stops
  releasing what it took, or releases a lock its caller held.
- A deliberate choice: a change to JVM unit tests alone (`app/src/test/`) does not rerun the device
  tests, since the device never runs that code; PR Check runs and repeats those tests. A change to
  the instrumentation tests (`app/src/androidTest/`) does rerun them.
- `./scripts/local-pr-check.sh --full` runs everything with nothing skipped, the update check
  blocking: for `main`, before a release, or for anyone who wants it. It is no longer needed for
  each push.
- Never report a suite as passing if Gradle excluded or skipped part of it. State the exact
  platform-specific exclusions and the gate that will exercise them.
- Keep `scripts/local-pr-check.sh` aligned with `.github/workflows/android-pr-check.yml` whenever
  build, test, lint, migration, SBOM, signing-input, or dependency-verification behavior changes.
- Run `git diff --check` and `git diff --cached --check` before committing.
- PR Check repeats every unit-test class the change adds or edits five more times, on one
  processor only (`scripts/repeat-changed-tests.sh` in its **Repeat changed tests on one
  processor** job, `--cpus 1`): a test that depends on timing passed PR Check once and then
  failed main's release build, and a test racing a thread it starts can pass every time on
  several processors and lose on one. Build & Test itself runs the suite once and does not
  repeat it (backlog 2026-12-06: the one-processor set alone has caught what the
  four-processor set caught; `scripts/test-workflow-guards.sh` keeps Build & Test
  repeat-free). The push gate no longer runs them. Measured on the 91 classes #162 and #163
  changed (i5-10400): one repeat took 3 min 27 s on four workers and 4 min 41 s on one
  processor, 1.37 times as long, so the one-processor job needs about 25 minutes for a change
  the size of #162's 87 classes, plus setup, beside Build & Test. It has no class cap: its
  75-minute limit binds first, at about 150 changed classes, and a change that large should
  be split anyway. Fix such a test's race; never retry it until it passes.
- Every gate also checks what only showed on GitHub before: the Go modules' licences against
  Dependency review's `allow-licenses` (`scripts/check-licenses.py`), workflow wiring such as the
  CodeQL Go job setting up the pinned toolchain before CodeQL's init (`scripts/test-workflow-guards.sh`),
  and Scorecard's Dockerfile rule: every base image pinned by digest, one digest per image and tag
  (`scripts/check-pinned-images.py`). Scorecard annotates the pull request instead of failing a check.
- The vulnerability scans are `scripts/check-dependency-advisories.py` (Dependabot's database and
  graphs, the Go modules and packages included, unrated advisories failing) and
  `scripts/check-go-vulnerabilities.py` (govulncheck on the tunnel library); both also run on every
  pull request, in required checks. On a pull request with no build-affecting change, Dependency
  review additionally checks main's SPDX release graphs, because PR Check's SBOM job skips such
  pull requests; on a build-affecting pull request it does not, because PR Check checks that pull
  request's own graphs and main's older graph would fail a fix. An update Dependabot would propose
  (`scripts/check-dependency-updates.py`) goes to the dependency lane, or is held in
  `.github/dependabot.yml` with its reason and the condition that lifts it.
- `--full` adds what GitHub would only report after the push: the update check run first and
  blocking, so a new release fails it in seconds; the unit tests and lint; the changed test classes
  five more times on one processor; the forced-refresh dependency verification; CodeQL alerts in
  Kotlin/Java and Go (`scripts/local-codeql.sh`, the
  workflow's CLI version and `security-extended` queries, over the test sources too, which only
  main's run compiles; it fetches the workflow's Java and Go bundles itself into the repository's
  gitignored toolchain folder, checked against their digests, installs nothing on the host, and
  stops with a clear message when the CLI it finds is another version; `--fetch-only` fetches and
  checks without analysing). Bump the CLI pin and both digests in
  that script with the `github/codeql-action` pin in `codeql.yml`. It also makes the release build
  the release workflow makes (R8 on both flavors, the Play bundle, one open-source APK per
  architecture plus the universal one) and checks it with `scripts/verify-release-apks.py`, as the
  workflow does before it uploads; the workflow guards keep that check ahead of every upload.
- A vulnerability with no usable fix passes only through an entry in
  `.github/vulnerability-exceptions.toml`. An agent may add one without asking first, strictly under
  the rules in that file's header and `AI_FIRST_DEVELOPMENT.md` (no working fix, at most 30 days, a
  backlog row, listed under "Vulnerability exceptions" in the PR body); never when a fix works.
- Do not copy a block of code to reuse it: extract the shared code and move every copy onto it.
  `scripts/check-duplicates.py` fails the gate and CI on a new copied block. Its baseline
  (`scripts/duplicate-code-baseline.json`) is empty; only `--update-baseline` adds to it, and that
  needs the reviewer's agreement.

## Open every screen you touched on a real device

JVM unit tests are not evidence that a screen still opens. They run on the desktop JDK, which does
not share Android's framework, resources, or regex engine. A change can hold a full green JVM suite
and still crash on first navigation. This section is mandatory for any change to UI, parsing, or
state that a screen reads.

- Before the final commit, install the debug APK on an API 34+ device or emulator and open **every
  screen the change can reach**, not only the one named in the ticket. Class-initializer failures
  surface on first navigation, so a screen that merely composes the changed file is impacted.
- Use `scripts/test-hosts.sh up` for the disposable SSH fleet and `E2eLabHostProvisioner` to seed
  the `E2E Foreground Demo` host. Never validate against a personal or production host.
- The fleet also covers each way the app signs in: password, key (`keyauth`), passphrase-protected
  key (`keyauth-passphrase`) and certificate only (`certauth`, which trusts a test CA the script
  generates next to the keys). `SshSignInLiveTest` signs in through the app's own session builder
  against `certauth` with certificates, a protected key and software security keys; run it with
  `-Domniterm.liveSsh=true` while the fleet is up. Real FIDO2 keys and USB serial adapters cannot be
  faked here: say they are untested rather than imply otherwise.
- Systems Docker cannot provide come from `scripts/os-lab/os-lab.sh`: opt-in QEMU VMs for FreeBSD
  (sh, tcsh, zsh and fish logins, a two-step account), Windows Server (PowerShell or cmd) and a k3s
  node with a real API server. Their disks, keys and passwords stay outside the repository. See
  `scripts/os-lab/README.md`.
- `E2eAppSurfaceStressTest` is the required sweep: it walks every route, subtab, theme, and rotation.
  Run it with `./scripts/test-hosts.sh suite E2eAppSurfaceStressTest omniterm_e2e_surfaces=yes
  omniterm_e2e_sftp_home` (the lab host's home, read from its fixture; a physical lab passes
  `omniterm_e2e_sftp_home=<path>`).
- The crash smoke by hand (see "Test at the source"): `ANDROID_SERIAL=<serial>
  scripts/crash-smoke.sh`, no arguments and no lab host, after installing the debug app and its
  tests. In at most 10 minutes (about 6 on the API 35 emulator) it runs `E2eAppSurfaceStressTest`'s
  no-host walk at font scale 2.0 with a back gesture on every screen and dialog,
  `E2ePredictiveBackPopupTest`, then monkey seeds 1201, 4242, 777, 31337 and 90210 under dark mode,
  font scale 2.0, "Don't keep activities" and rotation, each followed by process death. A failure
  ends the log with the phase, the seed and the trace. On a rootable device without predictive
  back forced on it restarts the device once to turn it on. `CRASH_SMOKE_PLANT=1` plants a crash
  (its negative control).
- Run device suites with `./scripts/test-hosts.sh suite <Suite> <opt-in>=yes <name>...`: it fills in
  the fixtures' addresses and secrets by name and sends the `am instrument` line on adb's standard
  input, so no password, key or token is on a command line where `ps` shows it. Never pass a
  secret with `-e` on `adb shell`'s command line. Each suite's doc comment shows its line.
- Two fixture credentials run out by design, one day after they are made. The tailnet's phone key
  (`ts_key`) lasts 24 hours from `test-hosts.sh up`, `tailnet` or `tailnet-phone`, and its end is
  recorded beside it. The Nebula lab's CA lasts 24 hours and its certificates 23, from `up` or
  `nebula`. `scripts/device-sweep.sh` reads when each ends (the recorded time, or the
  certificates' NotAfter) before it starts. A suite whose credential would end before the sweep
  could finish is reported "not run: fixture credentials expired", with the command that renews it,
  and never runs, so it cannot pass for an app failure. The push gate then stops as "not run", not
  FAILED. A sweep run from the worktree that owns the fixtures, under the machine lock, may renew
  them itself with `scripts/device-sweep.sh --renew-fixtures` (or `OMNITERM_RENEW_FIXTURES=1` for
  the push gate): it runs only the known `tailnet-phone`/`nebula` renewal commands, rechecks when
  each credential ends, and still leaves a suite not run if renewal fails. Without that opt-in the
  message stays. Renew manually with `./scripts/test-hosts.sh tailnet-phone` (it mints a key and
  restarts nothing) or `./scripts/test-hosts.sh nebula` (it recreates only the Nebula container),
  from the worktree that owns the fixtures, then copy `scripts/test-hosts/.env` and `.nebula/` to
  the others. The lifetimes and the renew commands live in `short_lived` in
  `scripts/device-suites.toml`.
- Every `E2e*` suite is opt-in behind `assumeTrue(...)` on an instrumentation argument. A plain
  `connectedAndroidTest` **skips them and still reports BUILD SUCCESSFUL**. Never cite a connected
  run as screen coverage without naming the arguments you passed and the test count that executed.
- Gradle reinstalls the APK per `connectedAndroidTest` invocation, which wipes app data and destroys
  the seeded host. Provision and exercise in the same invocation, or install both APKs once and
  drive `adb shell am instrument` directly so state survives between steps.
- A green on-device test proves nothing until you have seen it fail. When a device-only defect is
  fixed, re-run the guard against the unfixed code and confirm it fails for the expected reason.
- Tests must be host independent wherever that is achievable. Every fact a test asserts should come
  from a fixture this repository controls, not from whatever the developer machine happens to be
  running. The Network Tools port scan used to assert port 22 was open, which was really an
  assertion that the workstation runs sshd — it passed or failed for reasons unrelated to the app.
  It now scans only ports the disposable fleet publishes. When a suite genuinely needs something
  external, make it explicit and overridable rather than implicit.
- Device suites must run against the fixtures in this repository, and the repository's own fleet is
  the DEFAULT — a personal lab is the override, never the other way round. Do not hardcode a path,
  account, or open port that exists only on one contributor's machine; parameterize it through an
  instrumentation argument whose default is what a clean checkout provides.
- Large test inputs are generated and committed, never hand-written. The 400-service Compose stack
  lives at `scripts/test-hosts/fixtures/large-stack/compose.yml`, is produced by
  `ComposeLargeStackFixture`, and is mounted read-only into the disposable fleet so a test cannot
  mutate its own input. `ComposeLargeStackFixtureTest` regenerates it and fails on any drift; change
  it by editing the generator and rerunning with `-Domniterm.regenerateFixture=true`, then commit
  the result. Generate through the app's own renderer, not an independent writer, whenever a test
  asserts a render round-trip — otherwise the fixture drifts the first time formatting changes and
  the failure impersonates a parser bug.
- `scripts/local-pr-check.sh` runs the whole instrumentation package; the hosted PR job stays
  data-layer-only on purpose. It is pinned to API 29, which predates the ICU regex engine, so it
  cannot gate modern-device defects. Screen coverage is a local API 34+ responsibility until hosted
  CI can boot API >= 36. Do not "align" the two by narrowing the local run.

## Keep tests platform-safe

- Put platform-neutral logic in ordinary JVM tests. Do not place pure coroutine, parser, ordering,
  or state-machine guarantees inside Robolectric or instrumentation tests.
- Robolectric 4.16's Android 15 native runtime is unavailable on Linux ARM64. The Gradle test
  configuration must exclude native-runtime classes during discovery on that host; a JUnit
  assumption inside the class is too late because Robolectric fails before `@Before` runs.
- Android-framework behavior may remain in Robolectric/instrumentation tests, but required PR CI
  must exercise it on a supported x86_64 runner.
- In tests with a real Main dispatcher, wait on ViewModel state with `waitWhileOnMain`, never a
  loop on the test thread: the ViewModel writes related state together on main, and an off-main
  poll can land between those writes. Such a test passes on the pull request and fails later by
  chance, so `RealMainPollingPolicyTest` rejects the loop instead.
- Required CI runs the Room migration matrix on API 29 only. On a KVM-capable x86_64 host, also run
  it locally against **API 35**, the newest level the current stable emulator can boot, so the
  modern end of the supported range (`targetSdk` 37, `minSdk` 24) is exercised and not just the
  oldest. Do not raise CI's API level to match: hosted runners may lack KVM, and API >= 36 images
  are still crash-looping on stable emulator 37.3.10 (2026-11-23), as on 37.2.12 and 37.1.11
  before it: surfaceflinger aborts on `hasReadColorBufferDma` and system_server restarts every
  15 to 20 seconds. Retest API 36/37 when 37.4.x reaches stable; the check, its versions and its
  per-boot results are in [docs/EMULATOR_API36_37.md](docs/EMULATOR_API36_37.md).
- An emulator satisfies the migration matrix; no physical device is required. A crash-looping
  emulator misreports as an app bug (`am start` says the launcher activity does not exist even
  though `adb install` succeeded) — confirm against a system app before blaming the APK.
- Android's `java.util.regex` is backed by ICU, not the JDK implementation, and ICU is stricter.
  A bare `}` or `]` outside a character class is a literal on desktop but a `PatternSyntaxException`
  on device. A top-level `val Regex(...)` that throws becomes an `ExceptionInInitializerError` that
  kills the whole screen on first touch, so JVM tests over that regex all pass while the feature is
  unopenable. Escape every literal brace and bracket, and treat any regex reachable from UI as
  device-verified only.
- Do not use `kotlinx.coroutines.test.runTest` around production work dispatched to real
  `Dispatchers.IO`/`Default`; virtual timeout advancement can race real threads. Inject a test
  dispatcher or use a plain JVM `runBlocking` integration test with bounded real-time waits.
- A test failure that varies with heap pressure or host speed is still a test defect. Fix the
  synchronization boundary rather than repeatedly increasing timeouts or rerunning until green.
- For terminal-emulator changes, reduce a real sanitized PTY/tmux byte stream to a deterministic
  JVM replay. Dispatch on the complete control sequence, not only its final byte: modern Kitty
  keyboard-protocol controls such as `CSI < u` and `CSI >1 u` share `u` with ANSI restore-cursor
  but must never move the terminal cursor.
- Test and example credentials must not have the shape of a real provider key (`tskey-auth-…`,
  `ghp_…`, `AKIA…`, `xoxb-…`, `sk_live_…` and the like) anywhere in the repository, because
  GitHub's secret scanner alerts on that shape publicly even when the value is made up. Build such
  a value from parts (`"tskey-" + "auth-…"`) or drop the prefix where the code does not read it.

## Required pre-merge evidence

- Treat the PR as incomplete until the exact final head passes Build & Test, Room migration
  validation, release SBOM generation, CodeQL, dependency review, and repository security checks.
- On hosts without an Android device/emulator, the local preflight must report the migration matrix
  as deferred; required hosted CI must pass it before merge.
- Do not merge based only on local ARM64 results because native Robolectric classes are intentionally
  deferred there.
- Keep the PR unit/lint heap aligned with the release gate (`-Xmx4g` on hosted runners) unless
  measured evidence supports changing both together.

## Dependency and checksum verification

- Gradle dependency verification is strict. `gradle/verification-metadata.xml` is a security
  boundary, not generated noise: keep SHA-256 and SHA-512 checksums for every resolved artifact,
  POM, and module-metadata file. Never disable verification, delete a failing component, or add a
  broad trusted-artifact rule merely to make resolution pass.
- A warm Gradle cache is not evidence that verification metadata is complete. Whenever a
  dependency, plugin, version catalog, dependency substitution, repository, benchmark dependency,
  or CycloneDX tool changes, regenerate against forced fresh resolution with
  `--write-verification-metadata sha256,sha512 --refresh-dependencies`.
- Resolve every affected graph while writing metadata: buildscript/plugin classpaths, parent POMs
  and module metadata, both Open Source and Play Store variants, unit and instrumentation tests,
  lint/build tooling, the benchmark module, and both CycloneDX release configurations
  (`playStoreReleaseRuntimeClasspath` and `openSourceReleaseRuntimeClasspath`).
- Generate both release graphs separately through `.github/cyclonedx.init.gradle.kts`, setting
  `SBOM_CONFIGURATION` for each, because debug compilation does not resolve the dependencies that
  ship in release artifacts.
- After regeneration, rerun the same graphs with strict verification and
  `--refresh-dependencies` but without `--write-verification-metadata`. A successful warm-cache
  build alone is insufficient.
- Review the metadata diff. It must correspond only to intended dependency graph changes; investigate
  unexpected repositories, versions, duplicate artifacts, disappearing checksums, or large unrelated
  churn before committing.
- Keep security substitutions in the root `build.gradle.kts` intact. The vulnerable and patched
  coordinate strings are deliberately split so Dependabot cannot rewrite the vulnerable-version
  match into a useless identity substitution.

## Dependabot and dependency policy

- Inspect `.github/dependabot.yml`, all open dependency PRs, and the Dependabot update job together.
  Respect compile-SDK holds, CodeQL/Kotlin compatibility holds, action startup-failure holds, and
  the dedicated-review requirement for user-visible network/SSH/ads/consent major upgrades.
- Fix recurring incompatibilities in `.github/dependabot.yml`; do not repeatedly close equivalent
  PRs and wait for Dependabot to recreate them.
- Dependabot cannot safely author complete Gradle checksums itself. Preserve
  `.github/workflows/dependabot-verification-metadata.yml`: it reads only the version catalog and
  never trusts metadata from the bot PR, regenerates on trusted `main` without executing PR code,
  checks every checksum it adds against the file Google Maven, Maven Central or the Gradle Plugin
  Portal serves (`scripts/verify-new-checksums.py --additions-only`: only added checksums, nothing
  removed, no setting changed), and uploads the file as the 7-day artifact
  `verification-metadata-<PR head SHA>`. It holds no write permission and opens no pull request:
  a pull request the workflow token opens gets no CI, needs a manual merge, and went stale every
  time Dependabot recreated its own (#207 was merged into a closed pull request). It runs on
  `pull_request`: GitHub blocks `pull_request_target` in public repositories by default since
  2026-12-02 (startup_failure, no job, no check), so no workflow may use it
  (`scripts/test-workflow-guards.sh` keeps all of this). Keep it scoped to Gradle Dependabot
  branches.
- The maintainers' dependabot keeper, a scheduled job outside GitHub, takes that artifact for the
  pull request's exact head, checks it again the same way, and pushes one signed commit onto
  Dependabot's branch as `jetsetslow-dev`, fast-forward only, so CI runs; it then keeps that
  edited pull request up to date with `main` (Dependabot stops rebasing a pull request others
  pushed to). It never approves or merges. Fix a checksum by hand the same way: only added
  entries, each checked with `scripts/verify-new-checksums.py`, in one signed commit.
- main requires every commit in a PR to be signed, and GitHub enforces that only at merge time.
  Before merging another branch into a PR branch, check each incoming commit with
  `gh api repos/{owner}/{repo}/commits/<sha> --jq .commit.verification.verified`. An unsigned
  commit can only be removed by rewriting the PR branch, which dismisses its approval.
- Use `./scripts/refresh-verification-metadata.sh --write` for checksum regeneration and
  `--verify` for a non-mutating forced-refresh check. Keep local and CI dependency resolution
  aligned through this script rather than adding partial one-off Gradle commands.
- Keep GitHub Actions pinned to full commit SHAs and retain dependency-review, dependency-submission,
  CodeQL, Scorecard, and secret-scan gates. A version bump is incomplete until these checks and the
  two release SBOM graphs pass on the exact final head.

## Debug publishing

- Keep manual debug publishing separate from production release automation in
  `.github/workflows/android-debug.yml`. It must build reviewed `main`, default to a non-publishing
  dry run, use only `debug-*` tags, and never upload to Google Play.
- A published debug APK must use the stable `ANDROID_DEBUG_KEYSTORE_BASE64` secret from the `debug`
  environment and require a successful exact-SHA main gate. Dry runs must use an ephemeral key.
- Verify the APK signature, package ID, version name/code, debuggable flag, and SHA-256 checksums
  before uploading or creating a GitHub prerelease.

## CI failure discipline

- Read the exact failed job and logs before editing. Distinguish source/test failures from runner,
  memory, dependency-verification, signing, artifact, SBOM, and release-only failures.
- Do not repeatedly rerun an unchanged failing workflow. Identify what changed in the next attempt
  and what result will terminate the loop.
- Preserve branch protection, signed commits, required reviews, and required checks. Never weaken a
  repository protection to make a PR pass.
