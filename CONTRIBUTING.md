# Contributing to OmniTerm

Contributions are welcome under the GPL-3.0. For a security vulnerability, do not open an issue; follow [SECURITY.md](SECURITY.md).

By contributing you agree that your contribution is licensed under the GPL-3.0 and that the project owner may also license it under other terms.

## Development workflow

1. Branch from `main` using a descriptive name such as `fix/terminal-resize` or `feature/ssh-option`.
2. Keep changes focused and add regression tests for behavior changes.
3. Run the smallest relevant tests while you work, for example:

   ```bash
   ./gradlew testOpenSourceDebugUnitTest --tests '<TestClass>' --no-daemon
   ```

4. Before you push, run the push gate with an Android 14 or later device or emulator attached:

   ```bash
   ANDROID_SERIAL=<serial> ./scripts/local-pr-check.sh
   ```

   It runs what the pull request's checks on GitHub cannot (the vulnerability scans, the app's
   instrumentation tests and crash smoke on your device, and the device suites your change needs
   against the repository's test hosts), and only what your change touches. The unit tests, lint,
   the release build and CodeQL run on GitHub. Without a device it says what it could not run.
   `./scripts/local-pr-check.sh --full` runs everything locally. To run the device suites for one
   part of the app on their own: `ANDROID_SERIAL=<serial> ./scripts/device-sweep.sh --area <area>`
   (`--list` shows them). The test hosts' tailnet key and Nebula certificates last a day: a suite
   that needs one that has run out is reported "not run: fixture credentials expired" with the
   `./scripts/test-hosts.sh` command that renews it.

5. Open a pull request explaining the user-visible behavior, risks, test evidence, and screenshots for UI changes, with its lane: an app change, a security fix (alone, nothing else in it), or a dependency or tooling update (on its own, apart from app changes).

Pull requests must pass build/tests, lint, dependency review, secret guards, and CodeQL where applicable. Do not commit credentials, keystores, service-account JSON, production ad IDs, host inventories, or captured terminal output containing secrets. Use synthetic fixtures rather than sanitized copies of deployed infrastructure.

## Vulnerability scans

Every pull request is checked for known vulnerabilities in everything the app ships, not only in the dependencies it changes. A vulnerable dependency that is already on `main` fails your pull request too, so please fix it there or wait for the fix.

- **govulncheck** ([golang.org/x/vuln](https://pkg.go.dev/golang.org/x/vuln/cmd/govulncheck)) reads the [Go vulnerability database](https://vuln.go.dev) and fails when the VPN tunnel library (`tunnel/`) can actually call vulnerable code. It runs in the **Review dependency changes** check.
- **GitHub's advisory database** is asked about the tunnel library's Go modules and packages, the pinned GitHub Actions (also in **Review dependency changes**) and the Maven libraries in both release builds (in **Validate release SBOM generation**). Moderate, high and critical advisories fail, and so do advisories that have no severity rating yet. Low ones are printed as warnings.
- The same checks run every Monday on `main`, so a vulnerability found after a merge shows up there first, and before every release publishes anything ([release runbook](docs/RELEASE_RUNBOOK.md#vulnerability-scan-before-publishing)). `./scripts/local-pr-check.sh` runs them before you push, every time.

**When a scan fails**, its log names the vulnerability's ID, the dependency and version, and the version that fixes it. Raise the dependency to that version or later: for the tunnel library, `go get <module>@<fixed version>` and `go mod tidy` in `tunnel/` (for an indirect module, the module that brings it in may need raising instead), then `./scripts/test-tunnel.sh`; for a Maven library, the version in `gradle/libs.versions.toml` and the checksums (`./scripts/refresh-verification-metadata.sh --write`); for an Action, its pinned commit. A finding in the Go standard library is fixed by raising `GO_VERSION` and its checksums in `scripts/go-toolchain.sh`.

**When there is no fix yet**, only an entry in [`.github/vulnerability-exceptions.toml`](.github/vulnerability-exceptions.toml) lets the check pass, for a limited time. It is a security control: every entry needs the maintainer's approval (the file's code owner), and the file's header lists the fields each entry needs. Do not add one to get a pull request through; ask in the pull request instead.

## Terminal changes

Terminal behavior is stateful and timing-sensitive. Include tests for chunk boundaries, malformed/truncated input, resize during alternate-screen use, reconnect/close races, UTF-8, and tmux control-mode framing as relevant. Update the [compatibility matrix](docs/TERMINAL_COMPATIBILITY.md) when support changes.

## Releases (maintainers)

Do not edit `versionCode`, push `main` and a release tag together, or move an existing release tag. Packed SemVer and the automated prerelease/production flow are documented in the [release runbook](docs/RELEASE_RUNBOOK.md). Use `scripts/release.sh` for a production tag after the `main` prerelease succeeds.
