# Android emulator and API 36/37 (checked 2026-11-23)

The question was whether the newest stable Android emulator boots the API 36.1 and 37.0 system
images reliably enough to run OmniTerm's device suites on them. Before this check they were
deferred because emulator 37.1.11 crash-looped every image at API 36 or newer.

**Result: no.** Stable emulator 37.3.10 (released 2026-11-19) still crash-loops API 36.1 and 37.0.
Emulator 37.2.12 does the same. API 35 is clean on 37.3.10. Device suites at API 36/37 stay
deferred, and API 35 remains the modern test target. Canary 37.4.1 was not booted, since nothing
waited on it.

**Retest when emulator 37.4.x reaches stable.** `AGENTS.md` points here from its Room migration
section.

## Versions

| Part | Checked (separate SDK) | The gate's SDK |
| --- | --- | --- |
| Emulator | 37.3.10.0 (build 16970787), latest stable | same (since 2026-12-28; before that 37.2.12) |
| platform-tools | 37.0.3 | 37.0.1 |
| API 35 image | `google_apis;x86_64` r9, `AE3A.240806.043` | same |
| API 36.1 image | `google_apis;x86_64` r4, `BE4B.251210.005` | same |
| API 37.0 image | `google_apis;x86_64` r8, `CE2A.260420.051.A3` (newer build) | r6, `CE2A.260420.019` |

- The newer emulator went into a separate SDK folder with its own AVD home, so the SDK the local
  gate uses was not changed. Its AVDs copied their `config.ini` from the gate's API 35, 36 and 37
  AVDs (Pixel 6 profile, 1080×2400 at 420 dpi, 4 GB RAM).
- The only later change to the gate's SDK is `platforms;android-37.1`, for the compileSdk move. It
  is not an emulator change.

## How each boot ran

Each boot ran under Xvfb with
`emulator -avd <avd> -no-snapshot -no-audio -no-boot-anim -gpu swiftshader_indirect`. Only one
emulator ran at a time, never during a Gradle build, and each was stopped with `adb emu kill`.
Each boot ran these steps:

1. Wait for `sys.boot_completed` and run `adb root`.
2. Capture logcat from boot.
3. Set `screen_off_timeout` to 2147483647.
4. Sample `pidof system_server` every 15 s for a 300 s window.
5. Run `am start -W -n com.android.settings/.Settings`.
6. On 37.3.10, also do a clean install of the branch's debug APK (uninstall `.oss` and `.oss.test`,
   then `adb install -t`) and run `am start -W` on `MainActivity`, then check
   `topResumedActivity`.
7. Count tombstones written since boot and their signals.
8. Count logcat `hasReadColorBufferDma` and `Fatal signal 6` lines.

## Results

"system_server pids" is the number of different `system_server` processes seen in 20 samples over
5 minutes. A value of 1 means it never restarted.

| Emulator | API | Boot | Booted in | system_server pids | Settings opens | OmniTerm opens | Tombstones (SIGABRT) | `hasReadColorBufferDma` lines |
| --- | --- | --- | --- | --- | --- | --- | --- | --- |
| 37.3.10 | 35 | 1 | 29 s | **1** | yes | **yes** (install Success) | **0 (0)** | **0** |
| 37.3.10 | 36.1 | 1 | 30 s | 16 | yes | no (install gave no result) | 19 (19) | 37 |
| 37.3.10 | 36.1 | 2 | 27 s | 16 | yes | no | 19 (19) | 38 |
| 37.3.10 | 36.1 | 3 | 27 s | 16 | yes | no | 19 (19) | 38 |
| 37.3.10 | 37.0 | 1 | 42 s | 18 | yes | no (install Success, launcher stays on top) | 24 (23) | 44 |
| 37.3.10 | 37.0 | 2 | 20 s | 18 | yes | no | 22 (22) | 42 |
| 37.3.10 | 37.0 | 3 | 20 s | 18 | yes | no | 22 (22) | 42 |
| 37.2.12 | 36.1 | 1 | 23 s | 15 | yes | not tried (boot only) | 15 (15) | 32 |
| 37.2.12 | 37.0 | 1 | 21 s | 16 | **no** | not tried (boot only) | 17 (17) | 33 |

- **The same signature on both emulator versions and both API levels.** surfaceflinger's
  `RegionSampling` thread aborts in `mapper.ranchu` with
  `Assertion failed: !rcEnc->featureInfo()->hasReadColorBufferDma`. Zygote and system_server then
  restart, about every 15 to 20 s for the whole window. `screencap -p` aborts the same way, so a
  test's screenshots also fail. On 37.0 boot 1, the launcher (abort) and the radio HAL (SIGSEGV)
  also wrote one tombstone each.
- **Boot completion is misleading.** `sys.boot_completed` is reached in 20 to 42 s every time, so
  a boot check alone passes. A suite then fails at random, as an app bug would, when the device
  restarts under it. A crash-looping emulator can also make `am start` report that the launcher
  activity does not exist even though `adb install` succeeded: confirm against a system app before
  blaming the APK.
- **37.3.10's release notes** (developer.android.com, emulator release notes) mention no fix for
  this abort, for gfxstream's colour-buffer DMA, or for SwiftShader.
- **API 35 on 37.3.10** is as clean as on 37.2.12: one system_server for the whole window, no
  tombstone, OmniTerm installed and opened. Two further API 35 boots were cut short and are not
  counted.

## Not tried

- **Other `-gpu` modes.** The test machine has no display, so `swiftshader_indirect` under Xvfb is
  the mode in use. On 37.1.11, `-gpu guest`, `-gpu off` and `-feature -GLDMA` were tried
  (2026-08-01) and did not help. Still untried on any version: `-gpu host` (it needs a real
  display) and the `google_apis_playstore` or 16 KB page-size image variants.
- **Canary 37.4.1.** Not booted.

## What this changes

Nothing in CI: hosted CI stays on API 29 for the Room migration matrix (hosted runners may lack
KVM), and local device suites stay on API 35. `AGENTS.md` records the deferral and the retest
condition.
