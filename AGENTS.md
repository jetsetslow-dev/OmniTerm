# OmniTerm working agreements

Every contributor and tool (Claude Code, OpenCode, Codex, others) follows this file; `CLAUDE.md` imports it (`@AGENTS.md`).
Never copy rules into another file; extend this one or `docs/agents/`.

## GitHub publishing and review identities

- Author and reviewer are different GitHub accounts. Open PRs and push only as your author account; a reviewer account never
  creates a PR, publishes a commit or gives an automated approval. Your account names go in your own local, uncommitted
  instructions (`CLAUDE.local.md`, `AGENTS.local.md`, or your tool's global file), never in this file.
- Before creating/updating a PR verify the authenticated GitHub login is the author account. Before pushing verify the Git
  transport (not only the `gh` account) authenticates as it too; they can differ.
- Human commit author and committer: the identity tied to the author account. Preserve legitimate bot attribution and
  verified signatures. Check the published commit's GitHub attribution. Never rewrite correct history to repair a PR author.
- GitHub cannot change a PR's author: replace a wrongly authored PR, link its discussion, require fresh independent review of
  the final candidate. Keep code-owner, stale-review and last-push approval protections.
- main requires every PR commit signed, enforced only at merge. Before merging another branch into a PR branch check each
  incoming commit: `gh api repos/{owner}/{repo}/commits/<sha> --jq .commit.verification.verified`. Removing an unsigned
  commit means rewriting the branch, which dismisses approval.

## Frequent recoverable checkpoints

- Commit and push completed, validated checkpoints often; never pile up an uncommitted worktree. Validation and PR-head
  monitoring below still apply; never bypass them to publish a checkpoint.
- Keep `WORK_PROGRESS.md` on the working branch (fixes done, remaining work, reproducible validation commands, exclusions,
  pending CI), updated in the same checkpoint as the code.
- Tracked docs stay sanitized: no credentials, private host details, local session IDs, copied private logs. Local-only paths
  and operational notes go in the private handover docs; deleting later does not remove them from Git history.
- Before an authorized merge to `main`, move the tracker into the private handover and remove `WORK_PROGRESS.md` from the merge
  tree. Keep permanent user-facing docs and regression tests in the repository.
- On resumption inspect the actual branch, commit, worktree and exact-head PR checks; a note that a push or validation
  started is not proof it finished. Never merge or release only because a checkpoint is pushed or green.

## External continuation retries - every AI session

Before establishing or changing a schedule: read `docs/agents/continuation-schedule.md` (systemd units, commands).

- Standing requirement for every AI session (Codex, Claude Code exception below, others). At startup or resumption verify or
  establish an external schedule BEFORE long-running work; do not wait until the limit is hit.
- Send the literal message `continue` to that exact session every 30 minutes, rate limit visible or not, through quota/reset
  windows. It resumes authorized work only: no bypassing quotas, buying capacity, approving actions or authorizing more work.
- The scheduler runs outside the AI turn/client (prefer a persistent `systemd --user` timer). An in-agent sleep loop,
  promise to retry, or timer owned by the rate-limited agent is not enough.
- Target a stable session/thread ID via the client's supported queue/resume mechanism; unique repository/client/session timer
  name; reuse a matching timer, no duplicates. Never use `--last`, overwrite another session's timer, start a competing
  session in the same worktree, or type blindly into the focused window.
- Check the installed client's help first. Codex: `codex queue --thread <exact-session-id> --message continue`. Other
  clients: their own verified session-targeted mechanism; never copy another client's command or session ID. If scheduling
  or addressing the session is impossible, report the precise limitation; never claim retries are active.
- Verify the enabled timer, next run and queue acknowledgement; record unit name, target session, interval, status/log and
  stop commands in the handover. No credentials in committed files or service logs; local session IDs stay in local
  units/private handovers, never committed templates.
- `continue` = resume the current authorized task from saved state; never restart it or undo newer user instructions. Keep
  durable notes (changes, running jobs, exact test/PR heads, failures, remaining work). Never report an interrupted validation
  as passing. `continue` never answers a request for approval or missing user information.
- Keep the schedule active while authorized work remains, rate-limit pauses included. Disable it when the person directing the work says stop, the
  session is retired or work is genuinely complete, without waiting for a tick.
- A `continue` (even already queued) after all authorized work and validation are complete: stop, disable that exact session's
  schedule, verify inactive, report completion briefly, end the turn. No invented follow-up work, broader review, reopened
  tasks, new goals or recreated timer; only a new substantive request authorizes new work.
- Check completion before establishing a schedule on resumption. Never label unfinished or blocked work complete to stop
  retries; never stop another session's schedule.
- A user timer needs the machine and user service manager running. Never enable lingering, change login policy or weaken
  sandbox/approval controls silently. Not every third-party client reads `AGENTS.md`; point other entrypoints to this file.
- Claude Code exception: no 30-minute schedule; it resumes after usage-limit resets on its own (plus any local resume
  watcher you run). Every other rule here still applies. Codex keeps the schedule mandatory.

## Pull request lanes

Before opening a security or dependency PR, or running the sweep: read `docs/agents/pr-lanes.md`.

- App PRs: features and fixes, one per finished unit, opened as soon as it is done. No dependency update rides along unless the
  feature needs it; the PR body then says why.
- Security PRs: a reachable vulnerability with a fix ships alone, same day, ahead of everything else.
- Dependency/tooling PRs: Dependabot's own, merged alone once CI passes. A test or build tool never blocks an app or security
  PR. A runtime library a feature relies on also runs that feature's device suites before merge.
- Every PR body has a `Lane:` line: `app`, `security` or `dependency/tooling`.
- Test at the source: a unit or dependency update runs its own device/fixture suites before it counts as done; a release only
  re-confirms. `ANDROID_SERIAL=<serial> ./scripts/device-sweep.sh`. `scripts/device-suites.toml` is the one path-to-suite map; a
  new `E2e*` suite, area or covered path goes into it in the same PR (`scripts/change-scope.py check` fails on drift).
  `scripts/crash-smoke.sh` runs last, on its own clean install, and never reruns after a failure.

## Release freeze

- "Release" = the automatic `main` prerelease (`docs/RELEASE_RUNBOOK.md`). While that PR ships, new requests go to the next
  PR, except a security fix or a maintainer's "in this PR". A release re-confirms; it is not where testing starts.
- Make a stable (production) tag only when a maintainer says "prod release".

## Validate before publishing

Before publishing: read `docs/agents/validate-before-publishing.md` (gate steps, machine lock, `--full`, scans, CI repeats,
vulnerability exceptions, test-credential shapes).

- Before each push run `./scripts/local-pr-check.sh` (lean gate: only what the change touches, cheapest first). `--full` is for
  `main`, before a release, or on request.
- Only a gate with every step passed or skipped-with-reason ends "total | passed", exit 0. A failed step, a timeout/signal
  stop, or a sweep with no passing result for a suite it ran ends FAILED non-zero. A step not run (no device, `--no-suites`)
  is named "not run", never counted as passed.
- Heavy work (Gradle, emulator, device suites, Go build, CodeQL, the gate) needs the machine lock on a shared machine.
- Never report a suite as passing if Gradle excluded or skipped part of it; name every platform-specific exclusion and the
  gate that covers it.
- Keep `scripts/local-pr-check.sh` aligned with `.github/workflows/android-pr-check.yml` when build, test, lint, migration,
  SBOM, signing-input or dependency-verification behavior changes. Run `git diff --check` and `git diff --cached --check`
  before committing.
- Never retry a flaky test until it passes; fix its race. Never copy a code block: extract it (`scripts/check-duplicates.py`;
  only `--update-baseline` adds to its empty baseline, with the reviewer's agreement). No-fix vulnerabilities, key-shaped test
  credentials: see the doc above.
- App UX and saved-server identity rules: read `docs/agents/app-rules.md` before touching progress states, scrollable popups,
  or add/edit/clone/import/restore of servers.

## Open every screen you touched on a real device

Before the final commit of any UI, parsing or screen-read state change: read `docs/agents/device-validation.md`.

- JVM tests are not evidence a screen opens. Install the debug APK on an API 34+ device/emulator and open EVERY screen the
  change can reach, not only the ticketed one.
- Use only the disposable fleet (`scripts/test-hosts.sh up`) and `E2eLabHostProvisioner`; never a personal or production host.
  The repository's fleet is the default, a personal lab the override; parameterize contributor-only paths/accounts/ports.
- `E2eAppSurfaceStressTest` is the required route/subtab/theme/rotation sweep. Every `E2e*` suite is opt-in: a plain
  `connectedAndroidTest` skips them yet reports BUILD SUCCESSFUL. State the arguments and executed/skipped counts.
- Provision and exercise in one invocation (Gradle reinstall wipes seeded data) or install once and drive `am instrument`.
- A device-only regression test must be seen failing for the expected reason on unfixed code. Tests assert only facts from
  repository-controlled fixtures. Never put a secret on a command line; use `./scripts/test-hosts.sh suite ...`.
  Say untested for what cannot be faked (real FIDO2 keys, USB serial adapters).
- Pure coroutine/parser/ordering/state-machine guarantees go in plain JVM tests, not Robolectric or instrumentation.
- Exclude Robolectric native-runtime classes at discovery on Linux ARM64; required x86_64 CI must run them.
- Room migration matrix: required CI on API 29; also API 35 locally on a KVM x86_64 host. Do not raise CI's API level. API
  36/37 stay deferred until a stable emulator newer than 37.1.11 boots them reliably.
- Android regexes use ICU: escape every literal brace/bracket; device-verify UI-reachable regexes.
- Never wrap production work on real IO/Default dispatchers in `runTest`. Fix synchronization, not timeouts or reruns.

## Dependency, checksum and supply-chain policy

Before changing dependencies, plugins, catalogs, repositories or SBOMs: read `docs/agents/dependencies.md`.

- Gradle verification is strict: SHA-256 and SHA-512 for every artifact, POM and module-metadata file. Never disable
  verification, delete a failing component or add a broad trust rule to pass.
- Regenerate with `./scripts/refresh-verification-metadata.sh --write`, review the diff, then `--verify` (forced fresh
  resolution). A warm cache is not evidence.
- Keep root `build.gradle.kts` security substitutions and the trusted-main Dependabot metadata workflow. No workflow may use
  `pull_request_target`.
- Inspect `.github/dependabot.yml`, open dependency PRs and the update job together; respect holds and dedicated review for
  user-visible network/SSH/ads/consent majors. Fix recurring incompatibilities in the config; do not keep closing PRs.
- Pin Actions to full SHAs; keep dependency review/submission, CodeQL, Scorecard, secret scanning and release SBOM gates.

## Release and publishing safety

- Debug publishing (`.github/workflows/android-debug.yml`) stays separate from production, builds reviewed `main`, defaults to
  dry-run, uses only `debug-*` tags, never uploads to Google Play. Debug APK signing and
  verification before upload: `docs/agents/dependencies.md`.
- Preserve branch protection, signed commits, required reviews and required checks; never weaken them to pass a PR.

## PR monitoring and CI failure discipline

- After every push monitor all checks of that exact head to a terminal state; a push is not completion, pending is not green.
- On failure read the exact failed job and logs before editing. Separate source/test failures from runner, memory,
  dependency-verification, signing, artifact, SBOM, release-only and security-analysis failures.
- Fix the cause, validate the final tree locally, push a new head, monitor the replacement. Never rerun an unchanged failed
  workflow; state what changes next and what result ends the loop.
- The PR is incomplete until its exact final head passes Build & Test, Room migrations, release SBOM generation, CodeQL,
  dependency review, Scorecard/repository security checks and every platform/release job selected for it.
- No device/emulator: preflight reports the migration matrix deferred; hosted CI must pass it before merge. Never merge on
  local ARM64 results alone. Record unavailable validation explicitly; never treat a skipped, cancelled, superseded or
  unstarted job as passing. Keep PR unit/lint heap equal to the release gate (`-Xmx4g`) unless evidence changes both.
