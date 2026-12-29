# Release runbook

OmniTerm uses packed SemVer as the only version source of truth:

```text
versionName = MAJOR.MINOR.PATCH[-SUFFIX]
versionCode = MAJOR*10,000,000 + MINOR*100,000 + PATCH*100 + BUILD
```

Prereleases use build slots 1–98 (the suffix's trailing number, or 1); the suffix-free production release uses slot 99. For example, `v1.2.3-rc.2` is `10200302` and `v1.2.3` is `10200399`. Limits are major ≤ 200, minor ≤ 99, patch ≤ 999.

The public Git history was intentionally reset after `v0.9.239` to remove credential-bearing infrastructure fixtures. The release resolver retains `v0.9.239` only as a logical Play versionCode baseline when no release tags exist; old commits, tags, and release entries are not provenance inputs for the fresh repository.

## Normal flow

1. Merge or push a tested commit to `main`. The aggregate CodeQL workflow analyzes the code and makes sure both flavors were tested and linted: it reuses the pull request's result when main holds exactly the same files (`scripts/pr-already-tested.sh`) and runs the tests itself otherwise. Signed files are always built from main, never taken from a pull request. Only its successful completion starts the automatic prerelease. Its tag is deterministic for that SHA (for example `v1.2.3-main.1`), so rerunning the workflow does not allocate a new version.

   A commit that leaves the app as it was in the newest published release (documents, tests, checks, the release workflow itself) publishes nothing: the run ends green after its first job, **Look for changes to the app**, which prints the reason (`scripts/app-changed.py`). It compares with the newest published release, so an app change whose own release failed goes out with the next merge.
2. Confirm the Android build/tests, provenance attestation, internal Play upload, and GitHub prerelease all succeeded.
3. From a clean local `main` exactly equal to `origin/main`, run:

   ```bash
   ./scripts/release.sh
   ```

   The script requires a fully published prerelease for the same SHA and base version, then promotes it to the suffix-free build-99 tag. It pushes only the tag and never pushes `main`, which prevents duplicate branch-plus-tag release races.

   When `main`'s newest commit published nothing because the app had not changed, make its prerelease first with `./scripts/release.sh --prerelease main.1` (a manual run always builds), then promote that one.
4. Verify the internal Play release and install the open-source APK. Promote to wider Play tracks in Play Console only after smoke testing.

For an explicit version use `./scripts/release.sh --tag vMAJOR.MINOR.PATCH[-SUFFIX]`. For an additional prerelease line use `./scripts/release.sh --prerelease rc.2`, which starts a manual run of the release workflow from `main`; a pushed prerelease tag is refused, because the `testing` environment accepts `main` only. The helper refuses non-increasing versions and existing tags.

## Release freeze

A release, in this project's day-to-day sense, is the automatic `main` prerelease: a pull request is gated, merged, and its `main` commit becomes the prerelease (step 1 above). While that pull request is being shipped:

- New requests go to the next pull request. Two exceptions: a security fix (which ships as its own pull request, ahead of everything), or when a maintainer says "in this PR".
- The release re-confirms; it is not where testing starts. Each unit and each dependency update already ran its own device and fixture suites (`scripts/device-sweep.sh`, see [AGENTS.md](../AGENTS.md#pull-request-lanes)). The release runs the push gate on the final head and, where its units' areas meet, the sweep for those areas once more.
- A stable (production) tag (step 3 above, `./scripts/release.sh`) is made only when a maintainer says "prod release".

## What a release publishes

Google Play gets the bundle. The GitHub release gets the open-source app as one APK per architecture, `OmniTerm-OpenSource-<tag>-arm64-v8a.apk`, `-armeabi-v7a.apk` and `-x86_64.apk`, next to the universal `OmniTerm-OpenSource-<tag>.apk` (the build passes `-Pomniterm.abiSplits=true`; 32-bit x86 is not built). Every APK carries the release's own versionCode, the same as the bundle's: Play never receives these APKs, so per-architecture offsets buy nothing, and equal codes let a phone move between the universal and its own APK in either direction. Before anything is hashed, attested or uploaded, `scripts/verify-release-apks.py` checks each file's package, version name and code, that it holds native code for exactly the architectures its name says, and that every APK is signed by one certificate; `scripts/test-workflow-guards.sh` keeps that step ahead of the uploads.

## Vulnerability scan before publishing

Every run of the release workflow (the automatic `main` prerelease, a tag push, and a manual dispatch, dry runs included) first runs the **Scan for known vulnerabilities** job on the exact commit it would publish: govulncheck on the Go tunnel library (`scripts/check-go-vulnerabilities.py`), and GitHub's advisory database on both release Maven graphs, the Go modules and packages and the pinned Actions (`scripts/check-dependency-advisories.py`). They are the same checks every pull request runs (see [CONTRIBUTING.md](../CONTRIBUTING.md#vulnerability-scans)). The job reads only; it has no environment and no secrets. The build job waits for it, so a finding stops the release before the build job asks for its environment (and production's approval), decodes a secret, or uploads anything. `scripts/test-workflow-guards.sh` keeps it that way.

When the scan blocks a release:

1. Open the failed job's log. It names each vulnerability's ID, the dependency and version, and the version that fixes it.
2. Raise the dependency to the fixed version or later in a pull request, as CONTRIBUTING.md describes (for the Go library: `go get <module>@<fixed version>`, `go mod tidy` in `tunnel/`, then the tunnel's tests and device suites). Merge it; its `main` commit starts a new prerelease, and a production tag then promotes that one. Rerunning the blocked run scans the same commit again, so it fails again.
3. Only when no usable fix exists (none is released, or the fix breaks the app as a failing test or device suite shows), add an entry to `.github/vulnerability-exceptions.toml` under the rules in its header. The maintainer approves it as the file's code owner; an AI agent working for the maintainer may add one under the delegation in [AI_FIRST_DEVELOPMENT.md](../AI_FIRST_DEVELOPMENT.md). The entry expires; plan the fix before it does.

A finding also shows on `main` in the weekly Dependency review run, usually before a release meets it.

## Publication transaction and retries

CI creates or updates a GitHub **draft**, uploads the AAB and matching R8 mapping directly to Play, then a separate finalization job publishes the GitHub Release. A Play failure therefore leaves a draft and never presents the APK as successfully shipped. If only finalization fails, use **Rerun failed jobs** so the Play upload is not repeated. A rerun after full success sees the published release marker and skips the external uploads.

No distributed workflow can infer whether Play accepted an upload if the runner dies before receiving or recording the API response. In that rare state, inspect Play Console for the resolved `versionCode` before retrying the release job. If it exists, finalize the matching draft without uploading again; otherwise rerun. Never guess or use a second tag with an aliased versionCode.

Do not delete or move release tags or their GitHub Releases. They are immutable audit records, and the published-versus-draft state is what makes old workflow reruns safe and idempotent.

## Dry runs and break glass

- Manual dispatch with `publish_artifacts=false` builds and tests with throwaway signing material; it does not publish.
- `version_code` is only for recovery after an out-of-band Play Console upload. It bypasses the monotonicity guard, so compare against Play's highest used code first and record the reason.
- If a legacy workflow published GitHub before Play failed, the published marker is not proof of Play upload. Check Play Console before rerunning or use a new strictly higher version.

## Required environments and secrets

Use `testing`, `production`, and `dry-run` GitHub Environments. Store the signing/password, AdMob, Play service account, and stable debug-keystore secrets only in the environments/jobs that need them. Leave `ADMOB_TEST_DEVICE_IDS` unset in production. Protect the production environment with a maintainer approval and restrict deployment branches/tags: `testing` to `main` only (it holds the signing key and has no approval, and a run started by a tag uses the workflow file of the tagged commit, reviewed or not), `production` to `main` and `v*`.

Repository settings that must be configured outside Git are listed in [REPOSITORY_SECURITY.md](REPOSITORY_SECURITY.md).
