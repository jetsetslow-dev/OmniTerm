# Open every screen you touched on a real device (detail)

Rules live in `AGENTS.md`, "Open every screen you touched on a real device". JVM unit tests run on the desktop JDK, which does not
share Android's framework, resources or regex engine; a change can hold a green JVM suite and still crash on first navigation.
Mandatory for any change to UI, parsing, or state a screen reads.

- Before the final commit, install the debug APK on an API 34+ device or emulator and open EVERY screen the change can reach, not
  only the one named in the ticket. Class-initializer failures surface on first navigation, so a screen that merely composes the
  changed file is impacted.
- Use `scripts/test-hosts.sh up` for the disposable SSH fleet and `E2eLabHostProvisioner` to seed the `E2E Foreground Demo` host.
  Never validate against a personal or production host.
- The fleet also covers each way the app signs in: password, key (`keyauth`), passphrase-protected key (`keyauth-passphrase`) and
  certificate only (`certauth`, which trusts a test CA the script generates next to the keys). `SshSignInLiveTest` signs in
  through the app's own session builder against `certauth` with certificates, a protected key and software security keys; run it
  with `-Domniterm.liveSsh=true` while the fleet is up. Real FIDO2 keys and USB serial adapters cannot be faked here: say they are
  untested rather than imply otherwise.
- Systems Docker cannot provide come from `scripts/os-lab/os-lab.sh`: opt-in QEMU VMs for FreeBSD (sh, tcsh, zsh and fish logins,
  a two-step account), Windows Server (PowerShell or cmd) and a k3s node with a real API server. Their disks, keys and passwords
  stay outside the repository. See `scripts/os-lab/README.md`.
- `E2eAppSurfaceStressTest` is the required sweep (every route, subtab, theme, rotation). Run it with
  `./scripts/test-hosts.sh suite E2eAppSurfaceStressTest omniterm_e2e_surfaces=yes omniterm_e2e_sftp_home` (the lab host's home,
  read from its fixture; a physical lab passes `omniterm_e2e_sftp_home=<path>`).
- Crash smoke by hand: `ANDROID_SERIAL=<serial> scripts/crash-smoke.sh`, no arguments and no lab host, after installing the debug
  app and its tests. In at most 10 minutes (about 6 on the API 35 emulator) it runs `E2eAppSurfaceStressTest`'s no-host walk at
  font scale 2.0 with a back gesture on every screen and dialog, `E2ePredictiveBackPopupTest`, then monkey seeds 1201, 4242, 777,
  31337 and 90210 under dark mode, font scale 2.0, "Don't keep activities" and rotation, each followed by process death. A failure
  ends the log with the phase, the seed and the trace. On a rootable device without predictive back forced on it restarts the
  device once to turn it on. `CRASH_SMOKE_PLANT=1` plants a crash (its negative control).
- An ANR in a monkey seed always fails the smoke; `build/crash-smoke/<run>/anr-<seed>/` then holds the trace, SurfaceFlinger and
  app stacks, logcat and host load. It stays a failure, never rerun it to pass. One known cause is Android's own: in Android 15
  before `android-15.0.0_r6` (the API 35 emulator images too) a dialog or menu that closes while its first frame is shown can
  deadlock. The main thread holds the `ViewRootImpl` lock in `RenderProxy::destroy`, and the binder thread that would release the
  buffer waits for that lock in `maybeSendAppStartTimes`. The smoke recognises the two threads and prints a hint that names it.
- Run device suites with `./scripts/test-hosts.sh suite <Suite> <opt-in>=yes <name>...`: it fills in the fixtures' addresses and
  secrets by name and sends the `am instrument` line on adb's standard input, so no password, key or token is on a command line
  where `ps` shows it. Never pass a secret with `-e` on `adb shell`'s command line. Each suite's doc comment shows its line.
- Two fixture credentials run out by design, one day after they are made. The tailnet's phone key (`ts_key`) lasts 24 hours from
  `test-hosts.sh up`, `tailnet` or `tailnet-phone`, and its end is recorded beside it. The Nebula lab's CA lasts 24 hours and its
  certificates 23, from `up` or `nebula`. `scripts/device-sweep.sh` reads when each ends (the recorded time, or the certificates'
  NotAfter) before it starts. A suite whose credential would end before the sweep could finish is reported "not run: fixture
  credentials expired", with the command that renews it, and never runs, so it cannot pass for an app failure. The push gate then
  stops as "not run", not FAILED.
- Renewal: a sweep run from the worktree that owns the fixtures, under the machine lock, may renew them itself with
  `scripts/device-sweep.sh --renew-fixtures` (or `OMNITERM_RENEW_FIXTURES=1` for the push gate): it runs only the known
  `tailnet-phone`/`nebula` renewal commands, rechecks when each credential ends, and still leaves a suite not run if renewal fails.
  Without that opt-in the message stays. Renew manually with `./scripts/test-hosts.sh tailnet-phone` (mints a key, restarts
  nothing) or `./scripts/test-hosts.sh nebula` (recreates only the Nebula container), from the worktree that owns the fixtures,
  then copy `scripts/test-hosts/.env` and `.nebula/` to the others. Lifetimes and renew commands live in `short_lived` in
  `scripts/device-suites.toml`.
- Every `E2e*` suite is opt-in behind `assumeTrue(...)` on an instrumentation argument. A plain `connectedAndroidTest` **skips them
  and still reports BUILD SUCCESSFUL**. Never cite a connected run as screen coverage without naming the arguments you passed and
  the test count that executed.
- Gradle reinstalls the APK per `connectedAndroidTest` invocation, which wipes app data and destroys the seeded host. Provision and
  exercise in the same invocation, or install both APKs once and drive `adb shell am instrument` directly.
- A green on-device test proves nothing until you have seen it fail. When a device-only defect is fixed, re-run the guard against
  the unfixed code and confirm it fails for the expected reason.
- Tests must be host independent wherever achievable. Every fact a test asserts comes from a fixture this repository controls, not
  from what the developer machine happens to run (the Network Tools port scan once asserted port 22 was open, really asserting the
  workstation runs sshd; it now scans only ports the disposable fleet publishes). When a suite genuinely needs something external,
  make it explicit and overridable.
- Device suites run against this repository's fixtures; the repository's own fleet is the DEFAULT and a personal lab is the
  override, never the other way round. Do not hardcode a path, account or open port that exists only on one contributor's machine;
  parameterize it through an instrumentation argument whose default is what a clean checkout provides.
- Large test inputs are generated and committed, never hand-written. The 400-service Compose stack lives at
  `scripts/test-hosts/fixtures/large-stack/compose.yml`, is produced by `ComposeLargeStackFixture`, and is mounted read-only into
  the disposable fleet so a test cannot mutate its own input. `ComposeLargeStackFixtureTest` regenerates it and fails on any drift;
  change it by editing the generator and rerunning with `-Domniterm.regenerateFixture=true`, then commit the result. Generate
  through the app's own renderer, not an independent writer, whenever a test asserts a render round-trip, otherwise the fixture
  drifts the first time formatting changes and the failure impersonates a parser bug.
- `scripts/local-pr-check.sh` runs the whole instrumentation package; the hosted PR job stays data-layer-only on purpose. It is
  pinned to API 29 and opens no screen, so it cannot gate screen or modern-device defects. Screen coverage is a local API 34+
  responsibility until hosted CI can boot API >= 36. Do not "align" the two by narrowing the local run.
