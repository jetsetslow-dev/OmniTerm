# Dependencies, checksums, Dependabot, debug publishing (detail)

Rules live in `AGENTS.md`, "Dependency, checksum and supply-chain policy" and "Release and publishing safety".

## Checksum verification
- Gradle dependency verification is strict. `gradle/verification-metadata.xml` is a security boundary, not generated noise: keep
  SHA-256 and SHA-512 checksums for every resolved artifact, POM and module-metadata file. Never disable verification, delete a
  failing component, or add a broad trusted-artifact rule merely to make resolution pass.
- A warm Gradle cache is not evidence the metadata is complete. Whenever a dependency, plugin, version catalog, dependency
  substitution, repository, benchmark dependency or CycloneDX tool changes, regenerate against forced fresh resolution with
  `--write-verification-metadata sha256,sha512 --refresh-dependencies`.
- Resolve every affected graph while writing: buildscript/plugin classpaths, parent POMs and module metadata, both Open Source and
  Play Store variants, unit and instrumentation tests, lint/build tooling, the benchmark module, and both CycloneDX release
  configurations (`playStoreReleaseRuntimeClasspath` and `openSourceReleaseRuntimeClasspath`).
- Generate both release graphs separately through `.github/cyclonedx.init.gradle.kts`, setting `SBOM_CONFIGURATION` for each,
  because debug compilation does not resolve the dependencies that ship in release artifacts.
- After regeneration, rerun the same graphs with strict verification and `--refresh-dependencies` but without
  `--write-verification-metadata`. A successful warm-cache build alone is insufficient.
- Review the metadata diff: it must correspond only to intended graph changes; investigate unexpected repositories, versions,
  duplicate artifacts, disappearing checksums or large unrelated churn before committing.
- Keep security substitutions in the root `build.gradle.kts` intact. The vulnerable and patched coordinate strings are deliberately
  split so Dependabot cannot rewrite the vulnerable-version match into a useless identity substitution.
- Use `./scripts/refresh-verification-metadata.sh --write` to regenerate and `--verify` for a non-mutating forced-refresh check.
  Keep local and CI dependency resolution aligned through this script, not partial one-off Gradle commands.

## Dependabot
- Inspect `.github/dependabot.yml`, all open dependency PRs and the Dependabot update job together. Respect compile-SDK holds,
  CodeQL/Kotlin compatibility holds, action startup-failure holds and the dedicated-review requirement for user-visible
  network/SSH/ads/consent major upgrades.
- Fix recurring incompatibilities in `.github/dependabot.yml`; do not repeatedly close equivalent PRs and wait for Dependabot to
  recreate them.
- Dependabot cannot safely author complete Gradle checksums. Preserve `.github/workflows/dependabot-verification-metadata.yml`: it
  reads only the version catalog and never trusts metadata from the bot PR, regenerates on trusted `main` without executing PR
  code, checks every checksum it adds against the file Google Maven, Maven Central or the Gradle Plugin Portal serves
  (`scripts/verify-new-checksums.py --additions-only`: only added checksums, nothing removed, no setting changed), and uploads the
  file as the 7-day artifact `verification-metadata-<PR head SHA>`. It holds no write permission and opens no PR: a PR the workflow
  token opens gets no CI, needs a manual merge, and went stale every time Dependabot recreated its own (#207 was merged into a
  closed PR). It runs on `pull_request`: GitHub blocks `pull_request_target` in public repositories by default since 2026-12-02
  (startup_failure, no job, no check), so no workflow may use it (`scripts/test-workflow-guards.sh` keeps all of this). Keep it
  scoped to Gradle Dependabot branches.
- The maintainers' dependabot keeper, a scheduled job outside GitHub, takes that artifact for the PR's exact head, checks it again
  the same way, and pushes one signed commit onto Dependabot's branch, fast-forward only, so CI runs; it then
  keeps that edited PR up to date with `main` (Dependabot stops rebasing a PR others pushed to). It never approves or merges. Fix a
  checksum by hand the same way: only added entries, each checked with `scripts/verify-new-checksums.py`, in one signed commit.
- main requires every commit in a PR to be signed, enforced only at merge time. Before merging another branch into a PR branch,
  check each incoming commit with `gh api repos/{owner}/{repo}/commits/<sha> --jq .commit.verification.verified`. An unsigned commit
  can only be removed by rewriting the PR branch, which dismisses its approval.
- Keep GitHub Actions pinned to full commit SHAs and retain dependency-review, dependency-submission, CodeQL, Scorecard and
  secret-scan gates. A version bump is incomplete until these checks and the two release SBOM graphs pass on the exact final head.

## Debug publishing
- Keep manual debug publishing separate from production release automation in `.github/workflows/android-debug.yml`. It must build
  reviewed `main`, default to a non-publishing dry run, use only `debug-*` tags, and never upload to Google Play.
- A published debug APK uses the stable `ANDROID_DEBUG_KEYSTORE_BASE64` secret from the `debug` environment and requires a
  successful exact-SHA main gate. Dry runs use an ephemeral key.
- Verify the APK signature (a published APK must carry the stable debug key's certificate, `DEBUG_CERTIFICATE` in the workflow), package ID, version name/code, debuggable flag and SHA-256 checksums before uploading or creating a
  GitHub prerelease.
