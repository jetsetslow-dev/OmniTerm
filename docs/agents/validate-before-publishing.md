# Validate before publishing (gate detail)

Rules live in `AGENTS.md`, "Validate before publishing". Run `./scripts/local-pr-check.sh`, the lean push gate, before each push.
CI runs lint, the unit tests and their repeats, the API 29 migration test, the release SBOMs, the scans and CodeQL on every PR;
the gate runs what CI cannot, cheapest first, and only what the change touches:

1. the secret scan, the relative links in the docs, the scripts' self-tests and workflow guards, the Actions allowlist (read
   live from the repository settings), the duplicate check, the Go library's tests and licences;
2. the vulnerability scans, blocking: GitHub's advisories on both release graphs, the Go modules and packages and the Actions,
   then govulncheck. They run on every gate; no option, record or unchanged input skips them (`scripts/test-local-pr-check.sh`
   fails if one could);
3. the update check, which only reports: its list goes to the dependency lane, in
   `$(git rev-parse --git-path omniterm-gate)/dependency-updates.txt`, and never fails the gate;
4. a compile and every instrumentation test on the API 34+ device `ANDROID_SERIAL` names (API 35 is the target);
5. the fixture suites the changed paths need, through `scripts/device-sweep.sh`;
6. the crash smoke on that device when the change touches an area with screens. It runs last because monkey can reach the
   device's own settings (it once turned airplane mode on and cut the network for the suites after it); the smoke now notes the
   device's settings, keeps the notification shade shut, puts everything back and fails if a setting does not go back.

Docs and the secret checks always run. A step whose inputs (`INPUTS` in the script) do not differ from the base, or have not
changed since it last passed here, is skipped and the summary says so: after a passing run, a fix reruns only what it touches. A
change to what builds the app (Gradle files, the catalog, `tunnel/go.mod` and `go.sum`) reruns every step that builds. The record
of passes lives under `.git/`, never committed; `--fresh` ignores it, `--plan` shows what would run and why, `--no-suites` leaves
step 5 out (say so in the PR).

## Result rules
- Only a gate whose every step passed, or was skipped with its reason, ends "total | passed" with exit 0. A step that fails, a
  gate that a timeout or a signal stops ("stopped by SIGTERM"), a step that ends the gate itself, and a sweep that leaves no
  passing result for a suite it ran all end FAILED with a non-zero exit, in the summary and in `last-run.md`. A step that was not
  run (no device, `--no-suites`) is named in the total ("not run: suites; the rest passed"), never counted as passed.
  `scripts/test-local-pr-check.sh` checks each of these.
- A change to JVM unit tests alone (`app/src/test/`) deliberately does not rerun the device tests, since the device never runs
  that code; PR Check runs and repeats those tests. A change to `app/src/androidTest/` does rerun them.
- `./scripts/local-pr-check.sh --full` runs everything with nothing skipped, the update check blocking: for `main`, before a
  release, or for anyone who wants it. It is no longer needed for each push.

## Machine lock
- On a machine several agents share, the heavy work (Gradle, an emulator, device suites, a Go build, CodeQL, the gate) needs the
  machine lock. Run the gate with `OMNITERM_MACHINE_LOCK=<lock command>` and `OMNITERM_MACHINE_LOCK_OWNER=<your lock name>`.
- A lock you already hold is used and left held, so you keep it for your next heavy job. A free one is taken before the first
  step and released when the gate ends, however it ends. A busy one stops the gate with "nothing ran".
- The command takes `status` (first line "held by <owner> for ..." while held), `try <owner>` (exit 0 once the lock is yours) and
  `release <owner>`.
- Without those variables the gate takes no lock and you must hold it yourself for the whole run. `scripts/device-sweep.sh` never
  takes one: the gate's covers the sweeps it runs, and a sweep you run on its own is yours to cover.
- `scripts/test-local-pr-check.sh` fails if the gate stops taking a free lock first, stops releasing what it took, or releases a
  lock its caller held.

## What PR Check leaves out
- A test part, lint part, the Room migrations, the repeats and the iOS build are not run again when they passed on an earlier
  commit of the pull request (or on main) and nothing they cover has changed since. When only test classes changed, their part
  runs just those. `scripts/already-passed.py` decides; the job **Detect code changes** prints the reason for every check.
- Only a reported success counts. A check that failed, was cancelled, or never started because something before it failed runs on
  the next push, even when it passed on an older version.
- Every file counts for every check unless the script lists it as unrelated, and any doubt runs the check. Workflows and the
  scripts CI runs always count, so a change to them runs everything. A branch behind main reuses nothing of its own.
- A unit test that reads a file outside the app's sources goes into its `READERS`; `scripts/test-already-passed.py` fails otherwise.
- Always run: secret scan, CodeQL, dependency review, the release SBOM check, and the tooling job on any build-affecting change.
  Everything runs in full weekly on main (`codeql.yml`, schedule).
- After the merge, main publishes no prerelease when the app is the same as in the newest release (`scripts/app-changed.py`).
  Changed release steps alone publish nothing either; they first run with the next app change, so test them well before. A new
  file counts as part of the app until its `NOT_IN_APP` lists it.

## Mac jobs that got no machine
- GitHub is short of Apple-silicon Macs: a job that gets none in 15 minutes is cancelled before its first step, with the note "was not
  acquired by Runner". Nothing ran, so it says nothing about the change: neither a pass nor a failure.
- `restart-unstarted-jobs.yml` starts such jobs again, about twice an hour (`scripts/restart-unstarted-jobs.py`; `--dry-run` shows what
  it would do). It leaves a run alone when any job in it ran and failed, or when a newer commit replaced it.
- A new workflow with a Mac job goes into both files; `scripts/test-restart-unstarted-jobs.py` fails otherwise.

## Repeats on one processor
- PR Check repeats every unit-test class the change adds or edits five more times, on one processor only
  (`scripts/repeat-changed-tests.sh`, job **Repeat changed tests on one processor**, `--cpus 1`): a timing-dependent test passed
  PR Check once and then failed main's release build, and a test racing a thread it starts can pass every time on several
  processors and lose on one.
- `.github/workflows/test-gate.yml` holds the unit tests and lint, in parts on several machines; **Build & Test** only collects
  their results. A new part needs no other list: the guards and `scripts/pr-already-tested.sh` read the names there.
- Three machines share the classes (`--part`). Classes that passed there are repeated again once anything else they cover changes.
- Build & Test runs the suite once and does not repeat it (backlog 2026-12-06: the one-processor set alone caught what the
  four-processor set caught; `scripts/test-workflow-guards.sh` keeps Build & Test repeat-free). The push gate no longer runs them.
- Measured on the 91 classes #162 and #163 changed (a 6-core desktop): one repeat took 3 min 27 s on four workers and 4 min 41 s on one
  processor (1.37 times as long), so a change the size of #162's 87 classes needs about 25 minutes of repeats, shared by the three
  machines, plus setup, beside Build & Test.
- Fix such a test's race; never retry it until it passes.

## Checks every gate also makes
- Go modules' licences against Dependency review's `allow-licenses` (`scripts/check-licenses.py`); workflow wiring such as the
  CodeQL Go job setting up the pinned toolchain before CodeQL's init (`scripts/test-workflow-guards.sh`); Scorecard's Dockerfile
  rule: every base image pinned by digest, one digest per image and tag (`scripts/check-pinned-images.py`). Scorecard annotates
  the PR instead of failing a check.
- Vulnerability scans: `scripts/check-dependency-advisories.py` (Dependabot's database and graphs, Go modules and packages
  included, unrated advisories failing) and `scripts/check-go-vulnerabilities.py` (govulncheck on the tunnel library); both also
  run on every PR in required checks. On a PR with no build-affecting change, Dependency review additionally checks main's SPDX
  release graphs, because PR Check's SBOM job skips such PRs; on a build-affecting PR it does not, because PR Check checks that
  PR's own graphs and main's older graph would fail a fix.
- An update Dependabot would propose (`scripts/check-dependency-updates.py`) goes to the dependency lane, or is held in
  `.github/dependabot.yml` with its reason and the condition that lifts it.

## `--full` adds
The update check run first and blocking (a new release fails it in seconds); the unit tests and lint; the changed test classes five
more times on one processor; the forced-refresh dependency verification; CodeQL alerts in Kotlin/Java and Go
(`scripts/local-codeql.sh`: the workflow's CLI version and `security-extended` queries, over the test sources too, which only
main's run compiles; it fetches the workflow's Java and Go bundles itself into the repository's gitignored toolchain folder,
checked against their digests, installs nothing on the host, and stops with a clear message when the CLI it finds is another
version; `--fetch-only` fetches and checks without analysing). Bump the CLI pin and both digests in that script with the
`github/codeql-action` pin in `codeql.yml`. It also makes the release build the release workflow makes (R8 on both flavors, the
Play bundle, one open-source APK per architecture plus the universal one) and checks it with `scripts/verify-release-apks.py`, as
the workflow does before it uploads; the workflow guards keep that check ahead of every upload.

## Vulnerability exceptions
A vulnerability with no usable fix passes only through an entry in `.github/vulnerability-exceptions.toml`. An agent may add one
without asking first, strictly under the rules in that file's header and `AI_FIRST_DEVELOPMENT.md` (no working fix, at most 30
days, a backlog row, listed under "Vulnerability exceptions" in the PR body); never when a fix works.

## Duplicate code
Do not copy a block of code to reuse it: extract the shared code and move every copy onto it. `scripts/check-duplicates.py` fails
the gate and CI on a new copied block. Its baseline (`scripts/duplicate-code-baseline.json`) is empty; only `--update-baseline`
adds to it, and that needs the reviewer's agreement.

## Test credentials
Test and example credentials must not have the shape of a real provider key (`tskey-auth-...`, `ghp_...`, `AKIA...`, `xoxb-...`,
`sk_live_...` and the like) anywhere in the repository, because GitHub's secret scanner alerts on that shape publicly even when the
value is made up. Build such a value from parts (`"tskey-" + "auth-..."`) or drop the prefix where the code does not read it.
