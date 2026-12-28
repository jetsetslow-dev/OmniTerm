# Keep tests platform-safe (detail)

Rules live in `AGENTS.md`, "Open every screen you touched on a real device".

- Put platform-neutral logic in ordinary JVM tests. Do not place pure coroutine, parser, ordering or state-machine guarantees
  inside Robolectric or instrumentation tests.
- Robolectric's Android 15 native runtime is unavailable on Linux ARM64. The Gradle test configuration must exclude
  native-runtime classes during discovery on that host; a JUnit assumption inside the class is too late because Robolectric fails
  before `@Before` runs.
- Android-framework behavior may remain in Robolectric/instrumentation tests, but required PR CI must exercise it on a supported
  x86_64 runner.
- In tests with a real Main dispatcher, wait on ViewModel state with `waitWhileOnMain`, never a loop on the test thread: the
  ViewModel writes related state together on main, and an off-main poll can land between those writes. Such a test passes on the PR
  and fails later by chance, so `RealMainPollingPolicyTest` rejects the loop.
- Required CI runs the Room migration matrix on API 29 only. On a KVM-capable x86_64 host, also run it locally against **API 35**,
  the newest level the current stable emulator can boot, so the modern end of the supported range (`targetSdk` 37, `minSdk` 24) is
  exercised and not just the oldest. Do not raise CI's API level to match: hosted runners may lack KVM, and API >= 36 images are
  still crash-looping on stable emulator 37.3.10 (2026-11-23), as on 37.2.12 and 37.1.11 before it: surfaceflinger aborts on
  `hasReadColorBufferDma` and system_server restarts every 15 to 20 seconds. Retest API 36/37 when 37.4.x reaches stable; the check,
  its versions and its per-boot results are in [docs/EMULATOR_API36_37.md](../EMULATOR_API36_37.md).
- An emulator satisfies the migration matrix; no physical device is required. A crash-looping emulator misreports as an app bug
  (`am start` says the launcher activity does not exist even though `adb install` succeeded): confirm against a system app before
  blaming the APK.
- Android's `java.util.regex` is backed by ICU, not the JDK implementation, and ICU is stricter. A bare `}` or `]` outside a
  character class is a literal on desktop but a `PatternSyntaxException` on device. A top-level `val Regex(...)` that throws becomes
  an `ExceptionInInitializerError` that kills the whole screen on first touch, so JVM tests over that regex all pass while the
  feature is unopenable. Escape every literal brace and bracket, and treat any regex reachable from UI as device-verified only.
- Do not use `kotlinx.coroutines.test.runTest` around production work dispatched to real `Dispatchers.IO`/`Default`; virtual timeout
  advancement can race real threads. Inject a test dispatcher or use a plain JVM `runBlocking` integration test with bounded
  real-time waits.
- A test failure that varies with heap pressure or host speed is still a test defect. Fix the synchronization boundary rather than
  repeatedly increasing timeouts or rerunning until green.
- For terminal-emulator changes, reduce a real sanitized PTY/tmux byte stream to a deterministic JVM replay. Dispatch on the
  complete control sequence, not only its final byte: modern Kitty keyboard-protocol controls such as `CSI < u` and `CSI >1 u` share
  `u` with ANSI restore-cursor but must never move the terminal cursor.
