# Pull request lanes and the device sweep (detail)

Rules live in `AGENTS.md`, "Pull request lanes" and "Test at the source".

## Security PR recipe
A reachable vulnerability with a fix ships alone, the same day, ahead of everything else. Make the smallest change that takes
the fixed version:
- Go module: `go get <module>@<fixed>` and `go mod tidy` in `tunnel/`.
- Maven library: the catalog version, then `./scripts/refresh-verification-metadata.sh --write`.
- Action: its pinned commit.
Then run the device suites of the areas that library touches (`scripts/device-sweep.sh`), the push gate, the PR, CI. Nothing
else goes in it.

## Dependency and tooling PRs
- Dependabot's own, merged on their own once CI passes.
- Gradle updates arrive as separate PRs for what ships (`gradle-runtime`, `gradle-runtime-major`) and for test and build tools
  (`gradle-tooling`, `gradle-tooling-major`); `scripts/change-scope.py check` keeps that list equal to the map's.
- A runtime library a feature relies on (the tunnel's Go modules, SSH, SMB, FTP and WebDAV, SNMP, biometrics) also runs that
  feature's device suites before the merge, on the PR's branch: `ANDROID_SERIAL=<serial> ./scripts/device-sweep.sh` picks them
  from the changed paths and catalog entries.
- A test or build tool never blocks an app or security PR: the push gate only reports its update, for this lane.

## Device sweep
- `ANDROID_SERIAL=<serial> ./scripts/device-sweep.sh` runs the suites the branch's changes need; `--area <area>`,
  `--suite <name>` or `--all` choose instead, `--list` shows them.
- It never picks a device, installs from clean, keeps the screen on, closes dialogs that steal focus, provisions the lab host
  once, and prints a table: suite, arguments, executed, skipped, failed.
- It reruns a suite once only for a known device-side setup failure (`setup_failures` in the map), labelled in the table; any
  other failure stands.
- `scripts/device-suites.toml` is the one map from changed paths and libraries to suites, read by the sweep and the push gate.
  A new `E2e*` suite, area or covered path goes into it in the same PR. `scripts/change-scope.py check` (in the gate and PR
  Check) fails on a suite whose class, test or opt-in is gone, a fixture name `test-hosts.sh` does not fill in, or a Dependabot
  tooling group that differs from the map.
- The crash smoke, `scripts/crash-smoke.sh` (fixed monkey seeds, surface stress, predictive back, rotation, font scale and
  process death; fails on any FATAL exception or ANR), is a script suite in the map that every area with screens lists. The
  sweep runs it last, on its own clean install, with `ANDROID_SERIAL` set and no arguments, and never runs it again after a
  failure. Until the script is on the branch, the sweep and the gate say so and skip it.
