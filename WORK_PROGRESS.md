# Combined app batch (app lane, 2026-12-21)

Branch `app-batch-dec21`: one pull request that carries the next set of app changes. One section per part follows
(the terminal copy section after them is the first part). Validation of the combined tree: see the pull request.

## Back button, tab restore and scroll position (`nav-jumps`)

- Lists keep their scroll position, filters and expanded rows when you leave a screen and come back (tabs and the
  screens Back returns to); a screen that Back closed opens fresh.
- After Android kills the app in the background it reopens on the tab and subtabs you left, while it is still on Hosts.
- Lists that re-sort on refresh (Monitor processes, the alerts popup) stay anchored at the top; the Hosts list keeps its
  position through a filter that briefly matches nothing.
- Back from any tab goes to Hosts, then exits, instead of walking back through every tab swiped past (droppable last
  commit if the old behaviour is preferred).
- Not fixed, product choices: Monitor/Files switching host when the selected one goes offline, the empty-state subtab
  jumps, Back during the exit animation.
- Tests: `NavigationHistoryTest`, `NavSnapshotTest`, `ScreenStateRetentionRobolectricTest`, two cases in
  `TerminalNavigationRobolectricTest`; each seen failing on the unfixed behaviour first.

## Restore and App Lock ordering (`fix-restore-applock-race`)

- A backup restore now waits for the start-up security read, and applying a restored App Lock reads settings before it
  sets the lock state, so a restored lock is engaged at restore completion on a slow runner.
- Test: `HistoryBackupRobolectricTest.restoredAppLockEngagesNowAndPendingWritesDoNotOverwriteIt`, shown failing 3 of 3
  with the wait and the reorder removed, then repeated on the fix in both flavours.

## Battery: session service and wake lock (`oc-bg-wakelock`)

- The session service and its wake lock stop when no session is live, including a session waiting for Reconnect; a
  session reconnecting on its own keeps them.
- "Keep the CPU awake for sessions" is a setting, off by default; the lock is released after 15 minutes with the screen
  off and no output. Background checks sleep until the next check is due.
- A refused long-operation service start is shown to the user; the MCP server restarts after process death when on and
  stops quietly if Android refuses the restart.
- Tests: `SessionKeepAliveServiceTest`, `McpServiceRobolectricTest`, `SessionWakeLockRobolectricTest`,
  `BackgroundLoopPolicyTest`, `LongOperationServiceRobolectricTest`, `LatestRunTest`.
- Not in this part: the widget's 30-minute `updatePeriodMillis` wake-ups.

## Wake-on-LAN from the Hosts screen (`oc-host-wol`)

- Each saved host has a Wake-on-LAN entry; a host without a target opens the editor prefilled, and the MAC is read over
  SSH with read-only commands (Linux, macOS, Windows) for the user to confirm; nothing is saved until Add.
- Only a strict IP address is interpolated into a remote command; multicast, broadcast and all-zero MACs are refused.
- Tests: `WakeOnLanTest`, `WakeOnLanRobolectricTest`, `HostListTest`.
- An offline host's card offers Wake itself (or "Set up Wake-on-LAN…" without a target) in both card sizes. After the
  packet went out the card says "Wake packet sent — checking…" and the host is checked again for up to three minutes, so
  the card turns online by itself. Test: `HostCardStatusRobolectricTest`.
- Untested on real hosts: Windows, macOS, FreeBSD.

## Home-screen widget (`oc-bg-widget`)

- Rows show the data age; data older than an hour turns grey with "stale"/"no data", and the title counts only fresh
  hosts. With "Hide sensitive info" on, rows show "Host N" and a status dot only; turning it off restores recycled rows.
- Tests: `WidgetRowModelTest`, `WidgetRowRecycleRobolectricTest`, `WidgetRenderOutcomeTest`, `AgeTextRobolectricTest`.

## Crash handling and StrictMode (`oc-bg-crash`)

- A fatal VM error (such as out of memory) ends the app as a normal crash after being recorded in Crash history; debug
  builds log main-thread violations with StrictMode; the README states database version 37.
- Tests: `CrashGuardRobolectricTest`, `CrashGuardSourceTest`, `StrictModePolicyTest`, `ReadmeSchemaVersionTest`.

## Editor drafts and contrast (`oc-ui-consist-1`)

- The VPN, port-forward, cron, SNMP, Proxmox, alert-rule and bulk-edit editors keep their draft in memory through
  rotation, and Back or a tap outside asks before discarding changes; code-editor and on-accent colours meet contrast on every theme.
- Tests: `EditorDraftRotationTest`, `DraftSaveableSourceTest`, `AutomationEditorDraftsTest`, `CodeEditorTest`,
  `ThemeContrastTest`, `StatusColorGuardTest`.

## Strings in resources (`oc-ui-strings`)

- Remaining hard-coded English moves to `strings.xml` through `UiText`; 25 unused strings removed; a guard keeps text
  at or above 11sp. Conflict with the editor-drafts part resolved in `ToolsScreen.kt` and the Wake-on-LAN save path.
- Tests: `FontSizeFloorGuardTest`, `InputValidationTest`, `CronSummaryTest`, `HostDraftCheckTest`, `UiTextResolutionTest`.

## Hosts cards (`hosts-polish`)

- Each host is an `OmniCard`; the credentials line wraps and shows auth method, key or profile, jump host or proxy,
  tunnel, group and tags. Status messages take the full width with their buttons below; a failed login shows its detail
  above Retry. Filter and Sort are labelled chips, the Servers header is one line, and bottom-tab names shrink to fit.
- Optional Compact card size (Hosts toolbar, sort menu, Settings > Display Behavior), saved and part of a backup.
- Back with hosts selected clears the selection instead of starting the exit prompt.
- Tests: `HostCredentialLinesRobolectricTest`, `HostSelectionBackRobolectricTest`, `HostCardStatusRobolectricTest`,
  `TunnelRouteBadgeRobolectricTest`, `HistoryBackupRobolectricTest`.

## Smaller parts

- Tunnel core (`oc-go-recover`, `oc-go-ts-counters`): a crash inside a tunnel's Go goroutine becomes a tunnel error
  instead of ending the app; the Tailscale counters read stops with its tunnel and starts are free of data races.
  Checked with `scripts/test-tunnel.sh`.
- Name lookups (`oc-go-resolve`): one 15-second budget bounds a Nebula start or network change; WireGuard looks its
  named endpoints up again when the phone changes network, keeping the last one when that fails.
- Background checks (`oc-bg-monitor`): opt-in, off by default, with a battery warning. A job about every 15 minutes
  stores each host's metrics for the widget and history; no alert rules, no wake lock, never switched on by a backup.
  Tests: `BackgroundChecksTest`, `BackgroundChecksRobolectricTest`, `BackupCoverageTest`.
- Run notifications (`oc-run-notif-ids`): each run keeps its own notification, so a result is not replaced by another.
- Port forwards (`oc-bind-warning`): a bind address reachable from the network warns and asks, for local and remote
  forwards; `localhost`, `127.0.0.0/8` and `::1` in every spelling do not. Test: `InputValidationTest`.
- Tests with two small fixes (`oc-test-remote-cmds`, `oc-test-kube-snmp-lan`, `oc-test-ui-helpers`): Kubernetes memory
  such as `129e6` or `1Ei` is shown as a size, and a malformed `%+1` in a WebDAV name is left as it is.

## Merges with main (#225, #223)

- Both sides stopped the paused telemetry loop from spinning; this branch's version stays (no wake-up when nothing is
  scheduled) and replaces main's `stoppedSleepMs`.
- Main asks before any control character is pasted; the keyboard-commit rule asks for them too.

---

# Terminal copy, typed-line paste and link fixes (app lane, 2026-12-21)

Branch `oc-term-copy` (Lane: app). Three owner terminal bugs, reviewed and extended before the push.

## What changed

- Copy dialog: **Copy unwrapped** joins rows a full-screen app hard-wrapped (2-space continuation indent), keeps blank
  lines, bullets and code; `unwrapCopiedTerminalText`.
- Keyboard commit of a typed line plus one trailing Enter (`/context\n`) is typing, not a paste: no confirm dialog
  (`terminalImeCommitNeedsConfirmation`). Clipboard actions, interior newlines and the length limit still ask.
  Such a line waits one frame before it is sent: more text in that frame is a paste committed in pieces, which asks as
  one (`HeldTypedLine`, `TerminalPasteConfirmRobolectricTest`).
- Links: a URL hard-wrapped at the last column is detected across both rows; OSC 8 hyperlinks are parsed and tappable.
  Review fix: only http(s) OSC 8 URIs ever open (no intent:, file:, content:, tel:, javascript:).
- New opt-in suite `E2eTerminalCopyLinksTest` (`terminal-copy-links` in `scripts/device-suites.toml`).
  Its link taps run in read-only mode and wait until the terminal grid fits the canvas: the first version derived the row
  height from a canvas and a grid of different sizes while the keyboard moved, and tapped one to three rows too low.
- Reconnect: a line typed right after a terminal reconnected could go to the dropped channel's input queue and be lost,
  because the session was published as connected before its new queue existed, and a running health check could stretch
  that gap. Both now happen in one step (`reconnectSession`). Test:
  `TerminalEndHealthRobolectricTest.aLineTypedAsSoonAsTheTerminalReconnectsReachesTheServer`, seen failing first.

## Validation

- Unit: `./gradlew :app:testOpenSourceDebugUnitTest --tests TerminalBufferTextTest --tests TerminalControlSequenceTest
  --tests TerminalCopyUnwrapTest --tests TerminalClipboardPastePolicyTest --tests TerminalTypingInputRobolectricTest`.
- Failing first on main: typed-line Robolectric test and hard-wrapped URL check fail on behaviour; the Copy unwrapped
  and OSC 8 tests fail to compile (the code did not exist).
- Device: `ANDROID_SERIAL=<api35> ./scripts/local-pr-check.sh` (results in the pull request).

## Known limits

- A keyboard clipboard chip commits through the same IME path as typing, so a single-line clipboard entry ending in
  Enter runs without the dialog; the length limit and any interior newline still ask.
- A hard-wrapped URL needs its scheme in the row before the break.

---
# Audit follow-up: security and data fixes (B2, Lane: security, 2026-12-21)

Branch `b2-followup`, rebased on main `52f95221`. It collects the reviewed fix branches of the December
audit follow-up into one pull request. Six findings are security or data-loss fixes; each has a
test that fails on main and passes here:

- **U2-1** folder copy between shares skips an entry whose decoded name escapes the destination
  folder (`..`, `%2e%2e`, a slash or backslash in the name) and reports it.
- **U2-2** the SFTP and sudo editor saves keep the file's mode and owner and follow a symlink to its
  target instead of replacing the link; an unresolvable link is refused.
- **U3-1** restoring a backup that would replace the App Lock PIN, and exporting a backup while App
  Lock is on, ask for the PIN (or the device check when the stored PIN cannot be read) first.
- **U3-3** widening the AI assistant's (MCP) scope (more hosts, any command, tunnels) asks you to
  authenticate before it is saved; narrowing applies at once.
- **U4-2** deleting a Terraform config never deletes its state on the control host and no run
  sweeps another config's state; **Destroy first** is an explicit, streamed, locked run.
- **U1-4** a paste containing any control character asks first and shows it; bracketed-paste
  markers inside a paste are stripped until none is left.

Also included (each reviewed on its own fix branch): U1-2, U1-5, U1-7 to U1-10, U2-3 to U2-5,
U2-8, U2-9, U3-2, U3-4 to U3-6, U4-1, U4-3, U4-4, U4-6 to U4-13, U6-core-3 to U6-core-6, the
OpenCode follow-ups OC-U1-terminal-1 to 6, OC-U2-files-1, OC-U4-fleet-1 to 22 and OC-U6-core-1/2,
the k3s config copy fixes, and the NetBird assessment marked dropped.

## Left out

- The UI fix branch (U5-9, U5-10 and four OpenCode UI items still incomplete or waiting on a decision).
- The third files branch (U2-6, U2-10 to U2-12 and two OpenCode files items need corrections first).
- The CI/tests branch (still being built).
- U6-core-7 (the Terraform sweep reading the database): the sweep it fixed is removed by U4-2.

## Validation

- Failing first, on main `2bb394e2` with the branch's test classes copied in (tests that need new
  API removed or minimally adapted): 19 run, 13 failed, each for the expected reason. U2-1: the
  escaping entry was copied (`expected:<1> but was:<2>`, `<4>` for encoded dot names; no failure
  reported). U2-2: the save renamed over the link instead of its target (SFTP and sudo). U3-1: a
  restore replaced the local PIN without App Lock. U3-3: a widened host scope was stored before
  re-authentication (`<6>` vs `<6,7>`). U4-2: host delete still removed Terraform state, and a run
  swept other configs' state with `find ... ! -name config-1`. U1-4: a control byte paste was sent
  without asking (`SEND`), and embedded bracketed-paste markers stayed in the body. The U2-2 mode and
  owner test and the U3-1 tests that use new strings need new API, so on main they only fail to
  compile.
- Branch unit suites: `./gradlew testOpenSourceDebugUnitTest testPlayStoreDebugUnitTest
  :shared:testAndroidHostTest -Dorg.gradle.jvmargs=-Xmx4g -Proborazzi.test.verify=true`: 2476
  tests per flavour, 0 failed, 10 skipped; `:shared:testAndroidHostTest` passed. The first run
  failed 6 tests per flavour that main had changed underneath the branch (quoted tmux session
  name, Main-thread polling rule, Terraform state now kept on host delete); fixed in the test
  commits, then rerun green. After the rebase onto `52f95221`: 2477 tests per flavour, 0 failed,
  10 skipped; `:shared:testAndroidHostTest` passed.
- Rebase onto `52f95221`: it conflicted with main's move of the tmux control-mode choice into the
  host settings. Main's version is kept: U1-10 no longer adds the choice to the empty session list,
  and its test for that was dropped.
- Gate: `./scripts/local-pr-check.sh`: total passed. Device step: API 35 emulator, 169 tests, 53
  passed, 116 skipped (E2e suites without their opt-in), 0 failed. Suites: 73 mapped suites all
  passed (the gate reran the 11 that failed or could not run the first time, plus the changed
  Compose deploy suite). Crash smoke last: no FATAL exception or ANR.
- Gate after the rebase (HEAD `7760d66c`): total passed. Device step 169 tests, 53 passed, 116
  skipped (E2e suites without their opt-in), 0 failed; the 71 suites that passed on the rebased
  tree before were not rerun (inputs unchanged), the other 2 passed; crash smoke clean.
- Two suites failed in the first sweep after the rebase:
  - `terminal-scroll-history-repro` ("tmux live: early history lost") did not reproduce: it passed
    2 of 2 on a plain main `52f95221` build, and 2 of 2 on this branch inside the six terminal suites
    in sweep order, then in the gate. Not a main regression; no code change.
  - `settings-state-stress` (no relock with a zero timeout) was a test-only race: it called the App
    Lock setters from the instrumentation thread, where a setter's pending write registers on main
    only later, and a settings list from the earlier PIN removal put App Lock off in between. The
    steps now run on main, as Settings and the activity call them; 4 of 4 runs and the gate passed.
    The app's callers are on main, so users are not affected; this is not the restore and startup
    App Lock ordering race, which is tracked separately.
- First sweep failures and causes: `E2eDirectSshFailureFeedbackTest` raced the background poller
  (it also failed 2 of 3 runs on a main build), and `E2eComposeDeployStressTest` left its Podman
  host saved, which made `E2eImageUpdatesTest` refuse its own; both fixed in the tests. The k3s
  lab VM, gesture navigation with predictive back, and the Nebula, SNMP, Proxmox and Access
  fixtures were not up the first time; they were started and the suites passed.
- Device: touched screens opened by hand on the API 35 emulator with the disposable lab host:
  Files SFTP browser and text editor, Tools App backup (export sections and passphrase, restore
  picker), AI assistants host picker (asks to authenticate before widening; Cancel keeps "None"),
  Infra Terraform new config and delete dialog ("Destroy first" / "Keep state on host"),
  Kubernetes, Containers builder, Fleet, Monitor, terminal connect and disconnect, Alerts Center
  and Alert forwarding setup. No crash or ANR.

## Pending

- Hosted CI on the pull request head.
- `WORK_PROGRESS.md` leaves the merge tree before merge.

# Cloudflare Access on one page (app lane, 2026-12-22)

Maintainer report: the Access setup "has multiple places to edit". The hostname was entered in the
tunnel and typed again on every host and SFTP share.

## What changed

- The tunnel holds everything: the service token and the Access hostnames it is for. A host or SFTP
  share picks the tunnel; with one hostname there is nothing else to do, with several it picks one.
- The token goes only to the saved hostnames. `data/tunnel/TunnelRules.kt` decides it in the app and
  the Go `omnitunnel` library checks it again before any network use.
- Editing the hostnames keeps each host and share on the application it uses; one still in use
  cannot be removed. Failures name the hostname and the part that is wrong.
- No Room migration: hostnames after the first are stored in the tunnel's encrypted settings, and a
  tunnel with one hostname is stored exactly as before.

## Validation (reproducible)

- `cd tunnel && go test ./omnitunnel ./internal/accessfake -count=1`
- `./gradlew :app:testOpenSourceDebugUnitTest --tests '*Tunnel*' --tests '*Access*' --tests '*Share*' --tests '*Proxmox*' --tests '*Backup*'`
- Device: `scripts/build-tunnel.sh --access-fixture`, then
  `./scripts/test-hosts.sh suite E2eCloudflareAccessTunnelTest omniterm_e2e_access=yes access_config access_ca user pass`

## Open

- A real Cloudflare connection is untested (fixture only).

# Dependabot checksums without chore pull requests (process lane, 2026-12-14)

Branch `process-dependabot-keeper` from main `308dfcac` (Lane: dependency/tooling process). Maintainer
ask (Dec 14): "can't this be automated and ensure it never goes out of sync".

## What changed

- `.github/workflows/dependabot-verification-metadata.yml` no longer opens a chore pull request and
  holds no write permission. After regenerating it runs `scripts/verify-new-checksums.py
  --additions-only` (fails on a removed checksum, a changed setting, or a checksum that does not
  match the file Google Maven, Maven Central or the Gradle Plugin Portal serves) and uploads the
  file as the 7-day artifact `verification-metadata-<head SHA>`.
- `scripts/verify-new-checksums.py` (stdlib only, `python3 -I`) with its offline self-test
  `scripts/test-verify-new-checksums.py`, run by the gate's scripts step.
- `scripts/test-workflow-guards.sh`: the fixup stays read-only, opens no pull request, and checks
  every new checksum between regenerating and uploading; each rule shown failing.
- `AGENTS.md`: the Dependabot checksum flow and the maintainers' keeper that pushes the checked
  file onto Dependabot's branch.

## Validation

- Verifier on #210's real change: 544 new checksums for 272 files, all matched (196 direct,
  76 through `.module`).
- `scripts/test-verify-new-checksums.py`: 12 cases; `scripts/test-workflow-guards.sh` passed.
- Lean gate and CI: see the pull request.

## Open

- The first Gradle Dependabot pull request after the merge exercises the artifact path end to end.

# Hardening rounds, OSC 52, the tmux lifecycle and the iOS groundwork (PR #205, app lane, 2026-12-14)

Branch `next-plan-items` from main `609da761` (Lane: app): the audited fix rounds (final-audit
clusters, two re-audits, piecemeal per-area rounds), the features queued behind them, and the
Kotlin Multiplatform groundwork transplanted from #144. OpenCode's working tracker for this branch
moved to the private docs (`internal-docs/docs/WORK_PROGRESS_PR205_TRACKER.md`).

## User-visible changes

- **Clipboard from the host (OSC 52)**: a program on the host that copies text (tmux, Neovim and
  others) puts it on the phone's clipboard, in every kind of session; Settings → **Copy from host
  to this device** turns it off. **Terminal options** gains **Copy tmux buffer**/**Copy host
  clipboard**, **Paste tmux buffer**/**Paste host clipboard** (asks first, like a phone paste) and
  **Send clipboard to tmux buffer**.
- **tmux**: a new session can be named; **Attach existing tmux…** renames sessions on the host. A
  hidden `omniterm-keepalive` session keeps the tmux server up when the last session ends, a pane
  whose program exits keeps its output, and a host whose tmux server is gone says so once and
  forgets its sessions. (The cgroup move of the tmux server was taken out again: lingering is the
  supported way to survive logout; a later PR adds a notice when it is off.)
- **Hosts**: bulk edit and bulk test of the selected hosts, **Select All** selects what is shown,
  one filter panel (search, status, groups, tags), sort by name ignores case, and the address and
  name share one line on each card.
- **Infra**: Containers, Kubernetes, Ansible and Terraform each have their own section; the
  playbook and Terraform editors share one editor with validation you can see.
- **Automation tokens**: edit a token's scope in place; widening it asks you to authenticate.
- **Files and shares**: deletes and copies that say what really happened, confirmed staging
  deletes, SMB transfers that cancel, capped previews; editors refuse oversized or binary files
  instead of truncating them.
- **PIN and App Lock**: changing the PIN needs the current one, the lockout survives a clock
  rollback and process death, and an unreadable PIN fails closed.
- **Fleet**: pushes run from a frozen snapshot, Run now reports its outcome, runs are reconciled
  after process death, and a schedule picks its hosts in its own editor.
- **Network tools**: bounded probes, cancellable scans, Wake-on-LAN with SecureOn and IPv6.
- **Terminal**: real mouse reporting, sticky modifiers, and themes that read well in every
  combination.
- **Start-up**: a host checked in the first moments after launch keeps its fresh result instead of
  showing offline until the next check.
- **Code editor**: a find or Replace-all with a runaway regular expression gives up after its time
  limit instead of running on, and cancelling a find takes effect at once.

## What changed

- Room 36 → 37: `wol_targets.secureOnPassword` (nullable; rows saved before have none).
- `shared/`: the Kotlin Multiplatform module and `iosApp/` scaffold from #144; the Go tunnel engine
  builds for iOS in CI (`ios-pr-check.yml`). Baseline profiles generated for both release flavours.
- Start-up ordering: `AppRepository.startConnectionStateReset` returns the launch reset's Job and
  every connection-state, reachability, health and sign-in write joins it first. The ViewModel's
  background work (forwarding resume, schedule reconcile, telemetry polling, share probe, stale
  automation sweep) starts from `startBackgroundWork()`, dispatched to Main after construction:
  `viewModelScope` is `Main.immediate`, so a launch from `init` used to run inline before later
  property initialisers (review U6-core-1/2).
- Tests: `LiveAppViewModels` plus `MainActivityRule` and a policy test stop a test class from
  leaving ViewModels running into later classes (the cause of the full-suite TerminalEndHealth
  failure). `TestShell` strips `TMUX`/`TMUX_PANE` and only lets tmux run on a test-owned `-S`
  socket; `TestHostIsolationTest` guards both after a test ended the developer's tmux server.
  `test-hosts.sh suite` requires `ANDROID_SERIAL`.
- Code editor: find and Replace-all waited with `future.get()` under `withContext(IO)`, which a
  coroutine timeout or cancellation cannot end, so their time bounds never applied (a catastrophic
  regex held the lane for its whole run). `runInterruptible` ends the wait. A lane's permit now
  comes back before its result is published, so a find submitted right after reading the last
  one is not skipped. Both found by the 1-CPU repeat leg.

## Validation

Local, on the machine lock (the gate host), one processor pinned for the repeat leg:

| Leg | Head | Result |
|---|---|---|
| Unit tests, OpenSource (`testOpenSourceDebugUnitTest --rerun`) | `a275a8d4` | 2319 tests, 0 failed, 9 skipped (12 min) |
| Unit tests, PlayStore, twice (`--rerun`) | `a275a8d4` | 2319 / 0 / 9 both times (11 min 29 s, 11 min 20 s) |
| `repeat-changed-tests.sh --base origin/main --runs 5 --cpus 1` (131 changed classes) | `8e39e2e3` | base run and repeats 1–2 green; repeat 3: 1281 tests, 1 failed, the known tmux control-mode flake the maintainer waived for this PR (backlog row 2026-12-14); the leg stops at its first failing repeat |
| `git diff --check origin/main...HEAD` | this commit | clean |
| Failing-first checks | | the reset gate test fails without the join; the start-up order test fails with the old inline launch; the TMUX test fails without the stripping; on the old CodeEditor a cancelled find waited 14988 ms and a 250 ms find 12291 ms |

`8e39e2e3` changed only one test's wait (`AlertForwardingRobolectricTest`), which then ran four
times in the repeat leg. The earlier repeat legs found the two CodeEditor races and that test's
race; a comparison run on `bba2cfc2` hit the CodeEditor permit race too, so it predates this
round. The lean gate and CI results are in the pull request's ready comment.

# Same-screen actions, simpler sort menus and leaving hosts out of Fleet (2026-12-08)

The maintainer's UI-consistency asks of 2026-12-08, from `main` at `c58737f` (Lane: app). The maintainer:
"for the sort can't we just keep the sort items and add an arrow which says up or down instead of
calling everything out? … the active sessions in ssh for all hosts should be replicated when
selecting this host as well … snmp device scan jumps to network tools, it can reuse code but it
should not jump screens (applies to all features and functionality it should happen in a popup or
same screen) … investigate recent fixes for half baked solutions and fix them all … also add an
option in server config to exclude servers from fleet mode".

## User-visible changes

- **Sort menus** (Hosts, Files, network shares, Monitor's processes) list each field once, with an
  arrow on the one in use; tapping it again turns it round. The process sort and its direction are
  now remembered and backed up.
- **Term → This host** shows the same session list as All hosts, for that host only, with the same
  actions; with no session it says so and offers a new one.
- **No screen jumps**: SNMP's Find devices runs Host Scan in a window over SNMP; Host Scan's "Add
  as…" opens the form over the scan; an alert's runbook (from Alerts or its notification) opens
  Fleet's Broadcast in a window with its confirmation; a runbook's run opens over Alerts; Open VPN
  tunnels from a host or share whose tunnel is down opens the tunnels in a window.
- **Include in Fleet** in a host's settings (on by default): off, the host is left out of all of
  Fleet, Schedules, and Tasker's and AI assistants' runs (listed as skipped). Backed up.
- **Auto refresh** is also in a host's settings, not only its ⋮ menu.
- Labelled checkboxes toggle on their words too; every scrolling list and popup shows when more is
  above or below; Containers keeps Images, Volumes and Networks on screen while it reloads.

## What changed

- `ui/SortChoices.kt`: one `SortChoice`/`SortFields`/`SortMenu`/`SortChips`/`SortArrow` for every
  sort; the `sort_by_*` strings are gone, the saved values are unchanged.
- `ui/InPlaceTools.kt`: `ToolPopup`, `ScanAdd`/`ScanAddForm`, `RunbookPopup`; Host Scan became
  `HostScanPanel`; `ToolScaffold(header = false)` for a tool in a popup.
- `ui/CheckboxRow.kt`: the one labelled checkbox.
- Room 34 → 35: `servers.inFleet` (default 1); `fleetHosts()` is applied where Fleet starts
  (Fleet's screen, schedules, broadcasts and retries, Tasker, MCP); an alert's runbook is exempt.
- Half-baked audit: `internal-docs/docs/HALF_BAKED_AUDIT_2026-12-08.md`.

# A note on Tailscale tunnels whose Headscale is older than 0.29.8 (app lane, 2026-12-07)

The record of this pull request, from `main` after #174. Lane: app. The maintainer's decision for users
on older Headscale, after the Tailscale 1.106.4 pull request found why 1.106 could not reach older
devices: README plus a note on the tunnel. Merge it after that pull request: its device test expects
the repository's Headscale fixture at 0.29.8, which that pull request brings.

## User-visible changes

- A Tailscale tunnel whose control server is a Headscale older than 0.29.8 shows a note on
  its card under **Tools → VPN tunnels**: the version the server reports, why devices on Tailscale
  1.106 or newer and devices on older versions cannot reach each other through it, and the fix
  (Headscale 0.29.8 or newer). The note never stops the tunnel and stays while it runs.
- To know, the tunnel asks the server for its public `/version` page once each time it starts,
  without delaying the start. Tailscale's own control server is never asked; a server without that
  page, or one that does not answer within 5 seconds, gets no note. README and PRIVACY.md say so.

## Changes

- `tunnel/omnitunnel/headscale.go`: `headscaleAdvice` reads `/version` (5 s, at most 4 KiB, no
  proxy or cookies, redirects only on the same host), takes it as Headscale's only when it has
  Headscale's fields (`version`, `commit`, `go`), and compares x.y.z with 0.29.8
  (headscale#3724). `tailscale.go` runs it once beside the start and keeps the answer apart from
  the start's notes, which a running node clears; `Tunnel.Advice()` gives it to the app ("" for
  WireGuard, Nebula and Cloudflare Access).
- App: `RunningTunnel.advice`, `TunnelStatus.advice`, and the tunnel card's note
  (`vpn.advice.<id>`, 12 sp, the theme's warning colour, as other notes). No new setting, so
  nothing new to back up.

## Validation

Each test was first seen failing:

- Go (`headscale_test.go`): with `headscaleAdvice` returning "", four tests failed: old versions,
  a same-host redirect, a request to a Headscale counted, and the advice kept while running. They
  pass with the check. The tests also cover no note for 0.29.8 and newer, a 404, HTML, bad JSON,
  a page without Headscale's fields, a 500, an oversized page, a server that does not answer,
  a redirect to another host, and Tailscale's own control server, which is never asked.
- Go (`tailscale_test.go`): `TestAnOldHeadscaleIsNamedWhileTheTunnelRuns` starts a real tunnel
  against the test control server, whose `/version` reports 0.27.1. It timed out with the check
  removed from `StartTailscale` and passes with it.
- Robolectric (`TunnelAdviceRobolectricTest`): with the card's note line removed it failed at
  `vpn.advice.7`; it passes with the line (1 run, 0 skipped). The note is not shown as the
  tunnel's problem, Stop stays, and the note goes when the advice is "".
- Device, API 35 emulator (AVD `ts-api35`, `emulator-5594`):
  `E2eTailscaleTunnelTest#anOldHeadscaleIsNamedOnTheTunnelCard` against a separate Headscale
  0.27.1 (`ts_old_control=http://10.0.2.2:8095`) shows the note under "Waiting for you to sign in"
  (1 of 1, 7 s; screenshot `tailscale-old-headscale`). The first screenshot showed the note
  ending in "(this app has Tailscale 1.104.7-ERR-BuildInfo)": the app's library has no build
  information. The note now names only the server's release, and a test pins its whole text. It
  failed on the first wording. The existing tailscale suite asserts no note against the fixture
  (Headscale 0.29.8, after #175).

The lean push gate on e3b6e3e (machine lock held, 2026-12-08), 16 min 21 s: secrets, docs, the
Actions allowlist (read with the maintainer's token), the Go library's tests (32 s), the vulnerability
scans (none at moderate or above; govulncheck: none reachable), every instrumentation test (153,
49 run, 104 skipped as opt-in E2e, 0 failed, 4 min 06 s), and the fixture suites: proxmox-tailnet
24 s, vpn 204 s, tailscale 29 s (1 run, 1 skipped: the old-Headscale case, run on its own above),
nebula 63 s, share-wireguard 133 s, share-tailscale 27 s, share-nebula 11 s, access 130 s, all
passed; app-surfaces passed (17 s) on b432981 and did not need to run again. The first gate run
failed in the Go tests: the test control server panics on any request it does not know, and every
tunnel now asks for `/version`. The tests' server now answers it (b432981). The update check
reports 5 for the dependency lane (compose-bom 2026.12.00, biometric 1.4.0, KSP 2.3.15,
coder/websocket 1.8.16, x/crypto 0.60.0, which is in #175).
# The tunnel-down notice while a host is being checked (app lane, 2026-12-08; fixes the #178 gate failure)

The merge train stopped on #178's gate: `E2eVpnTunnelTest` timed out waiting for a host that was
known to be behind a silent WireGuard peer to show its "Offline (tunnel down)" card.

## What was wrong

Once a check had named why a host's tunnel carries nothing, the reason lived in the host's state
(`tunnelDownReasons`), but the Hosts card's rendering of that state was conditional on the check's
result: while a probe was in flight the card showed the generic "Checking host…" spinner instead of
the tunnel-down notice, and its status text showed "…" rather than the tunnel-down label. The
telemetry poll runs every 15 s and a silent peer's dial waits on the peer, so the card hid the
truth for the whole duration of the check — and the next check starts almost immediately after the
previous one fails — leaving the host card without its reason for stretches that outlasted the
suite's 15 s wait.

## The fix

- The checking branch of the host card now renders the `TunnelDownNotice` under the spinner while
  the host carries a tunnel-down reason, so a check is progress, not a different state that hides why
  the host is offline.
- The status text shows the tunnel-down label while the host carries a reason, even while a check is
  in flight.

## Validation

- Unfixed: #178's gate on the merge commit (vpn suite, `logs/gate-178.log`,
  `build/device-sweep/20261208-100018/vpn.1.log`) — `assertTunnelDown` timed out on
  `server.tunnelDown.<id>`; `ComposeTimeoutException` at `TunnelDeviceActions.kt:109`.
- Fixed: `device-sweep --suite vpn` on a clean install, emulator API 35, disposable fixtures, twice:
  188 s passed, then 189 s passed (logs in `logs/`).
# Flaky alert-runbook scheduling test (first item of the 2026-12-08 lane: the A6 fix)

The first item this week on the maintainer's list was the merge-train/prerelease blocker: main
9275c7d failed CodeQL's push run on `HostCheckAlertsRobolectricTest`, which held every prerelease
for main. The failure was real to reproduce and read like a scheduler bug; the cause was a test
synchronization defect, not an app defect.

## Cause

The test opened an incident through the model's refresh and then immediately read the incident
row to assert that the rule's runbook ran. The row is inserted inside the same alert evaluation
that starts the runbook (`AppViewModel.applyAlertSample`), so reading straight after the incident
appeared could land in between: the scheduler check ran before the runbook had started, and the
test's `runbookAuto` expectation failed.

## Fix

`AppViewModel.awaitAlertSampleApplied()` takes the same `alertStateMutex` the evaluation holds
across insert + runbook start, and the test awaits it before judging the scheduler. That is the
real synchronization boundary, not a longer wait.

## Validation

- Unfixed, one CPU: 10 repeats, 3 failures (r1, r3, r7) — all `java.lang.AssertionError:
  auto=true expected:<true> but was:<false>` in `HostCheckAlertsRobolectricTest`.
- Fixed, one CPU: 8 repeats, all pass (logs under the validation folder).
- Negative control: with the `AlertRunbooks.start(...)` call commented out, the updated test fails
  with the same message; the line was restored and the diff held exactly the two intended edits.
- Whole `HostCheckAlertsRobolectricTest` class on one CPU: passes.

## Open

- The merge train is stopped on #178's gate (VPN `assertTunnelDown` timeout + the accepted
  terminal seed-map gap); see `STATE.md`.

# Tailscale 1.106.4 (dependency lane, 2026-12-07)

The record of this pull request, from `main` after #168. Lane: dependency/tooling (runtime library:
Tailscale). The backlog's first item for the week: tailscale.com 1.106 was held at 1.104.7 because
the Tailscale device suite failed with it (2026-11-30).

## User-visible changes

- Tailscale tunnels use Tailscale 1.106.4, with its post-quantum ("hybrid") WireGuard handshakes
  to devices that also have them.
- README: with Headscale, use 0.29.8 or newer when your devices run different Tailscale versions
  (credited to headscale#3724). Older Headscale releases tell each device the wrong Tailscale
  version for the others, so a device on Tailscale 1.106 or newer and one on an older Tailscale
  cannot reach each other. This was already true for OmniTerm's 1.104.7 tunnel against devices
  that had updated to 1.106.
- Next, in its own app pull request (maintainer's decision, 2026-12-07): a Headscale tunnel reads the
  server's public `/version` once when it starts, and below 0.29.8 shows a quiet note on the tunnel
  with the reason and the fix. Nothing is asked of other control servers.

## Why 1.106 failed here

Not the tunnel code: the fixture's control server. Headscale before 0.29.8 sends every peer in a
map with the capability version of the node that asks for the map, not the peer's own
(`hscontrol/mapper/tail.go`: `Cap: capVer`). Tailscale 1.106 (capability 152) uses a hybrid
post-quantum WireGuard handshake with each peer whose capability is 152 or more
(`peerUsesHybridHandshakes` in `ipn/ipnlocal/node_backend.go`), and its wireguard-go fork has no
fallback between the two handshakes ("Both peers must agree on this setting"). So the app took the
fixture's router (Tailscale 1.104.4, capability 148) for a hybrid peer. Fixed upstream in Headscale
0.29.8, 2026-11-26 (headscale#3724: "with the wrong version, a v1.106 client could not connect to
an older one").

The first difference, in the tunnel library's verbose logs (a temporary `tsnet.Server.Logf` with
`TS_DEBUG_DISCO`, not committed) on the API 35 emulator against the fixture: with both versions the
disco ping and pong pass and the direct path is chosen (the router's port 41641). Then 1.104.7
sends "Sending handshake initiation" and gets "Received handshake response"; 1.106.4 sends
"Sending handshake initiation (hybrid)" every 5 seconds and nothing ever answers. The router drops
a handshake of the wrong size before it looks for a peer, so it counted nothing: the `rx=0 tx=0`
seen on 2026-11-30, which read as "the phone sends nothing".

| App's Tailscale | Headscale | Router | E2eTailscaleTunnelTest |
|---|---|---|---|
| 1.104.7 | 0.27.1 (fixture) | 1.104.4 | 1 of 1, 29 s |
| 1.106.4 | 0.27.1 (fixture) | 1.104.4 | failed, 72 s: "SSH Error: timeout: socket is not established" |
| 1.106.4 | 0.29.8 (separate, `ts_control`) | 1.104.4 | 1 of 1, 25 s |
| 1.104.7 | 0.29.8 (separate, `ts_control`) | 1.104.4 | 1 of 1, 29 s |
| 1.104.7 | 0.27.1 (separate, `ts_control`) | 1.106.4 | failed, 71 s: the same timeout |

The last row is why holding 1.104.7 protected nothing: on an older Headscale the released app fails
the same way against any device that has updated to 1.106.

## Changes

- `tunnel/go.mod`, `go.sum`: tailscale.com 1.104.7 to 1.106.4, with its wireguard-go fork
  (20261106 to 20261204), gVisor (20261014 to 20261117) and golang.org/x/mod 0.43.0; and
  golang.org/x/crypto 0.59.0 to 0.60.0, the rest of Dependabot's `go-tunnel` group.
- `tunnel/build-tags.txt`: `ts_omit_exitnodehealth`, the one feature 1.106 added
  (`featuretags.MinTags` for the kept set: health warnings for exit nodes, which the app does not
  use).
- `.github/dependabot.yml`: the hold on tailscale.com 1.106 is gone.
- Fixture: Headscale 0.27.1 to 0.29.8, pinned by digest; its config moves the ephemeral timeout to
  `node.ephemeral.inactivity_timeout` and drops `randomize_client_port`, which 0.29 refuses. The
  router stays on 1.104.4 on purpose, so the suites keep proving a peer without hybrid handshakes.
- `E2eArgs.tailnetControl()`: the three tailnet suites read their control server from one place,
  the fixture's by default, or `ts_control=http://...` for another Headscale started beside it.

## Validation

On the API 35 emulator (AVD `ts-api35`, `emulator-5594`), on 12efb09 (main through #169), with the
fixtures renewed that day (Headscale 0.29.8, a new tailnet key, new Nebula certificates):

- The lean push gate (`./scripts/local-pr-check.sh`, machine lock held), 2026-12-07: secrets, docs,
  scripts (22 s), the Actions allowlist, the Go library's tests and licences (1 min 37 s), the
  vulnerability scans (none at moderate or above; govulncheck: none reachable), and every
  instrumentation test: 152, 49 run, 103 skipped (E2e suites without their opt-in), 0 failed
  (7 min 59 s). The update check reports 5 for the dependency lane (compose-bom 2026.12.00,
  biometric 1.4.0, Kotlin 2.5.0, which is held for CodeQL, KSP 2.3.15, coder/websocket 1.8.16).
- The fixture suites the change needs, through `scripts/device-sweep.sh`:

  | Suite | Run | Skipped | Failed | Time |
  |---|---|---|---|---|
  | app-surfaces | 1 | 0 | 0 | 17 s |
  | proxmox | 3 | 1 (the tailnet case, run as proxmox-tailnet) | 0 | 33 s |
  | proxmox-tailnet | 1 | 0 | 0 | 18 s |
  | tailscale | 1 | 0 | 0 | 31 s |
  | share-tailscale | 1 | 0 | 0 | 26 s |
  | share-nebula | 1 | 0 | 0 | 11 s |
  | vpn | 1 | 0 | 0 | 203 s |
  | nebula | 1 | 0 | 0 | 49 s |
  | share-wireguard | 1 | 0 | 0 | 133 s |
  | access | 1 | 0 | 0 | 129 s |

- In the first gate run (21 min 28 s), vpn, nebula, share-wireguard and access failed, all at the
  same place: `TunnelDeviceActions.currentWifiName` timed out after 30 s waiting for the Wi-Fi name.
  The emulator, freshly booted after the machine restarted, had Wi-Fi on but had not joined its own
  network (`cmd wifi status`: "Wifi is not connected", AndroidWifi saved and in the scan). After
  `cmd wifi connect-network AndroidWifi open`, the same code passed all four (second run, 10 min
  18 s). The backlog row for joining Wi-Fi in the emulator preparation goes with the next pull request.
- A third run (34 s) checked the Actions allowlist with the repository admin's token. Under the
  reviewer account the step had passed with a warning that the allowlist could not be read, so it
  had not really been checked.
# Crash sweep (maintainer, 2026-12-01: "two is still too many")

The record of this pull request, from main after #164: a sweep of the whole app for anything that
can end it, the fixes, and a crash smoke any device can run in ten minutes. Lane: app fix (crash
sweep). Review and merge remain the maintainer's.

## User-visible changes

- When work running in the background fails (a host's unexpected reply, a refresh, a screen's
  update), OmniTerm keeps running and keeps your SSH sessions, tunnels and transfers open. A short
  message says what went wrong, and the error is in **About OmniTerm → Crash history**, marked
  "kept running", ready to save or report like a crash. Before, any such error ended the app.
- A screen whose work fails keeps updating; before, one failure could leave the whole window
  frozen.
- A session that connected and dropped at once, or a background-session notification with no
  session left in it, no longer ends the app.
- On a phone with no app that can pick or save files, Fleet's push, VPN tunnel import, Files
  upload and download, the text-file picker, backup export and restore, and the crash report's
  **Save as file** say "No app on this device can pick files." (or "…save files.") instead of
  closing the app.
- Host Scan starts when SNMP is switched off and its port field was left empty; before, it
  closed the app.
- Ping and Proxmox backup results skip a line they cannot read instead of closing the app.

## Method and coverage

Four ways in, each kept as a check:

- **Reading the code** for every way an exception can end the process: coroutine launches and
  scopes without a handler, `LaunchedEffect` and `rememberCoroutineScope` in screens, foreground
  service starts, activity and picker launches, and `toInt()`, `[i]` and `!!` on text from a host.
  `CrashGuardSourceTest` now fails on any bare launch, scope or effect in the app's sources.
- **Fuzzing the readers of remote output** (`RemoteParserFuzzTest`, below).
- **Driving the app on the API 35 emulator** (AVD `audit-api35`, serial `emulator-5590`): monkey
  with fixed seeds, every screen, subtab and theme with and without a lab host, rotation, font
  scale 2.0, dark mode, "Don't keep activities", process death, and back gestures cancelled and
  completed on every screen and dialog, with predictive back forced on.
- **`scripts/crash-smoke.sh`**, which runs the device part in about six minutes on any device
  with no lab host, for the next sweep:
  `ANDROID_SERIAL=<serial> scripts/crash-smoke.sh` after installing the debug app and its tests.
  It runs `E2eAppSurfaceStressTest`'s new no-host walk at font scale 2.0 (every screen, subtab and
  theme, rotation, a back gesture cancelled and completed on every screen and on the dialogs the
  app opens by itself) with `E2ePredictiveBackPopupTest`, then monkey seeds 1201, 4242, 777, 31337
  and 90210 (2,000 events each) under dark mode, font scale 2.0, "Don't keep activities" and
  rotation, each followed by process death. Exit 0 means no FATAL exception and no ANR; anything
  else ends the log with the phase, the seed and the first trace. It never reruns itself. On API
  35 it restarts a rootable emulator once, because Android reads the predictive back switch only
  as it starts. `CRASH_SMOKE_PLANT=1` plants a crash.

### The smoke and the push gate

The lean push gate (#168, merged during this work) runs the smoke whenever a change touches a
screen. Its first run here put it right after the device tests, and 13 fixture suites after it
failed with "Network is unreachable": monkey had swiped open the quick settings and turned on
airplane mode (it also turned on Do Not Disturb and dimmed the screen; seed 31337 even tried the
brightness dialog). So:

- The smoke notes the device's settings before it starts: airplane mode, Wi-Fi, mobile data,
  Bluetooth, location, Do Not Disturb, dark mode, navigation mode, font scale, "Don't keep
  activities", rotation, brightness, screen timeout, the animation scales and the predictive back
  property. It keeps the notification shade shut while it runs (`cmd statusbar
  send-disable-flag statusbar-expansion`; the same swipe from the top then no longer opens it),
  puts the connection back after each seed, and puts everything back when it ends, however it ends
  (exit, Ctrl-C, a timeout's TERM). Then it reads them all again: one that did not go back fails it
  with exit 3 and a list. A copy that left the brightness changed exited 3 and named it; that run
  also caught the predictive back property not going back, because it was set before `adb root`
  had finished restarting adbd, and the smoke now waits for that.
- The gate runs the smoke last, after the fixture suites (`STEPS` and `FULL_STEPS` in
  `scripts/local-pr-check.sh`, kept so by `scripts/test-local-pr-check.sh`), so nothing it does to
  the device can reach another suite.
- The next gate's smoke stood still after seed 4242 for two hours, until the gate's own time limit
  ended it. Every device command in the smoke now has a time limit (60 s; 180 s to wait for the
  device or restart it), and a watchdog stops it two minutes after its ten, names the phase it was
  in and still puts the device back. Negative control: a copy whose device commands never return
  stopped after 231 s with "did not finish within 180 s; it was in: the screen walk".
- That gate's summary then said "total | passed" with the smoke's row FAILED. Its exit was not 0
  (the timeout's TERM, 143), but bash runs the summary with the last command's status, 0. Worse, a
  step that ends the gate with `exit 0` gave exit 0 and "passed" too. The gate now ends FAILED with
  a non-zero exit, in the summary and in `last-run.md`, when a timeout or a signal stops it
  ("stopped by SIGTERM"), when it ends inside a step, and when a sweep leaves no passing result for
  a suite it ran (results from an earlier run are cleared first, so they never count). A step that
  was not run is named in the total ("not run: suites; the rest passed"), not counted as passed.
  `scripts/test-local-pr-check.sh` checks each case; on the old gate every one of them failed (a
  step whose command is killed was already FAILED and is kept as a check).
- The run after that failed on seed 31337 because Android's own launcher (Pixel Launcher) crashed
  on a rotation (`NullPointerException` in `BaseContainerInterface.calculateTaskSizeInternal`), and
  monkey stops at any app's crash. Monkey now goes on past crashes and ANRs
  (`--ignore-crashes --ignore-timeouts`); the app's own still fail the smoke through its logcat
  check and monkey's `// CRASH:` line for the app, and another app's is printed as a note, so a
  launcher that keeps crashing is seen. Negative controls with these flags, 300 events per seed:
  a planted crash of the app (`CRASH_SMOKE_PLANT=1`) still failed it, exit 1 after 224 s, naming
  seed 1201 and printing the app's "FATAL EXCEPTION" trace from logcat; a planted crash of the
  launcher instead passed, exit 0 after 230 s, with "note: during seed 1201 another app, not this
  one: CRASH: com.google.android.apps.nexuslauncher".
- The run after that failed on seed 4242: "the app was not running after it was reopened following
  process death", with no crash (none in logcat or the dropbox). Replayed by hand: that seed opens
  the file picker, which sits on top of the app's task, so reopening shows the picker and the
  app's process starts only once it is left. After the reopen the smoke now backs out of another
  app's screen (and says so), so the app is recreated under it and gets the picker's cancelled
  result; by hand that came up with no FATAL exception and no ANR. This is likely where the
  two-hour hang above stood too (an `am start -W` waiting on that screen).

### Device checks

| Check | Result | What it shows |
| --- | --- | --- |
| `SessionServiceStopTest` (new) | OK, 2 tests, 10 s | An update listing no sessions, and a stop right after a start, stop the service and the app keeps running. |
| `scripts/crash-smoke.sh`, before main was merged | passed in 333 s | The walk, the predictive back pop-up and the five seeds at 1,500 events: no FATAL exception, no ANR. |
| `scripts/crash-smoke.sh` on the merged build (the gate's step) | passed in 374 s | The same with 2,000 events per seed, after main's #167 and #168: no FATAL exception, no ANR. |
| `CRASH_SMOKE_PLANT=1 scripts/crash-smoke.sh` | failed, exit 1, as it must | Named seed 1201 and printed the planted "shell-induced crash" trace. |
| `E2eAppSurfaceStressTest` with the lab host | OK | Every screen, subtab and theme with a host online, the remote loaders (processes, services, logs, cron, containers, files), a Fleet broadcast, the navigation paths and rotation. |
| The gate's device step (`connectedOpenSourceDebugAndroidTest`) | passed | 155 tests: 51 passed, 104 skipped (E2e suites without their opt-in), 0 failed. |
| The gate's fixture suites | 19 of 20 passed | host-sort, auto-refresh, app-surfaces, fleet-tags, applock-window, paste-confirm, term-hosts, ping, discovery, snmp, proxmox, proxmox-tailnet, vpn, tailscale, nebula, share-wireguard, share-tailscale, share-nebula and access passed. `terminal` cannot pass in a sweep: it needs a second host, "E2E Split Persistent", that no sweep step creates (backlog row). With that host seeded by `E2eLabSeedTest`, `E2eTerminalStressTest` passed by hand (1 of 1, 105 s). |

No run of any of these showed a FATAL exception or an ANR from the app other than the planted one.

## Causes and fixes

Each fix has a test that was seen failing before it (negative control) and passing after.

- **No safety net for coroutines (the whole app).** `AppViewModel` had 286 bare
  `viewModelScope` launches, nine long-lived scopes (`TerminalSessionManager`, `TunnelManager`,
  `CurrentWifi`, the MCP server and service, automation runs, the widget) had no
  `CoroutineExceptionHandler`, and about 20 screens used `rememberCoroutineScope` and
  `LaunchedEffect` bare: any exception one of them let out ended the process. `CrashGuard` is now
  the one net. The view model launches on `safeScope`, long-lived scopes come from
  `CrashGuard.scope`, screens use `rememberSafeCoroutineScope` and `SafeLaunchedEffect`. In a
  release build the error goes into Crash history through #164's `CrashRecorder` (one recorder,
  one report format, its thread line saying "kept running: caught in …"), with a short message for
  work someone asked for; debug builds and tests still crash, so a bug is never hidden where it
  would be found. A screen's scope has its own `SupervisorJob` under the composition: with only a
  handler, a failing launch still cancelled the window's effect job and froze it. What #167
  brought (setting writes, the Fleet retry, Host Scan's abandoned name lookups) is on it too.
  Tests: `CrashGuardSourceTest` (every coroutine in the app is on the net; it failed on one launch
  put back on `viewModelScope`), `CrashGuardRobolectricTest` (recording, report format, loud debug,
  cancellation), `SafeEffectsRobolectricTest` (a failing effect and a failing tap are recorded and
  the screen keeps updating; it failed with the `SupervisorJob` removed).
- **The background-session service could end the app.** It is started with
  `startForegroundService`; an update listing no sessions stopped it before `startForeground`,
  and a stop that arrived before the service had taken its start (a session that connected and
  dropped at once) brought it down with `stopService`. Android then ends the app with "did not
  then call Service.startForeground()", which nothing can catch. Every such start now enters the
  foreground first, and `SessionService.update`/`stop` are the one way in.
  Test: `SessionServiceStopTest` (device).
- **File pickers and save dialogs with no app to answer them.** Fleet push, VPN tunnel import,
  Files upload/download/folder, the text-file picker, backup export and restore, and the crash
  report's Save as file threw `ActivityNotFoundException`. They go through `launchOrTell`; the
  device-credential gate stays locked. Test: `SafeLaunchRobolectricTest` (a plain launch throws;
  `launchOrTell` says so).
- **Host Scan with SNMP off and an emptied SNMP port**: `NumberFormatException` in `startLanScan`
  (the checks skip that field while SNMP is off). An unusable port is now the default.
  Test: `HostScanRobolectricTest.anEmptySnmpPortWithSnmpOffDoesNotStopTheScan` (failed with the
  old `toInt()`).
- **Readers of remote output.** `RemoteParserFuzzTest` (seed 20261201, 1,500 rounds per reader
  plus edge cases, 60+ readers: RemoteParsers, Kube and the Kubernetes API rows, image updates,
  system specs, ssh_config, kubeconfig, backup checks, Proxmox, endpoint checks, DNS answers,
  WHOIS, notification links, Compose files, the phone's ping) found three: a Proxmox backup log
  with a guest ID too long for an Int, and ping output with such an `icmp_seq` or a time like
  `1.2.3`. Such lines are now skipped. The handover's other candidates were cleared: backup
  checks' `epochOf` reads at most two digits per field, and Host Scan's other fields are checked
  before they are read.

## Tests

Each new test was seen failing against the code before its fix (negative control):

| Test | Failed before the fix with |
| --- | --- |
| `CrashGuardSourceTest` | it named a launch put back on `viewModelScope` |
| `CrashGuardRobolectricTest` | with recording taken out: expected 1 Crash history entry, found 0 |
| `SafeEffectsRobolectricTest` | without the scope's own `SupervisorJob`: the screen stopped updating ("count 2" never appeared) |
| `SafeLaunchRobolectricTest` | a plain launch throws `ActivityNotFoundException` (asserted in the test itself) |
| `HostScanRobolectricTest.anEmptySnmpPortWithSnmpOffDoesNotStopTheScan` | `NumberFormatException: For input string: ""` |
| `RemoteParserFuzzTest`'s new edge cases | `NumberFormatException` on the ping and Proxmox lines |
| `SessionServiceStopTest` (device) | both tests: `ForegroundServiceDidNotStartInTimeException`, the app ended |

## What could not be checked

- **API 36 and 37.** The newest stable emulator is still 37.3.10 (checked with `sdkmanager` on
  2026-12-07), and it crash-loops on every API 36 and newer image, so API 35 is the newest Android
  this was run on.
- **A phone without a documents app.** Checked with Robolectric (`SafeLaunchRobolectricTest`),
  not on such a device; none is at hand.
- **Predictive back on the main window.** The app has not opted in to predictive back
  (`enableOnBackInvokedCallback`), so on API 35 its main window takes the swipe as a plain back
  even with predictive back forced on. The predictive path is checked on a pop-up
  (`E2ePredictiveBackPopupTest`), the case that crashed in v0.9.300.
- **What comes back from other apps.** Monkey stays inside the app, so a picker, the settings or
  another app it tried to open was refused and nothing came back from it.
- **The empty update to the background-session service** cannot be sent by today's callers (they
  leave empty lists out); the device test sends it directly.
- **`TextShare`'s share sheet** was left as it is: Android's own chooser answers it on every phone,
  and its callers already catch a failure.

# Pull request lanes, a lean push gate and testing at the source (2026-11-30)

The record of this pull request, from `main` after #167. Shipping #162 took 8 h 25 min from the
release agent starting to the push; 3 h 20 min of that went on gate runs (the passing one took
71 min), most of it re-running what CI runs anyway, and a test tool released mid-gate (Roborazzi
1.80.0) failed the blocking update check. The maintainer: app features, fixes and security shipments come
before helper tools. This pull request carries the decisions the maintainer approved that day. It is a
tooling pull request (Lane: dependency/tooling) and changes nothing in the app.

## User-visible changes

None in the app. For contributors (CONTRIBUTING.md):

- `./scripts/local-pr-check.sh` now runs only what CI cannot do, and only what the change touches.
  It runs the vulnerability scans every time. It reports available updates without failing on them,
  runs the instrumentation tests and crash smoke on your device, and runs the device suites your
  change needs. `--full` still runs everything.
- `./scripts/device-sweep.sh` runs the device suites for a change, an area (`--area tunnels`) or one
  suite in one command, and prints a table of what ran.
- Each pull request names its lane: an app change, a security fix, or a dependency or tooling update.

## What changed

- **Lanes** (AGENTS.md, "Pull request lanes"; the PR template's `Lane:` line). App pull requests
  carry no dependency update unless a feature needs it. A reachable vulnerability with a fix ships
  alone, the same day. Dependabot's pull requests merge on their own once CI passes; a runtime
  library a feature relies on also runs that feature's device suites. `.github/dependabot.yml`
  splits Gradle into `gradle-runtime` and `gradle-tooling` (each with a `-major` group), so a test or
  build tool never arrives with a library the app ships; the tailscale.com hold stays.
  `change-scope.py check` keeps the tooling list equal to the map's.
- **The lean push gate** (`scripts/local-pr-check.sh`), cheapest first:
  1. the secret scan;
  2. the docs' relative links (new: `scripts/check-doc-links.py`);
  3. the scripts' self-tests;
  4. the Actions allowlist, the duplicate check, and the Go library's tests and licences;
  5. the vulnerability scans, blocking and never skippable;
  6. the update check, report only, with its list written for the dependency lane;
  7. the API 35 instrumentation tests, then the crash smoke;
  8. the fixture suites the changed paths need.

  Lint, the unit tests and their repeats, the release build and CodeQL are left to CI. Each step
  has its inputs. A step is skipped, and the summary says so, when none of its inputs differ from
  the base or when they have not changed since it last passed. A change to what builds the app
  reruns every build step. `--plan` shows what would run and why. `--full` keeps the old complete
  run (the update check blocking, CodeQL included), now fetching the workflow's CodeQL 2.27.6
  bundles itself, checked against their digests, instead of asking for an install. The machine
  has 2.27.5, which it refuses with a clear message.
- **Test at the source.** `scripts/device-suites.toml` is the one map from changed paths and
  libraries to device suites: 23 suites, 13 areas, unknown paths to a smoke set. The sweep and the
  gate both read it, and `change-scope.py check` fails on a suite whose class, opt-in or fixture is
  gone. `scripts/device-sweep.sh` does these things:
  - pins the serial, installs from clean and keeps the screen on;
  - closes dialogs that steal focus and provisions the lab host once;
  - runs the suites through `test-hosts.sh suite`;
  - reruns a suite once only for a known device-side setup failure, labelled;
  - prints a table.

  The crash smoke (`scripts/crash-smoke.sh`, which the crash sweep adds) is a script suite in every
  area with screens. It runs last, on its own clean install, and never runs twice. Until the
  script is on the branch, the sweep and the gate say so and skip it.
- **Repeats on one processor move to CI.** PR Check's new **Repeat changed tests on one processor**
  job runs the changed test classes five more times with `--cpus 1`, beside Build & Test. The
  numbers that decided it are below.
- **Expired fixture credentials.** Found by this unit's sweep: the tailnet's phone key and the
  Nebula lab's certificates last a day. A sweep the day after the fixtures came up therefore failed
  five tunnel suites with "authkey expired" and "Nebula CA certificate is invalid or expired", which
  read as app failures. The sweep now reads when each credential ends: the key's end, which
  `test-hosts.sh` now records, and the certificates' NotAfter. A suite whose credential would end
  before the sweep could finish is reported "not run: fixture credentials expired", with the
  `test-hosts.sh` command that renews it. The gate stops as "not run", not FAILED.
- **The Dependabot checksum fixup runs again.** On #164 the
  `dependabot-verification-metadata.yml` workflow ended in startup_failure, with no job and no check
  (run 47682662668). Its annotation: "GitHub restricts `pull_request_target` on public repositories
  by default. To allow the event trigger, configure an Actions policy." GitHub's docs say that
  default was enforced from 2026-12-02. #162's run on Nov 30 was still "skipped". The fixup now runs
  on `pull_request`, as GitHub recommends. The job's `permissions:` raises the read-only token that
  Dependabot's runs start with, which GitHub allows for Dependabot. It is still limited to
  Dependabot's own Gradle branches, checks out main, and reads only the version catalog from the
  pull request. `test-workflow-guards.sh` fails on any workflow that triggers on
  `pull_request_target`, and on a fixup open to other pull requests or checking out their code. Six
  broken copies show it failing, and so does `main`'s file. The alternative was an maintainer setting
  (Settings › Actions › Policies, an event policy allowing `pull_request_target`); with this change
  none is needed.
- **The gate's device step picks the device by `ANDROID_SERIAL` alone.** It also passed `--serial`,
  and AGP 9.5 fails on a device that option matches: it removes the serial from Gradle's read-only
  list, so the step died in 12 s with UnsupportedOperationException and 0 tests. The
  disassembled task shows the `List.remove` on the `ListProperty`'s value. Found by the timing
  runs, guarded in `test-local-pr-check.sh`.
- **The gate can run under the machine lock itself.** On a shared machine it is heavy work that
  needs the lock, and it relied on its caller to hold it. With `OMNITERM_MACHINE_LOCK` (a lock
  command taking `status`, `try` and `release`) and `OMNITERM_MACHINE_LOCK_OWNER` set:
  - a lock the owner already holds is used and left held, so no one can take it between the gate
    and the caller's next job;
  - a free one is taken before the first step and released when the gate ends, however it ends;
  - one another owner holds stops the gate with "nothing ran".

  Without them it takes no lock, and AGENTS.md says the caller must hold one.
  `test-local-pr-check.sh` runs the gate against a stand-in lock another owner holds. On passing and
  failing runs it checks that a free lock is taken and given back, and that a lock the caller held
  is still the caller's afterwards. The first version released a lock its caller held. The
  coordinator found that design gap, and the guard fails on that version.
- **Release freeze** (AGENTS.md, `docs/RELEASE_RUNBOOK.md`). A release is the automatic `main`
  prerelease. While one ships, new requests go to the next pull request, except a security fix or
  "in this PR". A stable tag is made only when the maintainer says "prod release".

## Measurements

The one-processor repeats were measured on the 91 classes #162 and #163 changed, on a 6-core desktop:

| Run | Five repeats | Per repeat |
| --- | --- | --- |
| Four workers | 1036 s | 3 min 27 s |
| One processor (`--cpus 1`) | 1424 s | 4 min 41 s |

The compile, on every processor first, took 36 s. One processor takes 1.37 times as long as four.
On CI, Build & Test's five four-processor repeats of #162's 87 classes took 1102 s (18 min 22 s), so
the one-processor job needs about 25 minutes for a change that size, plus setup. That runs beside
Build & Test, which takes 34 min (#163) to 53 min (#162). Decision: the job runs on CI, and the push
gate no longer runs the repeats (they took 23.5 of #162's 71 gate minutes). It has no class cap,
because Build & Test's 60-minute limit binds first, at about 120 changed classes. This pull request
changes no test class, so its own run of the job shows only the job's setup cost; the first large
change confirms the estimate (backlog).

## The gate on three real diffs

Each base is this branch's head with one real change taken back out:
- docs only: the README, WORK_PROGRESS and backlog changes of #163;
- tests only: 24c2f6f, unit and instrumentation tests;
- the app's tunnel code: 3a435a3's `TunnelManager.kt` and tests.

Each run started with no record of earlier passes.

| Step | Docs only (3 files) | Tests only (7 files) | Tunnel code (3 files) |
| --- | --- | --- | --- |
| secrets | 11 s | 6 s | 7 s |
| docs | 0 s | 0 s | 0 s |
| scripts | skipped | 20 s | 21 s |
| allowlist | 1 s | 1 s | 1 s |
| duplicates | skipped | skipped | 1 s |
| tunnel (Go) | skipped | skipped | skipped |
| vulnerabilities | 13 s | 11 s | 13 s |
| updates (report) | 6 s | 0 s | 0 s |
| device, API 35 | skipped | 3 min 45 s | 3 min 51 s |
| crash-smoke | skipped (not on the branch yet) | skipped (not on the branch yet) | skipped (not on the branch yet) |
| suites | skipped (none needed) | 10 min 56 s, 8 tunnel suites | 11 min 18 s, 8 tunnel suites and app-surfaces |
| **total** | **31 s** | **15 min 22 s** | **15 min 53 s** |

All three passed. The device step ran 144 instrumentation tests each time: 48 passed, and the 96
E2e tests without their opt-in skipped. #162's passing gate took 71 minutes. The tests-only diff
changes the tunnel E2e suites and `TunnelDeviceActions.kt`, so it selects the tunnel suites. Its
JVM tests run, and are repeated, in PR Check.

## Negative controls, each seen failing

- **A vulnerable pin fails the gate.** `github.com/klauspost/compress` taken back to v1.20.1 in
  `tunnel/`: the vulnerabilities step FAILED on GHSA-fpmh-frq8-7rj8 (high, fixed in 1.20.2), 2 min
  16 s in. Nothing after it ran.
- **An outdated pin that is not vulnerable is only reported.** This branch carries 10 updates
  Dependabot would propose, such as golang.org/x/crypto v0.59.0 (v0.60.0 is out) and Roborazzi 1.80.0
  (1.81.0). Every gate run listed them in `dependency-updates.txt` and passed. `--full` fails on
  them, by design.
- **A tunnel change selects the tunnel suites.** The tunnel diff's plan names the 8 tunnel suites and
  the smoke set. `scripts/test-change-scope.py` pins it, shown failing against the old map, which
  gave the app's tunnel code no smoke suites.
- **An unchanged-input step is skipped and a changed one is not.** On the docs-only diff every build
  step was skipped. The scans, the update report and the docs ran. The gate on this branch
  against `main`, run twice: first 41 s with the scripts step run (20 of its inputs differ), then
  20 s with it skipped ("its inputs are unchanged since it passed on 47d961136"), and the scans
  still ran both times. `test-local-pr-check.sh` pins the same rule on a plan.
- **Removing the vulnerability step fails a guard.** `scripts/test-local-pr-check.sh` builds broken
  copies of the gate and fails each:
  - the step left out of the push list;
  - the step made skippable;
  - the step left out of `--full`;
  - govulncheck or the Go packages dropped;
  - a scan's failure ignored;
  - an option that could turn the scans off;
  - a record consulted before the always-run list;
  - the update check made blocking, or able to fail the push gate.

  The same holds for the crash smoke: not a step, not right after the device tests, its failure
  ignored, run twice, or a missing script failing the gate. It also holds for expired credentials
  reported as FAILED.
- **A planted failing crash smoke fails the gate.** An untracked `scripts/crash-smoke.sh` printed
  "FATAL EXCEPTION: main (planted)" and exited 1. On the emulator, the gate's crash-smoke step ran it
  once through `device-sweep.sh` on a clean install, showed its log tail, and FAILED. The gate stopped
  there, 1 min 02 s in, and the suites never ran. `test-local-pr-check.sh` and
  `test-device-sweep.sh` pin the step and the sweep. They fail on copies that drop the step, ignore
  its failure, run it twice, or fail on a missing script.
- **An expired Nebula CA is reported "not run", never run.** On the emulator, with a well-formed
  Nebula configuration whose CA had expired an hour earlier, `device-sweep.sh --suite nebula`
  exited 2 in 0 s. Its row read "not run: fixture credentials expired — run ./scripts/test-hosts.sh
  nebula (nebula_config valid until 2026-12-07 05:14)", and logcat showed no instrumentation. The
  real configuration was put back afterwards. `test-device-sweep.sh` and `test-change-scope.py` pin
  the rule: an expired CA, a certificate ending mid-sweep, an expired or old tailnet key, and an
  unreadable configuration are not run, and fresh ones are run. Both tests fail on the code before
  the change.
- **The gate's own snapshot no longer leaks into its self-tests.** Found by the first timing runs.
  The gate exports `OMNITERM_GATE_SNAPSHOT`, and `test-change-scope.py` and
  `test-local-pr-check.sh` read their scratch repositories as that snapshot. Any base that changes a
  step input therefore failed "expected 'skip', got 'run'". Reproduced by running them with the
  variable set, then fixed.
- **The scans no longer read release graphs built from other files.** Found by the dogfood run after
  merging #164. The gate reused the SBOMs in `build/` when nothing that resolves them differed from
  the base. But `build/` is shared by every gate run whatever its record, and those SBOMs had been
  built at 00:10 by a run with another state, before #164's catalog change. The scan passed on
  graphs that lacked #164's new libraries. The gate now records what the SBOMs were built from next to
  them (`build/omniterm-gate-sboms`, which a clean removes) and rebuilds them when there is no such
  record or what resolves them changed since. `test-local-pr-check.sh` pins this on the gate's own
  text: no record means a rebuild even with nothing differing from the base; a recorded build is
  reused; a catalog change or `--fresh` rebuilds. It fails on three broken copies and on the gate
  before the change.
- **Uncommitted files no longer fail the gate's own plan test.** Found by the planted crash smoke:
  `test-local-pr-check.sh` recorded every step but no suite before planning against the checkout, so
  an untracked file that maps to a suite made its plan say "crash-smoke=run" and the gate stopped in
  its scripts step. It now records the suites too, and passes with an untracked crash smoke and app
  file in the checkout.

## Device checks

API 35 emulator (AVD `proc-api35`, serial `emulator-5582`), the repository's fixtures, debug build
of this branch: `ANDROID_SERIAL=emulator-5582 ./scripts/device-sweep.sh --area tunnels`, after
renewing the tailnet key and the Nebula lab (`test-hosts.sh tailnet-phone`, `nebula`):

| Suite | Install | Executed | Failed | Time | Result |
| --- | --- | --- | --- | --- | --- |
| proxmox-tailnet | clean, lab host | 1 | 0 | 20 s | passed |
| vpn | clean, lab host | 1 | 0 | 216 s | passed |
| tailscale | clean, lab host | 1 | 0 | 27 s | passed |
| nebula | clean, lab host | 1 | 0 | 49 s | passed |
| share-wireguard | clean, lab host | 1 | 0 | 134 s | passed |
| share-tailscale | clean, lab host | 1 | 0 | 22 s | passed |
| share-nebula | clean, lab host | 1 | 0 | 12 s | passed |
| access | clean, Access fixture library, lab host | 1 | 0 | 132 s | passed |

The sweep took 678 s. The same sweep a day after the fixtures came up, before the renewal, failed
proxmox-tailnet, tailscale and share-tailscale ("authkey expired") and nebula and share-nebula
("Nebula CA certificate is invalid or expired"). Those failures led to the credential check above.
`--suite paste-confirm` (newly mapped) passed in 46 s. The tests-only and tunnel-code timing runs
above ran the same 8 suites again, all passing, after the shared Headscale moved to 0.29.8 with
fresh tailnet keys.

# The maintainer's 2026-12-01 fixes, and retry in Fleet (2026-12-04)

The record of this pull request, from `main` at c3ab905. The maintainer's report of 2026-12-01 (Term,
the host sort, a renamed tunnel, the control-mode "i"), one backlog row (Host Scan's name lookup),
the Fleet ask of 2026-12-04 ("in fleet mode when a command execution fails add an option to retry
(individually as well as retry all failed)") and one test that failed now and then. An app pull
request; the lane is "app (maintainer's fixes)".

## User-visible changes

- **Term lists every host's sessions.** The top of Term's list has **All hosts** (the default) and
  **This host**. All hosts lists the open and saved sessions of every host, so a session left
  running on another host is one tap away; This host is the list as it was. The choice is
  remembered and a backup brings it back.
- **The host sort runs either way.** The Hosts sort menu offers each order both ways: Name (A to Z,
  Z to A), Status (online first, offline first), Health (lowest score first, highest first),
  Latency (fastest first, slowest first), CPU use and Memory use (highest first, lowest first).
  Hosts without a reading stay last either way. Remembered, and in backups.
- **A renamed tunnel shows its new name at once** on every badge (host list, host bars, Term's
  cards and panes, Fleet, bookmarks, port forwards, Proxmox, shares) and in a "tunnel is down"
  reason, without restarting the tunnel.
- **The "i" next to "Attach in control mode" opens on a tap** and says what control mode does
  first: it keeps every line of output, so scrolling back, Find in terminal and Copy all have all
  of it. Then why, when to turn it on or leave it off, and that it is experimental, with a Close
  button. It is a full-size button (48 dp).
- **Host Scan gives up on a device's name after about a second** for every device without one,
  instead of waiting several seconds on each.
- **Retry in Fleet.** When a run ends, each host that failed or was not run has **Retry** on its
  card, and the run has **Retry all failed (N)**. A retry, after the usual confirmation, runs the
  same command with the same values (or pushes the same file) on those hosts only, the way the run
  ran: with sudo (asked again), in tmux or not, in the same rolling batches stopping at the same
  failures, within the same time limit, whatever Broadcast's switches say now. Hosts with Auto
  refresh off are tried too, and a host behind a tunnel goes through it as always. A retry is the
  run's next attempt on each host: its card says **Attempt 2**, the run's report and History keep
  every attempt, and the run counts a host by its last one. It is no longer a run of its own.
- **Retry from History**, also for runs Tasker, a schedule, an alert or an AI assistant started:
  a run with failed hosts offers Retry on each and Retry all failed; the run comes back onto the
  cards and retries as above. Not offered for a push (the file is not kept) or for a command whose
  typed or AI-given `{{placeholder}}` values are not kept; the details say why.

## Fixes

### Term: all hosts' sessions (item 1)

Term listed only the selected host's sessions, and other hosts' sessions only in the OPEN menu.
`TermSessionScope` (`All`, the default, or `ThisHost`) decides what the list shows
(`inTermScope`), saved as `term_session_scope` and carried by backups.

### The host sort's direction (item 2), and a setting put back for a moment (item 7)

`sortHosts` had one direction per order. `SortDirection` (`Natural`, `Reversed`) is saved as
`host_sort_direction`, carried by backups; `sortedByReading` keeps hosts without a reading last
either way, and ties keep name order. The menu is built by the shared `SortMenuItems`, which the
Files and share-browser sort menus now use too (they already offered both directions).

The flaky `FleetRollingRunRobolectricTest.aRunAllowingAShareOfFailuresGoesOnUntilMoreHaveFailed`
had a real cause in the app: a setter shows its value at once and writes it in the background, and
the model re-reads every setting from each list the database sends. A list read before a write
landed (the one the batch size's write sent, while the failure share's write was still on its way)
put the old value back, so the failure share read 0 for a moment after 25 was picked and a run
started in that moment stopped at the first failure. `SettingWrites` keeps each saved value over
such lists until the database holds it (a failed write lets the stored value back); every setting
goes through it.

### A renamed tunnel's name (item 3)

A running tunnel kept the name it started with (`TunnelManager`'s running entry and its status),
and every badge read that copy. Names are now looked up by tunnel ID when shown:
`TunnelManager.names` follows the saved tunnels, `LiveRoutes.route` takes the names, and Nebula's
messages use them too. Saving a new name rechecks the hosts and shares whose "tunnel is down"
reason names it.

### The control-mode "i" (item 4)

It was a tooltip that opened only on a long press, on an 18 dp icon. The shared `InfoHint`
(in `OmniComponents.kt`) is a 48 dp button that opens the explanation in a dialog with Close.

The maintainer, 2026-12-07: "the control mode description is actually not meaningful, doesn't say what
it does". It described the mechanism. The title is now the option's name, and the text leads with
the result. Each claim was checked against the code. A regular attach takes tmux's drawn screen,
and output faster than the connection carries is skipped (`resyncTmuxScrollbackFor`'s note).
Scrolling back refetches the skipped lines from tmux's history, but Find in terminal and Copy all
read the local scrollback (`terminalMatchesFor`, `terminalBufferTextFor`) and miss them until then.
Control mode streams every line, up to the scrollback size in Settings (`terminalScrollbackLimit`).
It follows one pane (`activePaneId`). The choice is kept per host (`tmuxControlModeFor`), and a
resumed session keeps its own (`PersistentSessionEntity.controlMode`). The dialog was checked on
the emulator at font scale 1.0 and 2.0.

### Host Scan's reverse DNS limit (backlog)

The JDK resolver takes no timeout and does not stop when interrupted, so the 1.2 s limit around it
waited for the resolver's own give-up (seconds) on every device without a name.
`boundedReverseDns` runs the lookup outside the caller and returns at the limit; the backlog row is
marked done.

### Retry in Fleet (2026-12-04)

A retry was a new run (source "Retry") from Broadcast's current switches, and History could not
retry. Now a retry is the run's next attempt: `fleet_run_hosts` has an `attempt` column (part of
its key) and `fleet_runs` keeps the run's options (`inTmux`, `batchSize`, `stopOnFailure`,
`failurePercent`, `timeoutMs`; sudo was kept already), database version 34 with a migration that
makes every saved result attempt 1. `FleetRunOptions` carries the options, `FleetRetry` decides
which hosts and which saved runs can be retried, and the batch loop (`runFleetHosts`) runs a first
run and a retry alike, each attempt in tmux with its own session. Backups carry attempts and
options. The History list counts each host by its last attempt.

Found on the emulator after merging main (2026-12-07): History, asked to open a run that was not in
its list yet (a run saved a moment earlier, as a link from Recent calls or a Tasker run can be),
gave up at once and showed the list, so the run's Retry never appeared. It now waits up to 3 s for
the run, and each new list restarts the wait. `E2eRollingFleetTest` asks for the Tasker run before
saving it: on the old code it failed at that step every time, and it passes with the change.

## Tests

Every new test was run against the code before the fix first, in a copy of the tree with the old
code put back, and failed there:

| Test | Failed before the fix with |
| --- | --- |
| `TermSessionScopeTest.allHostsIsTheDefault...` | host B listed none of host A's sessions |
| `TermHostViewRobolectricTest.underAllHostsASecondHostListsTheFirstsSession...` | host B's list never showed host A's saved session |
| `HostListTest` (5 "the other way" tests) | the order ran the one fixed way |
| `SettingWritesTest` (2 tests) | the failure share read 0 after 25; an older save won over a newer |
| `TunnelRenameRobolectricTest` | badges kept the old name |
| `InfoHintRobolectricTest` | the "i" was 14 dp wide and a tap opened nothing |
| `ReverseDnsTimeoutTest.aLookupThatIgnoresItsInterrupt...` | gave up after 3017 ms, not at 200 ms |
| `FleetRetryRobolectricTest` | no Retry on a failed card |
| `FleetRunHistoryRobolectricTest.aRetryIsTheNextAttempt...` | the retry was a run of its own |
| `FleetRunHistoryRobolectricTest.aRetryRunsTheWayItsRunRan...` | the retry ran in tmux after the switch changed |
| `FleetRunHistoryRobolectricTest.aRunAnotherAppStarted...` | History had no retry |

Three earlier `TermHostViewRobolectricTest` tests that keep one host's sessions off another's list now pick This host.
`FleetRetryRulesTest` covers which runs and hosts can be retried; `HistoryBackupRobolectricTest`,
`BackupCoverageTest` and the device `AppDatabaseMigrationTest` cover the new columns.

## Device checks

On an API 35 emulator (AVD `f1-api35`, serial `emulator-5588`) against the repository's fixture
hosts (`./scripts/test-hosts.sh suite ...`); every screenshot was looked at.

| Suite | Result | What it shows |
| --- | --- | --- |
| `E2eTermScopeTest` (new) | OK, 8 s | Term on a second host lists the demo host's running session under **All hosts**, and not under **This host**; the choice is saved. The "i" next to "Attach in control mode" is 48 dp and a tap opens the explanation with Close. |
| `E2eRollingFleetTest` | OK, 20 s | A run fails on one host and leaves the other not run: each card has **Retry** and the run **Retry all failed (2)**. Retrying one host makes its card **Attempt 2**, then **Retry all failed (1)** retries the other; History keeps both attempts in one run. A failed Tasker run in History offers **Retry all failed (1)** and its retry ends as attempt 2 of that run. |
| `E2eVpnTunnelTest` | OK, 218 s | A host's tunnel badge shows the tunnel's new name right after a rename on the VPN tunnels screen, while the tunnel keeps running. |
| `E2eHostSortTest` | OK | CPU and memory sorts both ways, hosts without a reading last, in Light and Dark. |
| `E2eBackupRestoreSettingsTest` | OK | A backup made with the settings changed (the host sort and its direction, Term's All hosts / This host among them) brings each back after an uninstall and a clean install. |
| `AppDatabaseMigrationTest` | OK, 18 tests | Every older database up to version 34, with saved run results becoming attempt 1. |

`android layout` on Term's connect card: the "i" button's bounds are 126 x 126 px at density 420,
which is 48 dp, and the "Attach in control mode" row is 48 dp tall; a tap at its centre opened the
explanation.

Notes from the runs: the migration suite's version-26 test inserted a run result without the new
`attempt` column and was updated; the host sort suite needs no other host at its fixture address
(the demo host that earlier suites leave is one, so it ran after the app's data was cleared); a
retried card's "Attempt 2" label got a gap before the status after the first pictures showed it
touching.

# Crash fixes: the maintainer's 2026-12-01 report on v0.9.300-main.1

The record of this pull request, from main after #162: two crashes the maintainer hit on the
v0.9.300-main.1 prerelease (Samsung SM-S918B, Android 17), and two changes that make a crash report
easy to send. Lane: app fix. Review and merge remain the maintainer's.
- The app's text is set in Public Sans and data (addresses, values, commands) in JetBrains Mono, both
  bundled, so Android and iOS will look alike; the Oxanium display face is gone.
- New colours in every theme: calm greys, one teal accent for the selected tab and main actions, and
  green, amber and red only for state. Dark is a very dark grey; AMOLED's page and bars are black
  with rows a faint step up. High Contrast keeps its 7:1 colours.
- The terminal: red, magenta and grey text read clearly on dark terminals (they were 2.3 to 4.1:1),
  High Contrast Light has its own colours at 7:1, and the extra keys are quiet, with a latched Ctrl,
  Alt or Shift shown in the accent.

## User-visible changes

- A back swipe no longer crashes the app when a menu or other pop-up closes during the swipe
  ("This input is not added to any dispatcher").
- Containers → Images no longer crashes on a host where an image has more than one tag ("Key …
  was already used"). Each tag has its own row, and every list in the app that keys its rows now
  copes with a repeated entry instead of crashing.
- Remove on a Containers → Images row removes that tag only (`rmi <repository:tag>`, Docker and
  Podman alike): the image stays while it has another tag and goes with its last one, and a row with
  no tag (`<none>`) removes its image by ID. Picks go by row too. When a container uses the image,
  Docker or Podman refuses and its refusal stays on screen; the app then names the containers and
  asks again before forcing it (`rmi -f`), saying that Podman deletes those containers too and
  Docker keeps them. Before, Remove ran `rmi -f <image ID>`: it deleted the image with every tag and
  forced past any container using it, while the question named one tag.
- Report on GitHub (on the crash screen and in Crash history) opens the prefilled issue in the
  browser. Before, it only copied the link. Only when no app can open web links does it copy the
  full report, and it says so.
- Crash history and the crash screen have **Save as file**: Android's save dialog keeps the whole
  report (app version, phone, thread, the full error with every cause) as a text file wherever you
  pick, ready to drop into the GitHub issue. No permission is needed.
- Crashes are recorded from the moment the app starts, so a crash in a widget, a notification
  action, an automation, a scheduled job or the AI assistant service reaches Crash history too.

## Causes

- Back swipe: Compose UI 1.13.0 (Compose BOM 2026.11.01, merged in #162) gives every focusable
  pop-up its own back input from androidx.navigationevent and removes it when the pop-up leaves.
  Android keeps animating a gesture's progress into the callback it started with, and
  navigationevent 1.1.x throws when that input has no dispatcher. navigationevent 1.2.0 (stable)
  ignores events sent to a removed input (b/515890298). This pull request requires it through a
  dependency constraint, its one dependency change, because the fix needs it. The trace was
  deobfuscated with the R8 mapping of a local release build of e1c0179 whose code matches the
  published APK's.
- Images: `docker images` lists an image once per tag, and the list keyed its rows by runtime and
  image ID.
- Image removal: one command (`RemoteCommands.dockerImagesRemove`) and one ViewModel path
  (`removeDockerImages`) now serve a row's Remove and a batch of picks, for Docker and Podman. The
  maintainer set the behaviour on 2026-12-01, after this unit found that a row's Remove deleted every tag.
  Whether a container keeps an image is asked after the unforced removal: each row still on the host
  is looked up by its full image ID (`ps -a --filter ancestor=`), as the list holds only 12
  characters of it and Podman compares the whole ID.
- Report on GitHub: it asked `resolveActivity` first, which on Android 11+ can answer null for a
  browser the app may not see, and then copied the link instead of opening it.
- Crash history: the recorder started in MainActivity, so a process started by a widget, a
  receiver, a job or the MCP service recorded nothing. It now starts in the Application.

# Paste asks before it sends (2026-11-30)

The record of this pull request, from `main` after #162. The maintainer's report: "when pasting text in
terminal the paste happens before the confirmation dialogue looks like a race conditions". An app
fix on its own pull request, ahead of the stable release; security-relevant, because a paste could
run commands without the confirmation the user expected.

## User-visible changes

- A paste with a line break asks first at any length, as a paste longer than 100 characters
  already did, whether it comes from **⋮ OPT › Paste from clipboard** or from the keyboard's
  clipboard or Paste. Nothing is sent until you tap **Paste**, and **Cancel** sends nothing. Before,
  a paste of up to 100 characters went straight to the terminal, line breaks and all, so each line
  ran on a shell without bracketed paste (sh, dash, BusyBox, older bash).
- After a paste is sent, a short notice says "Sent N characters to terminal." It was a "Terminal
  paste" dialog with OK, which opened after the text had already run and read like a confirmation
  that came too late.
- The confirmation says why it asks: a line break presses Enter, so the terminal may run the line
  as soon as it arrives. Its count is in characters, as the limit is; an emoji counted as two.
- While a paste waits for your answer, nothing you type reaches the terminal.

## Fix

What the maintainer saw, found on the API 35 emulator with Gboard and the repository's SSH fixture (a
BusyBox shell, no bracketed paste): a paste of 100 characters or fewer went out at once, whatever
it held. **Paste from clipboard** with 45 characters on several lines ran each line, and then a
modal "Terminal paste: Sent 45 characters to terminal. OK" opened. The policy behind it
(`terminalClipboardPasteAction`) asked only for more than 100 characters, and the keyboard field
asked for a line break only while typing to several terminals. A paste over 100 characters was
held correctly: Gboard commits a paste from its clipboard, or its Paste, as one edit (seen in a
probe log: one edit of 672 characters, then no bytes until the answer).

A race in the keyboard field, found in the code and reproduced in a test: when a paste was held for
the dialog, the field kept the pasted text until its next frame. A keyboard's follow-up edit in that
frame (finishing its composing text, moving the selection; Gboard sends such edits within 1 to 4 ms
of a commit) was then diffed against the paste. In swipe-typing mode that pressed Enter on the
first line and sent the remaining lines while the dialog was open; a keyboard that commits a paste
in pieces sent the pieces before the one that asked.

The fix, one rule for every way in (`terminalPasteNeedsConfirmation` in `AppViewModel.kt`): a paste
asks first when it is longer than 100 characters (counted as characters, not UTF-16 units) or holds
a line break, other than a single Enter on its own. The Paste from clipboard button, the keyboard
field and the confirmed-paste path all use it. While a paste waits for its answer the keyboard
field sends nothing: text a keyboard adds after the paste joins it, other edits and keys are
dropped. A sent paste shows a toast instead of the modal dialog; an interrupted one keeps its
dialog. A hardware keyboard's Ctrl+V and Ctrl+Shift+V send the control character, as a terminal
does, and Shift+Insert sends the Insert key; the Paste key, like a keyboard's own Paste, arrives as
one edit in the field and follows the rule.

Why a short paste with a line break always asks, typing broadcast or not: a line break is Enter.
On a shell without bracketed paste each line runs as it arrives, which is what the maintainer saw; a
short single line only lands on the command line. A keyboard's Enter key, alone, is not a paste.
`pasteText(String)`, which the field now calls only with text the rule let through, keeps its old
check (a line break while typing to several terminals) because device suites use it to type their
commands.

Tests (negative control: the new tests run on `origin/main`'s code, e1c0179, then with the fix):

- `TerminalPasteConfirmRobolectricTest` (new) drives the real Term screen's hidden field through
  its keyboard connection, as a keyboard's clipboard does. On main 4 of 5 fail: the short paste with
  line breaks was sent before the answer (`expected:<[]> but was:<[echo one\recho two]>`), and in
  swipe-typing mode a selection change right after a 216-character paste sent
  `printf '%s\n' 'paste line 2 of six'…` while the dialog was open. With the fix all 5 pass:
  nothing before the answer, Cancel sends nothing, Paste sends the text once, then a toast and no
  dialog; typing and Enter stay plain typing.
- `TerminalClipboardPastePolicyTest`: two new cases fail on main (a line break at any length; 100
  emoji are 100 characters) and pass with the fix.
- Updated for the toast: `TerminalPasteReceiptRobolectricTest`, `E2eTerminalPasteOwnershipTest`.
  `TerminalBufferTextTest` covers `insertedCodePoints`, which replaces `insertedCodePointDelta`.
- With the fix, the 8 paste and terminal-input classes: 74 tests, 0 failures.

## Device checks

API 35 emulator (AVD `paste-api35`, serial `emulator-5584`, Gboard), the repository's SSH fixture
"E2E Foreground Demo" (BusyBox shell, no bracketed paste), debug build of this branch:

- `./scripts/test-hosts.sh suite E2eTerminalPasteConfirmTest omniterm_e2e_paste_confirm=yes`
  (new, opt-in): OK, 1 test, 8 cases in 21 s. Through the Paste from clipboard button and through
  the keyboard field, a short paste with line breaks and a single line over 100 characters, each
  cancelled and confirmed: the dialog named the characters; a typed fence command came back while
  the dialog was open with nothing of the paste ahead of it; Cancel sent nothing; Paste ran each
  line exactly once (counted in the terminal's buffer); no dialog after sending.
- By hand with Gboard, swipe-typing on (Gboard offers its clipboard there): the 24-character
  clip `echo GB-ONE⏎echo GB-TWO⏎`, from Gboard's Paste item chip and from its clipboard panel,
  opened "Paste 24 characters?" with the line-break explanation; Cancel showed "Paste cancelled.
  Nothing was sent." and nothing ran. With `cat -v` running on the fixture, Paste delivered the
  two lines once, with no stray bytes, and a "Sent 24 characters to terminal." toast showed
  instead of a dialog. **Paste from clipboard** with the same clip asked first too (it was sent at
  once before this change); Cancel sent nothing. Screenshots looked at for each step.
- During an earlier device batch the emulator itself crashed twice in its SwiftShader renderer
  ("Failed to find ColorBuffer"), once as the suite started; the suite then ran on a restart with
  the guest's Vulkan off. An emulator fault, not the app's.
### Phase 1: tokens and the terminal's colours

- `ui/theme`: `OmniPalette.kt` (one palette per theme, mapped onto Material's roles and the status
  colours, with a grey `bar` role), `Type.kt` (the type scale from two families), `Fonts.kt` (Public
  Sans and JetBrains Mono from resources), `Shape.kt` (radii and spacing), `OmniMotion.kt` (press,
  expand, sheet and metric timings added). The neon primitives in `Color.kt` are gone; it keeps the
  host palette (`Math.floorMod` became `mod`).
- `ThemePortabilityTest`: nothing Android- or JVM-only in `ui/theme` outside `Theme.kt` and
  `Fonts.kt`, with a planted-violation control. `ThemeContrastTest`: every role pair of every theme
  (text 4.5:1, High Contrast main text 7:1, edges and bars 3:1), with a broken-palette control.
- Terminal: the audit table is in `docs/design/UI_DIRECTION.md` section 4.6; `TerminalPaletteTest`
  checks every scheme in every theme (Solarized excepted by design), with xterm's own colours as the
  control. One list of schemes (`TERMINAL_SCHEMES`) replaces the two copies of the key set in
  `AppViewModel` and the list in Settings.
- Screenshot tests now compare against their pictures in PR Check, its repeats and the gate
  (`-Proborazzi.test.verify=true`, kept by `scripts/test-workflow-guards.sh`);
  `ThemeTokensScreenshotTest` draws the tokens in all five themes.
- Public Sans is credited in `NOTICE.md`, `THIRD_PARTY_NOTICES.md` and `res/raw/font_licenses.txt`,
  with xterm's and Solarized's colours.
- Taken onto current main (2026-12-11, branch `ui-console-phase1`): the tracked diff applied with
  only three conflicts (the backlog, the gate script and its workflow guards), each resolved by
  keeping main's newer structure and adding the verify flag and the `check_screenshots` guard to
  it. Validation: the seven theme test classes pass in verify mode (34 tests, 0 skipped); swapping
  the dark golden over the light one fails `light()` and was restored; the theme tour on the API 35
  emulator saved all 40 pictures at font scale 1.0 and 40 at 2.0 (all five themes, eight screens),
  inspected by eye (`unitUI-2026-11-30/phase1/` in the private handover); the debug APK grows by
  106,256 bytes against main (three Public Sans faces in, Oxanium out). The push gate's device
  step failed on two instrumentation tests that also fail on unmodified main in this environment
  (`AppLockLifecycleIntegrationTest` relock times out on a clean main install too;
  `GlobalAlertsPopupTest` failed once in the full package and passes alone on both), so they are
  not this change's; every other gate step passed. The tour test itself was adapted to the paste
  confirmation and the navigation decision dialogs that landed after it was written.

# Fix round: the maintainer's 2026-11-22 report

The record of this pull request, from main after #154: the fixes and asks from the maintainer's
2026-11-22 report (units A, B, C1 and C2), the automated dependency pull requests #155 to #159
folded in with the updates found since (unit D and the final unit), and the README, privacy and
guide pages for all of it. Shares through VPN tunnels, and the Servers sort and smoother swiping,
continue in the next pull request. The investigation behind the fixes (items 1, 9 and 10, and the
host-key finding; items 3, 5, 7 and 8: themes, Fleet swiping, the history chart and the host and
tunnel editors) is kept outside the repository; each fix below gives its cause, evidence and
negative control. Review and merge remain the maintainer's.

## User-visible changes

- The Term tab shows the selected host's own sessions, or its connect card when it has none, so
  "Attach in control mode" is there for every persistent host even while another host has
  sessions. The choice is also under New session in the session list and in the Open menu, each
  host remembers it, and a saved tmux session resumes the way it was started.
- A failed connection on a host's connect card shows its error once, with one Retry and a Dismiss
  in the card. Elsewhere (a session list, a live terminal, split view) the error row above stays.
- Resuming a saved tmux session asks about the host key the way a new connection does: a key you
  turned down earlier is asked about again, and after a key change "Remove & reconnect" resumes
  that session on that host, asking you to trust the new key. Before, resume failed with "Host key
  verification failed" and no prompt, and Remove & reconnect opened a new session on whichever
  host was selected.
- App Lock now asks again after you close the app (Back twice, or swiping it away in Recents), even
  inside the time you chose. Switching apps, Home, turning the screen off, rotating, and Android
  closing OmniTerm in the background keep it unlocked for that time, as before.
- "Keep sessions active in background?" is asked once. Its answer (Grant Permissions or Not now) is
  kept with the app's settings and comes back with a backup, so rotating, closing and reopening, or
  a new screen no longer asks again. Settings shows, under "Keep sessions alive in background",
  whether notification access and the battery-optimization exemption are on, with Grant Permissions
  while either is off.
- Every theme has its own status colours, tuned to its surfaces: green, amber, red and cyan text
  is readable on white in Light and High Contrast Light (it was neon, 1.5:1 on white), and High
  Contrast Dark uses brighter ones. Buttons filled with a status colour, such as Term's NEW
  SESSION, pick black or white text to match. Chart gridlines and greyed-out text stand out from
  the background in every theme, and the empty part of a gauge is a light band, no longer a navy
  band on white.
- The phone's status and navigation bar icons follow OmniTerm's theme, not the phone's: a dark
  OmniTerm on a light phone no longer hides the clock and battery, nor a light one on a dark phone.
- Dark is a very dark grey, with cards a step lighter; AMOLED stays pure black. High Contrast cards
  are neutral greys (High Contrast Light's were lavender).
- The selected tab, and the dot before "OMNITERM", use the theme's one accent. Each tab had its
  own colour, so Tools was red and Fleet green, as if they had failed or succeeded.
- A host's status dot always shows its status: green online, red offline, amber connecting, grey
  not known yet. The host's own colour is the stripe on its card, or a short bar before its name in
  pickers and menus. On the Servers and Fleet cards the dot was the host's colour, so a host
  coloured Copper looked like a warning.
- Host colours keep to the 2026-11-01 rule again: Blue, Magenta, Indigo, Pink, Violet, Purple,
  Lilac and Slate, none near a status colour (#137 had brought in Gold 4 degrees from amber, Teal
  next to cyan, Copper next to orange). What an existing host's colour becomes is listed under
  Fixes.
- Terminal: Solarized Dark uses Solarized's own 16 colours for text and backgrounds; High
  Contrast Dark's "App theme" terminal makes every coloured text 6.9:1 or more on black. Dark and
  AMOLED keep the standard xterm colours.
- Swiping on Fleet goes through all three tabs (Dashboard, Broadcast, Schedules); Schedules was
  skipped. Swiping back into a screen lands on its last tab, the one next to where you came from,
  so swiping back and forth returns to the same place.
- Monitor's history chart places each hour at its time: hours with no data (the host was off, or
  OmniTerm was not checking it) break the line and are shaded, instead of the hours either side
  being joined. Hours are your phone's clock hours (in India they showed as ":30"). Pick 1, 7 or 30
  days; ranges longer than Settings keeps are off, with the reason, and the kept length is offered
  when it is none of those. The chart updates while it is open, the counts agree (hours with data,
  and samples), and every line is in the host's colour rather than amber and red. A host's history
  also opens from its Servers card (⋮ → History), offline or not.
- The host editor and the tunnel editors have Cancel, Test and Save at the bottom of every tab and
  page. Save checks every tab, so jumping straight to Advanced and saving no longer keeps a port of
  70000: it opens Connection and says what to fix, and a tab you left with a problem has a mark
  after its name. Test tries the host as typed so far, from any tab. A tap outside or Back asks
  before it throws away unsaved changes; Cancel still closes at once. Next still walks a new host
  through the tabs.
- A failed connection's message stays with its host: picking another host on Term no longer shows
  it there, and coming back shows it again until you dismiss or retry it. An offline host's failed
  connect shows on its own card, not on the first online host's. A split pane's PICK menu
  offers "Attach in control mode" for each tmux host under New session, as the connect card does,
  and a tap on the words "Attach in control mode" ticks the box too.
- Monitor's live memory gauge and chart show how full memory is: green up to 70%, amber above
  it, red above 85%, as the host cards' figures do. Both were amber at every level, so 30% looked
  like a warning. The history chart keeps the host's colour.
- In the Light theme a selected filter chip, Term's SINGLE and VIEW buttons and the incoming-share
  card are the theme's light cyan, no longer Material's default lavender.
- Host Scan finds SNMP devices, SSH and Proxmox VE while it scans: a device shows "SNMP v2c" (it
  answers "public", with its name and description), "SNMP v3" (its engine ID and maker), "SSH" or
  "Proxmox VE", and a switch that ignores pings is found when it answers SNMP. Tapping one offers
  "Add as SNMP device", "Add as Proxmox VE server" and "Add as OmniTerm host", which open their
  Add dialogs filled in; nothing is saved until you save. Tools › SNMP devices has "Find devices",
  which opens Host Scan. Advanced options set the SNMP, SSH and Proxmox VE ports, and can turn
  SNMP off. Privacy: discovery runs only when you start a scan, stays on your local network, and
  sends no community other than "public" (one v2c request with "public" and one v3 discovery
  request, which carries no user or password, per address).
- Host Scan scans the Wi-Fi or Ethernet network the phone is on at its real size (a /24 to a /22),
  never mobile data or a VPN, and says why when it cannot. It has a "Pings per address" field (1
  to 5), shows its progress, lists devices as it finds them, and "Cancel scan" stops it at once.
  The network-share scan takes a typed /22 to /30 too.
- Files › Bookmarks shows the tunnel badge on a bookmark whose host is connected through a VPN
  tunnel, as the host list does.
- A host is checked again as soon as its way of connecting changes: when the phone joins or
  leaves a Wi-Fi its tunnel is not needed on, or moves between Wi-Fi and mobile data, and when you
  save a tunnel's Wi-Fi list. It no longer shows what the old route said, such as "Offline (tunnel
  down)" on the home Wi-Fi, until its next check.
- A WireGuard tunnel whose other end never answers is named as the reason: its hosts read
  "Offline (tunnel down)" with "Tunnel "home-wg" is not answering: its WireGuard peer has not
  replied since the tunnel started", instead of each host timing out as if it were down.
- A host connected through a VPN tunnel shows a small badge with the tunnel's name wherever it is
  connected: the host list, the host bar on Monitor, Files, Containers and Term, Term's session
  list and split panes, Fleet's cards, port forwards and Proxmox servers. It shows only while the
  connection really goes through the tunnel: on a Wi-Fi the tunnel is not needed on there is none,
  and it goes when the tunnel stops. Where there is little room it is the icon alone; a screen
  reader says "Connected through tunnel" and the name.
- A host whose VPN tunnel cannot start shows "Offline (tunnel down)", not "Online", with the
  tunnel's own reason (not signed in, could not start, waiting for approval) and a button to open
  VPN tunnels.
- Ping asks how many pings to send wherever you ping from: the Ping tab (it forgot the number
  when you left it), a host's Ping pop-up (it always sent 4) and a ping alert check (it always
  sent 1). 0 keeps pinging until you tap Stop, on the Ping tab and the pop-up; a check runs by
  itself, so it takes 1 to 10 and says why 0 is refused. The Ping tab and the pop-up each remember
  the last count. While a ping runs it shows how many were sent and lost, and at the end how it
  went or why it stopped: you tapped Stop, left the screen, sent OmniTerm to the background, or the
  phone's network changed. Each of those stops it; a ping until stopped used to keep running after
  you left the tab. A check of more than one ping shows its loss, such as "12 ms average, 33% lost
  (2 of 3 replied)".
- A host reached only through its VPN tunnel is not pinged or traced from the phone, which would go
  to it directly: Ping and Traceroute say "Ping through home-wg isn't available yet", and a ping
  check names the tunnel. On a Wi-Fi the tunnel is not needed on, the host is direct and is pinged,
  and on the Ping tab an address also saved as a host without a tunnel is pinged.
- The Servers sort button has two more choices, "CPU use (highest first)" and "Memory use (highest
  first)", sorting by the readings the cards show. A host without a reading (offline, not checked
  yet, or behind a tunnel that is down) goes last, in name order, and the cards slide to their new
  places as the readings change. The choice is remembered and comes back with a backup, as the
  other sort choices do.
- Swiping between tabs moves with your finger: the next tab's page slides in under it, the line
  under the tabs follows, and letting go settles on the page you swiped to (a quick flick is
  enough). Past a screen's last tab the whole screen moves, and the next screen slides in beside
  it. A short swipe slides back. Tapping a tab slides its page in; a tab two or more away fades
  over instead of sliding past the pages between, and a bottom-bar tap fades between screens. This
  is the same on Fleet, Monitor, Files, Containers, and Tools' Alerts, Scripts and Network. Before,
  a swipe did nothing until it had gone a fixed distance and then switched at once. Files' host
  bar opens and closes instead of popping in. With animations removed in Android's settings, all
  of it is instant.
- Dark theme: greyed-out text (times, hints) is easier to read on cards, and card and field
  borders are visible (they were nearly the colour of the card). AMOLED and Light borders, and
  Light's greyed-out text, are a little darker too.
- Restoring a backup shows its ping counts (Tools → Ping and a host's Ping) and Host Scan's
  pings, SNMP choice and ports at once. Before, the old ones stayed on screen until OmniTerm
  restarted, and the next ping saved them back over the restored ones.

## User-visible changes: shares through tunnels

- A network share (SMB, FTP, SFTP or WebDAV) can use a VPN tunnel, as a host can. Edit the share
  and pick the tunnel under "VPN tunnel", and, when the share has another address inside the
  tunnel, that address. None connects directly, as before.
- With a tunnel picked, the share is checked, tested and browsed only through it, never directly,
  even while the tunnel is down. On a Wi-Fi the tunnel is not needed on, it connects directly at
  its own address; on any other network, or one the phone cannot name, it goes through the tunnel.
- The share list and the open share's header show the tunnel's badge while the share's connection
  goes through it. A share whose tunnel cannot connect shows "Offline (tunnel down)" with the
  tunnel's reason and a button to open VPN tunnels, as a host does.
- When a share's route changes (you pick another tunnel or None, or the phone joins or leaves a
  Wi-Fi the tunnel is not needed on), what it had open over the old route is closed and the share
  is checked again at once over the new one. A transfer that was running says it stopped.
- A Cloudflare Access tunnel carries SSH only: an SFTP share can use it, at the Access hostname,
  and the editor says why an SMB, FTP or WebDAV share cannot.
- FTP through a tunnel works in passive mode, which OmniTerm always uses; active mode would need
  the server to connect back to the phone, and is refused with that reason.
- A tunnel a share uses cannot be deleted; the message names the share. A backup of your shares
  brings the tunnels they use, encrypted, and a share whose tunnel could not be restored stays
  pointed at it (and fails, saying the tunnel no longer exists) instead of connecting directly.
  That message names the share and says to pick another tunnel in the share's settings (it used
  to speak of "this host").
- OmniTerm has no FTPS (FTP over TLS): an FTP share is plain FTP, directly or through a tunnel.
- The first check of a share, or the first connection to a host, through a WireGuard or Tailscale
  tunnel that just started waits for the tunnel to finish connecting, instead of saying
  "unreachable" when the other end is slow to answer at first. It tries up to three times in the
  tunnel's first minute; after that, or once the tunnel is connected, one try is the answer.
- A share's card gives its name a line of its own, with the tunnel badge; its status is on the
  line below. Beside the card's buttons the status and badge used to leave the name a few letters,
  or none when the status said "Offline (tunnel down)".

- A host's **⋮** menu has **Turn off auto refresh** (and **Turn on auto refresh**). Off, OmniTerm
  leaves that host alone: it is not checked in the background or by a pull to refresh, its alert
  checks say "skipped: auto refresh off" and raise no alert, Fleet schedules skip it without failing,
  and a terminal whose connection drops waits for Reconnect. A host you know is switched off no
  longer fills its card with errors. Every host card, and the host bar on Monitor, Term, Files and
  Containers, has a quiet sync mark: plain when the host is checked, crossed out when it is not, and
  the card then says "Auto refresh off" with when the host was last seen or checked. Connecting,
  refreshing that host, picking it by name in Fleet and a Tasker or MCP call that names it still
  work. It comes back with a backup.
- An alert that is open when a host's auto refresh is turned off pauses: it stays in the Alerts list
  under **Paused incidents**, marked "Paused: auto refresh off", sends no notification, and is not
  counted by the alerts bell, the Active tab or an AI assistant's host status. Turned back on, the
  host's next check opens it again, with one notification, or resolves it. Its history says when it
  was paused and resumed. A check already under way when auto refresh is turned off
  raises nothing when it ends.

## Fixes

### Editor buttons (item 8)

- **Cause.** The host editor put Save only on its last tab and Test only on Credentials; the other
  tabs had Back and Next. Its checks ran only in Next, and the SSH port only when leaving
  Credentials, so jumping to Advanced and saving kept 70000 (and a number too long to read was saved
  as 22). The tunnel editors had their Test inside the part that scrolls. A tap outside or Back
  dropped every unsaved change at once.
- **Fix.** One shared `EditorActionBar` (Cancel, Test, Save; Next for a new host) and `EditorDialog`
  (the bar outside the scrolling part, and a discard question on a tap outside or Back when
  something changed) are used by the host editor and all four tunnel editors. `hostDraftProblems`
  is the one check behind Save, Next and the tabs: Save opens the first problem's tab, a tab left
  with a problem is marked, and ports are parsed strictly once it passes. Test runs from every tab
  with the draft as it stands, and refuses only without an address or with a port out of range.
  Nebula and Cloudflare Access have Test in the bar; WireGuard and Tailscale have no test before a
  tunnel is saved, so their bar has Cancel and Save. Whether anything changed is read when Back is
  pressed, so a keystroke made just before it is not lost.
- **Evidence.** `HostEditorActionsRobolectricTest`: saving from Advanced with port 70000 opens
  Connection with "SSH port: Must be 1-65535" and saves nothing; Cancel and one Test on each tab,
  each testing the typed address and port; Back closes an untouched editor, asks for a changed one,
  keeps it on Cancel and closes it on Discard. The tunnel tests that tapped Test or Back now use the
  bar.
- **Negative control.** On today's editor (with only the tunnel list collected outside the dialog,
  which the test needs), all three failed: Save went on to "Save without testing?" with port
  70000, the Connection tab had no Test, and Back closed a changed editor without asking.
- **Follow-up: tab names.** On the phone, a marked tab showed "Connectio" over "n": the marker sat
  beside the name and took the width the name needs in a third of the dialog. The tabs are now one
  shared `EditorTabRow`, and the marker is raised just past the end of the name, taking none of its
  width. `aMarkedTabKeepsItsLabelOnOneLine` draws the row at the width it has on a 411 dp phone with
  every tab marked, and checks each name is one line and the marker covers none of its letters. It
  failed on the old layout ("the Connection tab's label takes 2 lines") and on a corner badge tried
  first ("the Connection tab's marker spans 67.0..79.0: letters end at 77.5"). Drawing the whole
  editor at a phone's size in Robolectric never settled its layout (the test ran out of memory
  after six minutes); the phone draws it once and stops, 28 frames in 5 seconds with two tabs
  marked, the same as the cursor blinking alone.

### History chart (item 7)

- **Cause.** `MetricLineChart` spaced points by index, so a day with no data took no room and the
  hours either side were joined. Hours were cut in UTC (`timestamp / HOUR`), so in a zone off UTC by
  half an hour every point was at ":30" and a clock hour's samples were split. The range was fixed
  at 7 days whatever Settings keeps. History loaded once when Monitor opened. The heading counted
  hourly points as "samples" while the footer counted stored rows as "data points". RAM was drawn
  amber and temperature red. History was only in Monitor, which lists online hosts.
- **Fix.** `chartLayout` places points by time in the range, breaks the line where two points are
  more than one and a half hours apart, shades those spans (and the time before the first point and
  after the last), and draws a lone point as a dot. Hours are the phone's clock hours. One shared
  `MetricHistoryCard` has a 1/7/30-day picker capped at the retention setting (longer ranges off,
  with the reason; the kept length added when it is none of them), reloads when a sample is stored
  (at most once a minute), counts hours and samples by name, and draws every series in the host's
  colour. Monitor uses it, and the Servers card's menu opens it in a dialog for any host.
- **Evidence.** `MonitorHistoryTest` (clock hours in India, points by time with breaks, leading and
  trailing gaps, an empty range, the ranges per retention), `MetricHistoryCardRobolectricTest` (an
  open card shows a sample stored after it opened, for an offline host).
- **Negative control.** With today's behaviour behind the new functions, `MonitorHistoryTest`
  failed four ways: 10:00 and 10:40 in India in two hours at 09:30 and 10:30, points at even
  steps, no leading gap, and only a 7-day range. A card that loads once failed the reload test
  (still 2 samples after the third was stored).

### Fleet swiping (item 5)

- **Cause.** The swipe code kept its own Fleet tab count, 2, while the bar shows 3 tabs, so a swipe
  from Broadcast left Fleet and Schedules was never reached by swiping. A swipe back into any
  screen landed on its first subtab rather than the one next to where it came from.
- **Fix.** Fleet's tabs are one list (`FleetTab`) that both the tab bar and the swipe count read;
  the model's own jumps to Broadcast or Schedules name the tab. A swipe back lands on the target's
  last subtab. `E2eAppSurfaceStressTest` renders the real tab list, walks Fleet's tabs into Monitor
  and back, lands back on Monitor's last tab from Term, and now also renders both High Contrast
  themes.
- **Evidence.** `TerminalNavigationRobolectricTest.swipesWalkEveryFleetTabAndASwipeBackLandsOnTheLastSubtab`
  (Fleet forward through all three, back from Monitor to Schedules, back from Containers to Files'
  last tab, forward from Servers to Fleet's first).
- **Negative control.** On the code before the fix, the test failed at its first swipe: Broadcast
  went to Monitor, then Term.

### Theme colours and behaviour (item 3)

- **Cause.** Screens painted status colours straight from one neon palette, about 650 places
  (`OmniColors.green/red/amber/cyan`, `Color.Red`, raw hex), the same in all five themes: green
  text on Light's cards was 1.47:1, white on NEW SESSION's cyan 1.54:1, Light's primary 3.74:1 on
  white. Gauge tracks were the dark theme's border on every theme (12.23:1 on Light's cards, a navy
  band), gridlines 1.31:1 on Dark's cards, muted text 1.65:1. High Contrast set no
  `surfaceContainer*` roles, so cards took Material's lavender defaults. `enableEdgeToEdge()`
  followed the phone's night mode, not the app's theme. Each navigation item had its own colour
  (Tools red, Fleet green, Monitor amber). Status dots took the host's colour when online, and #137
  brought host colours back next to status hues.
- **Fix.** `OmniTheme.status` gives each theme its own `ok`, `warn`, `error`, `info`, `accent`,
  `caution`, `muted`, `track` and `grid`; Dark and AMOLED keep today's hues (red and purple lifted
  slightly, same hue, for 4.5:1 on raised cards), Light and High Contrast Light take deeper ones,
  High Contrast Dark brighter ones. Every screen reads them from the theme; panes that are black in
  every theme (logs, the lock screen, terminal-look output) use one fixed palette. Buttons filled
  with a status colour share `statusButtonColors`, which picks black or white text from the fill.
  The schemes set every surface role (Dark's background is `bg1`, a very dark grey, with stepped
  containers; AMOLED stays black; High Contrast containers are neutral greys) and error roles; the
  Light primary is `#006F7C` (5.89:1 both ways). The system bars follow the app's theme. Navigation
  uses the scheme's `primary`. `StatusDot` takes a state (online, offline, warning, unknown) and no
  colour; rows without a card stripe use one shared `HostStatusMark` (identity bar, then status
  dot). The terminal palettes moved into the theme as one function: Solarized Dark's ANSI table
  for text and cell backgrounds, and a High Contrast Dark text table.
- **Host colours.** New palette, each colour 30 degrees or more of hue from every status colour in
  every theme and 4.78:1 or more on every surface. A saved host keeps a stable colour:

  | Saved colour | Now |
  | --- | --- |
  | Blue (#137, and Nov 1) | Blue |
  | Copper (#137) | Magenta |
  | Teal (#137) | Indigo |
  | Rose (#137) | Pink |
  | Gold (#137) | Violet |
  | Plum (#137) | Purple |
  | Olive (#137) | Lilac |
  | Ocean (#137) | Slate |
  | Indigo, Violet, Purple, Magenta, Pink (Nov 1) | unchanged |
  | Cyan, Green, Amber, Orange, Red (before Nov 1) | Blue, Indigo, Violet, Magenta, Pink |
  | Automatic | by id, in the same place: the colour its #137 default maps to above |

  A second, greyer slate (the report's suggestion) sat on High Contrast's grey for "unknown", so the
  eighth colour is Lilac.
- **Evidence.** `ThemeContrastTest` (every theme, token and surface role: text 4.5:1, muted 3:1,
  text on a filled status colour and on `primary` 4.5:1, gridlines 3:1 on every surface, tracks
  light with every bar fill 3:1 on its track, High Contrast cards neutral, Dark grey with steps, AMOLED black). `StatusColorGuardTest` (no direct
  status colour outside the theme, no status dot given a colour, no status-filled button with
  default text). `SystemBarsFollowAppThemeRobolectricTest` (dark app on a light phone, light app on
  a dark phone, and following the phone). `HostColorsTest` (hue gap, perceptual distance from
  every theme's status colours, contrast on every surface, the mapping above, and Automatic).
  `TerminalPaletteTest` (Solarized's table for text and backgrounds, High Contrast Dark 4.5:1 or
  more for ANSI 1 to 15, Dark and AMOLED unchanged).
- **Negative control.** With the token layer in place but every theme given today's neon values,
  `ThemeContrastTest` failed on all six checks (Light green 1.67:1, info 1.54:1, onPrimary 3.74:1,
  a tinted High Contrast card, Dark gridlines 1.31:1, Light track 12.23:1, a pure-black Dark
  background), the guard found 646 direct uses and 9 status dots given a colour, and the bar test
  failed both directions. On #137's palette `HostColorsTest` failed the hue gap (Light Blue 26.7
  degrees from cyan) and the mapping. With the palettes moved but unchanged, `TerminalPaletteTest`
  failed (no Solarized table; High Contrast Dark ANSI 1 at 3.60:1, 5 at 4.48:1, 8 at 2.48:1). The
  button guard found the 6 status-filled buttons before they moved.
- **Follow-up: gridlines at 3:1.** The first pass only made gridlines visible (1.5:1 on a card):
  Light's were 1.48:1 to 1.89:1 across its surfaces, Dark's 1.70:1 to 2.31:1. They are now a
  low-chroma grey, `#637187` for Dark and AMOLED and `#78808C` for Light, 3.12:1 or more on every
  surface (High Contrast's already were). A track stays light on purpose: on Light's cards any
  band at 3:1 is the dark band that made empty bars look full (3.6), so a track is 1.2:1 to 1.7:1
  on a card and every bar fill is 3:1 or more on its track. `ThemeContrastTest` now checks
  gridlines on every surface; on the old values it failed for Light, Dark and AMOLED (lowest
  1.48:1). The seeded chart redrawn in Dark and Light still matches the stored rows.
- **Follow-up: the bar test failed in the gate because of another test.** The quick gate failed
  `SystemBarsFollowAppThemeRobolectricTest` three times, while the class passed every time on its
  own. The first explanation (slow frames under load; the wait went from 5 s to 20 s) was wrong:
  in the gate the bars never moved, and the cases failed after the full 20 s.
  - **Cause.** Compose does its main-thread work on one dispatcher, shared by every test class in
    a Robolectric sandbox. It hands that work to the main looper as one message, and posts no
    other until that message has run. `PathTextFieldRobolectricTest`'s Compose rule queued the
    message in its own teardown, closing a focused text field, after the test's last idle.
    Robolectric empties the main looper between tests, so the dispatcher stayed stuck for the
    rest of the sandbox. A screen opened later drew once and never updated, so the bars kept the
    phone's theme from the first frame. It failed in every full run with the gate's settings (4
    of 4) and in about half the runs of the two classes together.
  - **Fix (tests only).** One project `createComposeRule()` runs what the rule's teardown queued,
    and all 24 tests that used Compose's rule directly now use it. A new test checks that none goes
    back to Compose's rule. The screen harness checks the dispatcher before it opens a screen, so
    a stuck dispatcher is named at once instead of after a 20 s wait. Each bar case still waits
    for the bars rather than reading them at one moment.
  - **Negative control.** The new `ComposeRuleTeardownRobolectricTest`, run on Compose's own rule,
    failed 4 of 4 ("work was due on the main looper after the rule's teardown"), and its guard
    listed the 24 files. With the fix, the path-field class followed by the bar class passed 4 of
    4 (it failed 1 of 2 before), and the full unit suite with the gate's settings passed: 1461
    tests, 0 failed.
  - **Still true.** A test that switches to Light while the app is open covers the path a late
    setting takes; with the bars set once from the first frame it failed ("status bar icons dark
    after switching to Light expected:<true> but was:<false>"). On the phone, switching theme in
    Settings moved the bars every time (see the device checks).

### The tmux choice on every host, remembered per host (item 1)

- **Cause.** With no open terminal, Term showed one picker of every host's sessions as soon as any
  host had a background or saved session, so every other host lost its connect card and with it
  the only "Attach in control mode" checkbox; the picker's New session, and the Open menu's, never
  offered it. The checkbox was a one-off value for the whole app, and a resumed session took
  Settings' default instead of the mode it was started in.
- **Fix.** Term shows the selected host's own sessions, or its connect card when it has none;
  other hosts' sessions stay in the Open menu. One shared control-mode choice sits on the connect
  card, under the session list's New session and under the Open menu's New session, for a
  persistent host. Each host remembers its choice; a host never chosen for follows Settings. Each
  saved tmux session records the mode it was started in and resumes in it (one saved before
  follows its host). Database version 31 adds both as empty (NULL) columns; backups carry both,
  and an older backup restores with none.
- **Evidence.** `TermHostViewRobolectricTest` (Term screen, 2), `TmuxSessionModeRobolectricTest`
  (connect, leave, resume through the ViewModel, 2), `AttachInControlModeRobolectricTest` (per
  host, default changes, restart), `HistoryBackupRobolectricTest` (backup round trip of both
  fields), `AppDatabaseMigrationTest` (30 to 31, and the full chain from 8). Shared test fixtures
  replace 16 copies of an idle shell and 7 of a test lifecycle.
- **Negative control.** On the code before the fix, both Term screen tests failed: no checkbox on
  host B while host A had a saved session, and none on the session list. With the new columns in
  place but resume still taking Settings' default, both resume tests failed (a control-mode
  session came back plain). Dropping the database write fails the restart check; dropping either
  backup field fails the round trip.

### Host key check on resume (security fix)

- **Cause.** Resuming a saved tmux session never cleared a key rejection, as a new connection
  does, so a key turned down earlier (by you, or answered "no" from a background check) failed the
  resume with "Host key verification failed" and no prompt, and Retry did the same. After a changed
  key, "Remove & reconnect" opened a new session on the selected host, which could be another one.
- **Fix.** Resume clears the rejection for its host before connecting, so the first-key prompt,
  with the key's fingerprint, appears as for a new connection; nothing is accepted without it.
  "Remove & reconnect" forgets that host's key and retries what failed on that host: the resume of
  its saved session, or a new session there.
- **Evidence.** `ResumeHostKeyRobolectricTest` runs the real trust store: a key turned down by a
  background check is asked about again on resume (same fingerprint) and the session resumes once
  trusted; a changed key on resume, with another host selected, is replaced through the prompt for
  the new key and the same session on the same host resumes.
- **Negative control.** On the code before the fix, the first test saw no prompt ("Host key
  verification failed. The saved tmux recovery entry was kept.") and the second saw the prompt for
  the selected host instead of the session's.

### One Retry for a failed connection (item 10b)

- **Cause.** A failed connect showed the error twice on a host's connect card: in the row above
  the screen, with Retry and Dismiss, and in the card, with a second Retry.
- **Fix.** The Term screen decides once what it shows below its header. With the connect card the
  row above is left out; the card's error box gains Dismiss. The row stays for the other views.
- **Evidence.** `TermHostViewRobolectricTest`: one Retry, Dismiss clears the error; the row is kept
  on a session list.
- **Negative control.** On the code before the fix the error showed twice (two nodes). Hiding the
  row everywhere fails the session list test.

### App Lock after you close the app (item 9)

- **Cause.** The unlocked window only knew "OmniTerm stopped being visible". Closing the app with
  Back twice, or swiping it out of Recents while the keep-alive service kept the process, stopped
  the screen like an app switch, so the next open inside the window started unlocked. A new process
  after a swipe on Android 15 read the swipe (USER_REQUESTED, not a force stop) as Android closing
  the app, and took the window over too.
- **Fix.** A screen finishing for good (and not being rebuilt) is a user exit: its stop and its
  destroy close the window, and so does the Back-twice exit before it finishes and the keep-alive
  service when the task is swiped away. After a user exit, the next screen, a new process, or the
  same screen coming back asks for App Lock; a screen stopping afterwards opens no new window, and
  unlocking clears it. A user-requested end now locks on every Android version; only the system
  closing the app (a `kill -9`, low memory, the freezer) keeps the window across processes. The
  Settings explanation under App Lock says so.
- **Evidence.** `AppLockUserExitRobolectricTest` drives the real `MainActivity` on Android 7, 10 and
  15 (15 cases): Back exit, a swipe with the service running, an app switch, Android dropping a
  stopped screen, a rotation, and a new process after a swipe or a `kill -9` (exit reasons from
  Android 11). `AppLockGraceTest` adds the window's side and every Android version's reading of a
  user-requested end. Device: see the device table below.
- **Negative control.** On the code before the fix, the Back exit and the swipe failed on all
  three versions (the window stayed on disk), and a user-requested end on Android 15 read as the
  system closing the app. Two mutations of the fix fail the tests that guard them: counting a
  rotation as leaving locks the rebuilt screen under "Immediately", and letting a stop after the
  exit open a window writes one to disk.

### "Keep sessions active in background?" asked once (2026-11-22)

- **Cause.** Whether the question had been answered lived only in the screen's saved state, so a
  new screen (Back and reopen, a new task) asked again, and Grant Permissions recorded nothing at
  all: the dialog stayed up behind Android's permission screen, and was still there after it while a
  permission was missing.
- **Fix.** The answer is a setting, `background_keep_alive_prompt` ("grant" or "not_now"), beside
  the keep-alive switch's `background_keep_alive`; there is no second switch. The dialog shows only
  while it is unset. The permission request moved out of the dialog into the main screen, so
  Android's answer still arrives after the dialog closes, and the same request backs a new Grant
  Permissions row in Settings under the existing keep-alive switch (shown while keep-alive is on
  and a permission is missing). The setting is in backups like the others. The two Play-recording
  device tests forget the answer before they record the question.
- **Evidence.** `KeepAlivePromptRobolectricTest` drives the real `MainActivity`: Not now, then a
  rotation and a new screen; Grant Permissions, then a new screen; neither asks again.
  `HistoryBackupRobolectricTest` restores the answer from a backup.
- **Negative control.** On the code before the fix both screen tests failed: Not now was asked
  again on the new screen, and Grant Permissions left the dialog up. Not saving the answer fails
  both again; leaving it out of backups fails the restore ("expected not_now but was null").

### Leaving with a kept tmux session (item 10a)

- **Cause.** None found: the investigation measured 0.58-0.66 s on a 14.4 kbit/s link, and leaving
  only writes the recovery to the local database. The 10 s seen was the device test's own bound.
- **Fix.** `E2eTerminalStressTest` now allows 3 s for the leave, so a real stall fails it. No
  progress UI was added.

### Two screen tests that depended on timing (found by the quick gate)

- **Cause.** The gate repeats changed test classes on one processor. `TermHostViewRobolectricTest`
  drew Term before the model's first host checks had brought both hosts back online; Term shows,
  and selects, an online host in place of a selected one that is not, so it sometimes showed the
  other host (3 of 8 runs alone). `FleetOutputsCollapsedRobolectricTest`, touched here only by the
  shared fixtures, could read an earlier class's `broadcast_in_tmux=true` after turning it off, and
  a run in tmux never shows "complete" in it (1 of 5 gate repeats).
- **Fix.** The Term test starts once both hosts are checked and online, as the SFTP host test does;
  the Fleet test saves `broadcast_in_tmux=false` before its model reads settings.
- **Evidence.** The Term test passed 10 of 10 runs on one processor. With tmux on, the Fleet test
  fails exactly as in the gate (no "complete" within 10 s).

### Term: errors per host, the tmux choice in split panes, one control-mode control (from Unit A)

- **Cause.** A failed connect was one message for the whole Term screen, so host B's connect card
  showed host A's failure and its Retry. A split pane's New session called the same connect as the
  connect card but never offered its control-mode choice. The choice's label was plain text beside
  the checkbox: a tap on it did nothing, and a screen reader read two things.
- **Fix.** Failed connects are kept per host; Term shows the selected host's own, or one that
  belongs to no saved host (Quick connect, Telnet, serial, a deleted host). Retry and Dismiss act on
  the one shown, and a host's error goes when the host is deleted. The pane picker shows the shared
  choice under each tmux host. The choice is one toggleable row with the checkbox role.
- **Evidence.** `TermHostViewRobolectricTest` (3 new: error stays with its host, the label toggles,
  the split pane offers the choice per tmux host; the 4 earlier tests keep passing).
- **Negative control.** On the code before the fix: A's session list showed B's failure; no
  toggleable node carried the label; the pane menu had 0 choices (2 expected).
- **Found on the emulator: an offline host's error on another host's view.** Term picks the host
  to show from the online hosts, so a connect to an offline host (past "connect anyway") failed
  with its message on the first online host's session list, and that host's name. **Fix:** the
  selected host is shown when it has its own failed connect, offline or not
  (`AppViewModel.hasOwnConnectError`). **Evidence:**
  `TermHostViewRobolectricTest.anOfflineHostsFailedConnectShowsOnItsOwnCard` (the fixture host can
  now be unreachable), and `E2eTermHostErrorsTest` on the device. **Negative control:** without the
  fix the unit test showed A's session instead of B's card, and the device suite failed at "C's own
  card" with C's "Connection refused" under A's name.

### Which way a connection went, and a tunnel that is down (item 4)

- **Cause.** Nothing recorded the way a connection went: a host's route was decided inside each
  connection (`HostRoute` at connect time) and thrown away, so no screen could say a host was
  reached through its tunnel. A tunnel that could not start (not signed in, not connected yet,
  waiting for approval, a bad key) failed the background check with a message the failure
  classifier did not know, read as "the host answered", so the host stayed "Online".
- **Fix.** One record of live routes (`LiveRoutes`), written where each connection is made: the
  app's shared commands session (checks, Monitor, Files, Containers, Fleet), each terminal, each
  port forward and each Proxmox server. Only connections through a tunnel are kept, and one counts
  only while its tunnel is running, so the home Wi-Fi rule (direct) and a stopped tunnel both clear
  it. One shared `TunnelRouteBadge` reads it on every screen that shows a connected host; a
  terminal's badge follows its own connection. The badge uses the theme's accent as an outline,
  not a status colour; a tint behind its name fell below 4.5:1 on Light's darkest cards. The
  classifier knows the tunnel's reasons (`TunnelDown`), which mark the host offline; the host list,
  the host bar and Monitor say "Offline (tunnel down)", and the host's card shows the reason. A WireGuard peer
  that never answers still reads as a plain timeout: WireGuard cannot tell it from a host that is
  off.
- **Evidence.** `TunnelDownClassificationTest` (2), `TunnelRouteTest` (5: running, direct, stopped
  or signing in, a terminal's own route ending with it, a deleted host), `TunnelRouteBadgeRobolectricTest`
  (2), `ThemeContrastTest` (badge 4.5:1 on every surface of all five themes, not a status colour).
- **Negative control.** On the code before the fix all five tunnel reasons classified as a host
  that answered. With the running-tunnel filter removed, the stopped and signing-in cases kept
  their badge; with a terminal not recording its route, its badge never showed. The first badge
  (tinted) failed the contrast check on Light's surfaceVariant (4.24), surfaceContainerHigh (4.24)
  and surfaceContainerHighest (4.03).
- **Found by the quick gate: the Proxmox guard lost sight of a read.** To record the way a Proxmox
  server's overview went, the badge change kept the client in a variable, so
  `ProxmoxActionsStayOnScreenTest`, which lists what the model does with the client, no longer saw
  the overview read; a guest action could have gone the same way unseen. **Fix:** the model uses
  each client where it makes it, given the route already decided, and the guard now also fails
  when a client is made and kept. **Negative control:** a kept client for the overview failed the
  guard ("missing: overview"); a kept client next to the existing reads failed the new check
  ("expected 4 but was 5").

### Ping counts, and pings that stop (item 2)

- **Cause.** Each ping ran Android's `ping` its own way: the Ping tab with a count kept only while
  the tab was open, a host's Ping with a fixed 4, the ping check with a fixed 1, and traceroute,
  Wake-on-LAN and Host Scan with their own calls. A ping until stopped (0) ran on after its screen
  went, and in the background. Nothing checked whether the address was a host reached only
  through its tunnel, so the Ping tab and a host's Ping went to it directly.
- **Fix.** Every ping goes through one engine-neutral `PingEngine` (echo requests as a stream of
  replies and losses, and a quick reachability probe). Today's engine, `SystemPingEngine`, is the
  only file that runs `ping` or reads its output; the Go core's engine will replace that file alone
  (`phonePingEngine()` there is what everything else asks for). `PingRun` runs one screen's ping:
  its count (0 until stopped), its tally and how it ended; the Ping tab and the host pop-up have one
  each. `StopPingWhenLeft` stops it when its screen goes or the app goes to the background
  (rotation is neither), and a network change stops it too. The shared `PingCountField` and
  `PingProgressLine` are the count and the status on both. A ping check takes `pingCount` (1 to 10,
  default 1, database version 32, kept in backups); 0 or more than 10 is refused with the reason.
  A host's own Ping and Traceroute are refused while that host goes through its tunnel now, with
  the tunnel's name; on the home Wi-Fi it is pinged. The Ping tab refuses an address when every
  saved host at it goes through a tunnel now: one saved without a tunnel (a machine saved both
  ways, as the README suggests) is reached directly by the user's own choice.
- **Loss threshold.** Not added: an alert rule has one threshold, and for a ping check it is the
  reply time. A check alerts on the average of the replies, or when none replied, and its line
  shows the loss.
- **Evidence.** `PingEngineTest` (5: every request ends as a reply or a loss, a ping until stopped
  ends its process when stopped, a check sends its count and shows the loss, a check refuses 0 and
  11, a hung check ends near its limit), `PingRunRobolectricTest` (6: a count ends, 0 runs until
  Stop, a network change stops it, a refusal pings nothing, an option is never pinged, leaving the
  screen or the app stops it), `PingSurfacesRobolectricTest` (2: a tunnel host is not pinged or
  traced except on the home Wi-Fi, and the Ping tab pings it when it is also saved direct while its
  own Ping still refuses; each surface remembers its count across a restart),
  `EngineAdaptersStayThinTest.pingStaysInItsAdapter`, `TunnelRoutingTest` (the check names the
  tunnel and pings nothing), `PhoneChecksTest` and `NetworkToolsTest` moved onto the engine, and
  `AppDatabaseMigrationTest.migrationToThirtyTwoGivesPingChecksOnePing` (device).
- **Found on the emulator: a ping check refused a valid count.** Typing 3 into the rule editor's
  count read "Pick 1 to 10 pings": the editor turned "no problem" (null) into "required", so every
  count typed was refused.
  **Fix:** one `EndpointChecks.pingCountProblem(Int?)` decides, with nothing typed as no count, and
  the rule editor's `alertPingCountError` asks it. **Evidence:**
  `InputValidationTest` (1, 3, " 3 " and 10 accepted; 0 says why; empty, 11 and 99 refused; other
  checks take no count). **Negative control:** on the code before the fix, the first valid count,
  1, was refused with "Pick 1 to 10 pings.".
- **Negative control.** The new tests need the new engine, so each behaviour was undone in place
  and its test failed for that reason: without the closing count's losses the last request was
  missing; without `-O` the arguments lacked it; without stopping the process the stop waited for
  it; a check given its count of 3 sent 1; a check of 0 pinged (0.5 ms reading); without the network
  watch, the refusal, the leave and background stops, or saving the count, those tests failed or
  timed out; with the old tunnel reason the check did not name the tunnel; a refusal that always
  allowed pinged the tunnel host; skipping a direct twin instead of allowing it refused the Ping
  tab (and every host without a tunnel); deciding a host's Ping by address let it ping; a second place making `SystemPingEngine` failed the guard.

### Dependency updates (the automated PRs #155 to #159)

The open automated PRs are taken here, regenerated with the repository's own tools, plus what
`scripts/check-dependency-updates.py` found beyond them. The Compose BOM needed the app to compile
against Android 17's first minor release (API 37.1), so that moved too; the app still targets 37.
Nothing changes on screen, except that taps now make the phone's touch sound when that sound is on
in the phone's settings, as in other Android apps (Compose 1.13).

| From | Change | Taken |
| --- | --- | --- |
| #155 | Gradle wrapper 9.9.1 to 9.9.2, by the wrapper task with Gradle's published SHA-256 (`971fcd71...`, the same on gradle.org's checksum page and `services.gradle.org`); the wrapper jar and scripts did not change | yes |
| #155 | AGP 9.5.1 to 9.5.2, Robolectric 4.18 to 4.18.1, CameraX 1.6.2 to 1.7.0 (catalog entries only: no module uses CameraX, so nothing resolves or ships) | yes |
| #155 | Compose BOM 2026.09.00 to 2026.11.01 (Compose 1.13.0, Material 3 1.5.0), with compileSdk 37.1 | yes, in a second commit |
| #156, #157 | androidx.biometric 1.4.0-beta01 to 1.4.0-rc01; #157's checksums were regenerated here, not copied, and came out identical | yes |
| #158 | actions/dependency-review-action v5.0.1 (`bbc44d14`), ossf/scorecard-action v2.6.0 (`23f22cd4`, in the Actions allowlist since Nov 23) | yes |
| #159 | golang.org/x/net 0.62.0 to 0.63.0 in `tunnel/` | yes |
| update check | androidx.lifecycle 2.11.0 to 2.11.1 (3 entries) | yes |
| update check | github/codeql-action v4.39.3 to v4.39.4 (`1bd86f2f`, 5 pins), which runs CodeQL 2.27.5; `scripts/local-codeql.sh` moves to 2.27.5 with both bundle digests from the release | yes |
| update check | github.com/DefinedNet/dnsconfig to `v0.0.0-20261119194303-d9705e440e9c` in `tunnel/` (MIT; upstream changed its CI, tests and x/net only) | yes |
| hold lifted | Kotlin (and the Compose compiler plugin) 2.4.0 to 2.4.21 | yes |
| final check (2026-11-29) | AGP 9.5.2 to 9.5.3 | yes |
| final check | Gradle wrapper 9.9.2 to 9.9.3, by the wrapper task with Gradle's published SHA-256 (`4f2135b7...`, the same on gradle.org's checksum page and `services.gradle.org`); the wrapper jar and scripts did not change | yes |
| final check | github/codeql-action v4.39.4 to v4.39.5 (`915412ff`, 5 pins), which runs CodeQL 2.27.6; `scripts/local-codeql.sh` moves to 2.27.6 with both bundle digests from the release | yes |
| final check | tailscale.com v1.104.7 to v1.106.1 in `tunnel/`, with its wireguard-go fork, gvisor, klauspost/compress 1.20.2 and x/mod 0.43.0 (same Go 1.27.4; gomobile's x/mobile unchanged) | no: held at 1.104.7 by the release unit's device sweep (below) |
| release unit (2026-11-30) | github.com/klauspost/compress v1.20.1 to v1.20.2 in `tunnel/` (indirect, through Tailscale's control client): GO-2026-6865, a panic on two-block frames, which govulncheck found reachable from the tunnel library with Tailscale 1.104.7; the released app has 1.20.1 | yes |
| release unit's fourth gate (2026-11-30) | Roborazzi 1.79.0 to 1.80.0, the screenshot-test library and its Gradle plugin (tests only: nothing in the app changes), released at 09:21 UTC while that gate ran | yes |

- **Compose BOM and compileSdk 37.1.** BOM 2026.11.01 brings Compose 1.13.0 and Material 3 1.5.0,
  which require compileSdk 37.1: `checkAarMetadata` failed six Compose artifacts against
  `android-37.0`, here and in #155's own metadata regeneration on GitHub. The first commit held the
  BOM; the second takes it. `platforms;android-37.1` is a final SDK release (the stable channel, no
  codename, extension level 23), and AGP 9.5 supports up to API level 37 with a minor-level setting,
  so `app` and `benchmark` compile against it with `compileSdk { version = release(37) {
  minorApiLevel = 1 } }`. `targetSdk` stays 37 and `minSdk` 24. `setup-android-gradle` installs
  `platforms;android-37.1` instead of 37.0, and the gate machine's SDK has it. The hold in
  `.github/dependabot.yml` is gone. Compose 1.13 deprecates the value-based text fields with
  `VisualTransformation`, the stateless `Slider`, `ListItem`'s old form and
  `rememberPlainTooltipPositionProvider`: 32 warnings in 10 UI files, none an error, to migrate in a
  change of their own.
- **Two holds lifted.** The Compose-plugin hold kept Kotlin below 2.4.10 because CodeQL 2.26.1's
  extractor rejected it. CodeQL 2.27.5, which codeql-action v4.39.4 runs, supports Kotlin 1.8.0 to
  2.4.2x, and its extractor traced the app's Kotlin compile under 2.4.21 with no error (113,888
  lines extracted). The Scorecard 2.4.4 hold waited for a release that starts cleanly: v2.5.0 has
  run green on main since October, and v2.6.0's commit runs green in ossf/scorecard's own workflow;
  the stale "held at v2.4.3" note in `scorecard.yml` now says why a new pin needs the allowlist.
- **Release notes read.** biometric 1.4.0-rc01 fixes R8 removing `FingerprintManager` callbacks on
  Android 8.1 and older when an app compiles against SDK 37 (ours does) and a stale result
  launcher; App Lock uses `BiometricPrompt` directly, so only the first applies. Robolectric 4.18.1
  fixes looper time queries and thread races. CameraX 1.7.0 changes nothing here (unused). Compose
  1.13 and Material 3 1.5: the deprecations above, the click sound, text fields that wait for window
  focus before showing the keyboard, and bottom sheet anchors (the app has no `ModalBottomSheet`).
- **Evidence.** `refresh-verification-metadata.sh --write`, then `--verify` with forced fresh
  resolution (metadata unchanged by it): 109 components and 242 artifacts added, each with SHA-256
  and SHA-512, none removed, trust rules unchanged; AGP 9.5.2 and its tools, Kotlin 2.4.21,
  lifecycle 2.11.1, biometric rc01 and Robolectric 4.18.1 only. `check-dependency-updates.py`:
  none left. `check-dependency-advisories.py`: none (206 Maven, 78 Go, 13 Actions).
  `check-actions-allowlist.py` (with the maintainer's token): every pin allowed. Go: `build-tunnel.sh`,
  `test-tunnel.sh` and `check-licenses.py` pass (78 modules; x/net BSD-3-Clause and dnsconfig MIT,
  as GitHub reads them). 109 unit tests over App Lock, the lifecycle-driven screens, Term, editors,
  swiping and the Compose rule passed. On the API 35 emulator see the table below.
- **Evidence for the BOM commit.** `--write` then `--verify` again (metadata unchanged by it): 93
  components and 236 artifacts added, each with SHA-256 and SHA-512, none removed, trust rules
  unchanged; all AndroidX: Compose 1.13.0, Material 3 1.5.0, the BOM, and the newer collection
  1.6.0, emoji2 1.7.0, graphics 1.0.1/1.1.0, navigationevent 1.1.0/1.1.1 and savedstate 1.5.0 they
  bring. The BOM's POM and the Material 3 and UI AARs match Google Maven's files. Advisories: none
  (210 Maven, 78 Go, 13 Actions); updates: none left. The app, its instrumentation APK and the
  benchmark build against 37.1. The full unit tests run in the quick gate.

- **Evidence for the final check's updates (2026-11-29).** All four were released after unit
  D's check. `--write` then `--verify` (metadata unchanged by it): 43 components and 88 artifacts
  added, all AGP 9.5.3 and its tools, each with SHA-256 and SHA-512, none removed, trust rules
  unchanged. `test-tunnel.sh` and `check-licenses.py` pass with Tailscale 1.106.1 (78 modules, all
  allowed); its changelog had no 1.106 entry yet when checked, so its device suite
  (`E2eTailscaleTunnelTest`) is what proves it. Updates: none left. Advisories: none (210 Maven,
  78 Go, 13 Actions). Only GitHub-owned Actions moved, so the Actions allowlist is unchanged.

- **Tailscale 1.106.1 held (release unit, 2026-11-30).** Its device suite did not pass:
  `E2eTailscaleTunnelTest` failed 4 of 4 on the 1.106.1 build ("SSH Error: timeout: socket is not
  established"). Control had the phone (the node connected, with its endpoints, disco key and home
  relay in the router's map), but the router got nothing from it (`rx=0 tx=0`, no handshake,
  polled every 3 s through each run). The same app built against main's module set (tailscale.com
  1.104.7, by `-Pomniterm.tunnelAar` with an `android/amd64` library from `build-tunnel.sh`, its
  `libgojni.so` reading v1.104.7) passed 2 of 2, with traffic both ways. The update changed only
  `tunnel/go.mod` and `go.sum`, so both are back at their state before it: tailscale.com 1.104.7
  with the wireguard-go fork, gVisor, klauspost/compress 1.20.1 and x/mod 0.42.0 it was proved
  with, keeping #161's other update (golang.org/x/net 0.63.0) and DefinedNet/dnsconfig, which need
  nothing newer. `.github/dependabot.yml` holds tailscale.com `>= 1.106.0, < 1.107.0`, so 1.107 and
  later are still proposed. Why 1.106 sends nothing to a subnet router here is in the backlog.
- **GO-2026-6865 (release unit, 2026-11-30).** Before the hold, govulncheck 1.10.0 (source mode,
  `GOOS=android GOARCH=arm64`, the library's build tags, `./omnitunnel`) found one reachable entry in
  the 1.104.7 set: GO-2026-6865, a panic on two-block frames in github.com/klauspost/compress 1.20.1,
  fixed in 1.20.2. The released app has 1.20.1; 1.106.1 brought 1.20.2. `check-dependency-advisories.py`
  reported none at moderate or above: GitHub rates the advisory (GHSA-fpmh-frq8-7rj8) high but files
  it under the package `github.com/klauspost/compress/zstd`, and the script asked about module names
  only (it asks about packages too since the vulnerability scans merged here). No Tailscale security
  bulletin was fixed in 1.106.0 or 1.106.1, and none affects 1.104.7. So, with the maintainer's approval,
  only klauspost/compress moves, to 1.20.2 (its `go.sum` hashes the same as the 1.106.1 set's;
  `go mod tidy -diff` clean). govulncheck on the final set: 0 reachable. `test-tunnel.sh` and
  `check-licenses.py` (78 modules, all allowed) pass, and the advisory check finds none at moderate
  or above (210 Maven, 78 Go, 13 Actions). On the device, with this set: `E2eTailscaleTunnelTest`
  1 of 1, 27 s; the tailnet share case failed its first run and passed its second (the flake below).
- **The first check through a tunnel that just started (release unit, 2026-11-30; the maintainer: "fix
  in the pr").** **Symptom.** The tailnet share device case failed 2 of 5 runs ("unreachable through
  tunnel ... timeout: socket is not established"), on main's Tailscale too, and passed on the next
  run. **Cause.** WireGuard sends nothing until something is dialled, so a tunnel's first dial
  starts its first handshake, and the case dialled at once after sign-in. With tsnet's own log
  routed to logcat in a test copy of the library, the subnet router answered the first handshake on
  the second or third try, 10 to 20 s in (it answers once Headscale has told it about the new node,
  then re-advertised its disco key over TSMP), past the share check's 15 s
  (`ShareRoute.TUNNEL_CHECK_MS`, the app's own limit); the router's counters agreed. A host's first
  SSH connect has the same 15 s and the same race; the host suite passed only because its screens
  take time before it dials. **Fix (app).** `TunnelManager.dial`, which every host, share, check
  and HTTP client goes through, now makes a dial that timed out before the tunnel's first
  handshake, within a minute of its start, again, at most twice (`FIRST_HANDSHAKE_REDIALS`,
  `FIRST_HANDSHAKE_WINDOW_MS`), for the kinds that report handshakes (WireGuard, Tailscale). After a
  handshake, or later, a timeout is the answer as before, so a peer that never answers costs one
  timeout per dial again after the first minute. The test-side wait first added for it (`ffedd63`)
  is gone, so the device case proves the app. **Test.**
  `TunnelRoutingTest.theFirstDialThroughATunnelWaitsForItsFirstHandshake`: a peer that answers the
  first handshake late, for a share's check and a host's connect, on WireGuard and Tailscale; one
  dial after a handshake; three for a silent peer, then one after the first minute; one for Nebula.
  **Control.** With the single dial back, it fails: "wireguard: a share's first check, expected:
  null, but was: timeout: socket is not established". The 61 tests of the tunnel classes pass.
  **Device**, on the fixed build with the test-side wait gone: the tailnet share case 5 of 5 (21 to
  27 s), the Nebula case 5 of 5, the WireGuard case 5 of 5 (134 s, was 75 s: its tunnel whose peer
  never answers now gets the first minute's redials), `E2eTailscaleTunnelTest` 1 of 1 (27 s) and
  `E2eVpnTunnelTest` 1 of 1 (218 s, was 127 s, for the same reason). None of the five tailnet runs
  met a slow first handshake, so on the device they show the fix keeps what worked; the slow
  handshake itself is the JVM test's. `TunnelRoutingTest` 10 of 10 on one processor.
- **Roborazzi 1.80.0, and the update check now runs first (release unit, 2026-11-30).** The
  fourth gate passed everything up to the update check, which then found Roborazzi 1.80.0, released
  that morning, 50 minutes in. The maintainer took it. Its release notes change no default for recording
  or comparing screenshots: they add an optional setting for how hard each kind of problem fails
  (`roborazzi.problemSeverity.<id>`; a preview drawn at the wrong scale still fails by default),
  list only the actions screen readers get in the experimental accessibility legend (the app
  records no legend), and load the project's classes so a warm test process can be reused.
  `--write` added the ten Roborazzi 1.80.0 components (17 files, SHA-256 and SHA-512), nothing else
  and nothing removed; `--verify` passed without changing it.
  **The screenshot test compared nothing.** `GreetingScreenshotTest`'s recorded image,
  `app/src/test/screenshots/greeting.png`, was damaged when it was first committed (edcab96): its
  first byte was rewritten as two (`c2 89` instead of `89`) and its line ends changed, as when a
  tool saves an image as text, so no version of Roborazzi can read it. The gate and CI run the test
  without Roborazzi's verify mode, where it only draws, so it passed. It is recorded again with
  1.80.0 (a real PNG, 227 x 63, the word "Robolectric"). In verify mode it passes with 1.80.0 and
  with 1.79.0 (the same image from both), and fails with "greeting.png is changed" when another
  picture is put in its place; the ordinary run passes as before.
  **The update check runs first.** It reads only the build files, the Actions pins and the Go module
  lists, nothing a build makes, so `local-pr-check.sh --full` now runs it before anything else and a
  release that came out since the last run fails the gate in seconds. A copy of this branch with
  Roborazzi back at 1.79.0 failed the gate after 15 s, naming the four Roborazzi entries; this
  branch passes it. The advisory check and govulncheck stay where they were, after the release
  graphs they read are resolved.

### Memory colours, Light's chips and the test rules (Unit B and D's leftovers)

- **Memory colours. Cause.** Monitor's memory card gave its gauge and chart the warning colour, and
  `GaugeBar` keeps the colour it is given up to 70%, so memory was amber at every level. The
  thresholds (70 and 85) were also written twice, in `GaugeBar` and `MiniMetric`. **Fix.** One
  `usageLevelColor(percent, status, normal)` (critical above 85, warning above 70, else normal)
  decides for `GaugeBar`, `MiniMetric` and the memory card, which is now `MemoryOccupancyCard`; its
  gauge and its chart take the level of the latest reading, normal being the theme's `ok`. The
  history chart is unchanged. **Evidence.** `MemoryLevelColoursRobolectricTest` (pixels of the
  gauge and chart at 30, 78 and 92%: ok, warn and error, and none of the other two in the chart).
  **Negative control.** The card extracted with its old colours: "gauge at 30 % expected ok
  (0.0, 0.45, 0.23) but was (0.53, 0.36, 0.0)", Light's warning amber.
- **Light's chips. Cause.** Light set no `secondaryContainer` or `onSecondaryContainer`, the roles
  of a selected `FilterChip`, Term's SINGLE and VIEW header buttons, the incoming-share card and
  the scroll hints, so all of them were Material's default lavender. **Fix.** Light's
  `secondaryContainer` is its primary container's light cyan (`#B3EBF2`) with `#00363F` on it.
  **Evidence.** `ThemeContrastTest.selectedChipsUseTheThemesOwnColoursAndAreReadable` (no theme
  keeps Material's default for either role; the text is 4.5:1 or more on it). **Negative
  control.** Before the fix: "Light secondaryContainer is Material's default" and the same for
  `onSecondaryContainer`. **Found, not changed:** Light, Dark and AMOLED leave `tertiaryContainer`
  at Material's default too; Term's SINGLE (while on) and VIEW (read-only) and a reconnecting
  session's row use it.
- **One Compose rule.** `KeepAlivePromptRobolectricTest` needs a rule without content, because
  `MainActivityHarness` starts, rotates and closes `MainActivity` itself, and it used Compose's
  `createEmptyComposeRule()` directly, so it lacked the shared rule's teardown drain.
  `ComposeMainThread.kt` now has `createEmptyComposeRule()`, Compose's v2 empty rule with the same
  drain, and the test uses it. `ComposeRuleTeardownRobolectricTest.everyTestUsesTheProjectsComposeRule`
  now refuses a direct import of any of Compose's rules, v2 or not, with content or empty.
  **Negative control.** The guard, before the move: it named `KeepAlivePromptRobolectricTest.kt`.
- **One screenshot switch for device suites.** `E2eForegroundServiceProofTest`,
  `E2ePlayStoreScreenshotFixture` and `E2eDocsScreenshotsTest` turned the screenshot block off and
  on their own way; the last two wrote the setting to the database and never waited for the window
  to lose FLAG_SECURE. All three use `allowE2eScreenshots` and `blockE2eScreenshots`, which wait
  for the window. `E2eScreenshotBlockStaysSharedTest` allows only the helper and
  `E2eLabSeedTest` (which seeds a lab phone with the block off for good) to toggle it.
  **Negative control.** With the three suites as they were: "unexpected (3):
  E2ePlayStoreScreenshotFixture.kt, E2eForegroundServiceProofTest.kt, E2eDocsScreenshotsTest.kt".
- **`benchmark/build/`** is ignored like `app/build/`: `git check-ignore` named no rule for it
  before, and names `/benchmark/build/` now.

### Compose 1.13's deprecations (Unit D's leftover)

- **Cause.** Compose 1.13 and Material 3 1.5 deprecate the value-based text fields' masking
  (`PasswordVisualTransformation`, `VisualTransformation`), foundation's value-based
  `BasicTextField`, the stateless `Slider`, `ListItem`'s old form and
  `rememberPlainTooltipPositionProvider`: 32 warnings in 10 UI files.
- **Fix, 22 of 32.** Every password, PIN, token and secret field (`OmniPasswordField`, App Lock's
  PIN on the lock screen and in Settings, the security key's PIN, the SSH keyboard-interactive
  answers, the proxy and jump passwords, the Cloudflare Access ID and secret) is one
  `OmniSecretField`: Material's `OutlinedSecureTextField`, hidden at once as before (not the
  system's "show the last letter"), shown with Show password. The find bars and the editor's line
  number are one `ValueBasicTextField`. Both keep their callers' plain String through one
  `rememberValueFieldState`: typing reaches the caller, a value the caller sets replaces the text,
  one it keeps differently (trimmed, refused) is what shows, and a filter (the lock screen's 8
  digits, the line number's 7) is an input filter. The keyboard's Done or Search hands the caller
  the text first. Settings' four sliders are one `IntSlider` over `SliderState`, kept in step
  with its value as the old `Slider` was. The script picker's and Add authentication's rows use
  `ListItem`'s current form, and the control-mode tooltip `rememberTooltipPositionProvider(Above)`,
  which places it as the plain one did.
- **Not changed, 10.** The code editor's text field and its highlighter (9: the editor is built on
  `TextFieldValue`, keeping its selection through outside changes, hiding and restoring its
  focus, and moving the selection for find, replace and go-to-line; the state-based field needs
  the editor rebuilt around `TextFieldState` and the highlighter as an `OutputTransformation`), and
  the terminal's keyboard field (1: it diffs each keyboard edit to send swipe typing, autocorrect
  and pastes to the shell, and the state-based field talks to the keyboard differently). Each
  needs its own change with device checks on a real keyboard; their warnings stay.
- **Evidence.** A full recompile: 10 Compose deprecation warnings left, all in `CodeEditor.kt`,
  `CodeHighlighter.kt` and `ShellScreen.kt`'s terminal field; no new warning.
  `ValueTextFieldsRobolectricTest` (3: a password is hidden until shown and follows its caller
  when typed, set, trimmed and refused; a find field follows its caller and Search sees what was
  typed; a filtered PIN keeps 4 digits of "12a345", stays hidden, and Done sees it). The
  password and find cases also pass on the old value-based fields, so the move kept their
  behaviour. `AppLockWindowRobolectricTest`, `TwoStepSignInReconnectRobolectricTest`,
  `ProxmoxServersRobolectricTest`, `TerminalSearchTest`, `FileEditorStartModeRobolectricTest`,
  `MarkdownPreviewRobolectricTest` and `ComposeIndentationRegressionTest` pass on the new fields.
- **Negative control.** Without the outside-value step, "a value the caller sets replaces the
  text expected:<[]> but was:<[hunter2]>" and the find field kept "error" after the caller set
  "warn"; without showing what the caller kept, "a refused edit does not stay on screen
  expected:<abc> but was:<abcx>". Without the hand-over before Done or Search the tests still
  passed (Robolectric delivers the text first anyway); it stays, as a keyboard can send Done
  straight after the last letter.

### Checking hosts again when their route changes, and a WireGuard peer that does not answer (Unit C1's leftovers)

- **Re-check. Cause.** Joining or leaving a Wi-Fi a tunnel is not needed on, and saving that
  tunnel's Wi-Fi list, moved its hosts' connections to the new route, but their status stayed what
  the last check over the old route said until the next scheduled check (15 s to 5 min): C1's
  device check saw "Offline" and "outside this tunnel's AllowedIPs" on the Wi-Fi where the host was
  now reached directly. **Fix.** One `RouteChanges` (in `data/tunnel`) decides which tunnels' hosts
  moved, for both triggers (`onNetwork`, `onListSaved`), and announces each change on
  `RouteChanges.moves` for anything else that follows a host's route (the shares, next). The view
  model's `routesMoved` moves the hosts off their old route as before and checks each again at
  once, shown as being checked until it answers. Moving between Wi-Fi and mobile data is a change
  of Wi-Fi (to none), so it is covered.
- **Live sessions over the old route.** Already handled as `stop-stale-sessions` asks, and kept:
  `leaveRouteOf` drops the pooled SSH and SFTP connections made over the old route, stops the
  host's SSH port forwards, closes and reconnects its terminals over the new route, and takes down
  a tunnel its hosts no longer go through. Nothing else was found open over a route.
- **Silent WireGuard peer. Cause.** WireGuard has no connection to fail: a tunnel whose peer never
  answers starts, and every dial through it timed out, so its hosts read as down hosts ("timed
  out"), not as a tunnel that is down. **Fix.** `TunnelManager.dial` names it: a WireGuard dial
  that timed out while the peer has sent no handshake for 180 s (WireGuard's own session limit),
  or none since the tunnel started, fails with `Tunnel "<name>" is not answering: its WireGuard
  peer has not replied since the tunnel started` (or `last replied N min ago`), and "is not
  answering" is one of C1's tunnel-down reasons, so the host reads "Offline (tunnel down)" with
  it. With a handshake in the last 180 s the timeout is the host's, as before; other kinds are
  unchanged.
- **Evidence.** `RouteChangeRecheckRobolectricTest` (with no scheduled check due: joining the
  Wi-Fi checks the host directly within 6 s and clears its tunnel-down reason; saving the list
  without that Wi-Fi checks it through the tunnel; each is announced; moving between two networks
  the tunnel is needed on checks nothing). `TunnelRoutingTest.aWireGuardPeerThatDoesNotAnswerIsTheTunnelDownNotTheHost`
  (no handshake, and one 5 minutes old: the tunnel is down, in its name; one a minute old: the
  host's timeout; Nebula: unchanged). `TunnelRoutingTest`, `TunnelDownClassificationTest`,
  `TunnelNetworkRouteRobolectricTest`, `PingSurfacesRobolectricTest` and `PingRunRobolectricTest`
  pass. On the device, `E2eVpnTunnelTest` now checks both (below).
- **Negative control.** Before the fix: "checked again directly: []" (no check within 6 s of
  joining the Wi-Fi), and the silent peer's dial failed with "timeout: socket is not established".
  A first version of the test passed on the old code because the check made as the app starts
  was still waiting for the Wi-Fi's name and ran after the change; it now waits for that check
  and turns the schedule to 5 minutes.
- **On the device (two fixes to the suite, none to the app).** The suite's "stranded" host sat at
  127.0.0.1 behind a tunnel whose AllowedIPs are 10.77.0.0/24, so its dial was refused at once as
  outside them and never waited on the peer: it now has the tunnel address 10.77.0.1 (the host's
  own address stays 127.0.0.1 for the Wi-Fi it goes direct on). And a made-up Wi-Fi name
  (`CurrentWifi.set`) did not last on a phone: Android's next report of the real network put the
  real name back within seconds, so the host was checked over the tunnel and straight back. The
  suite now leaves the Wi-Fi for real (`WifiOff`, Wi-Fi off so the phone goes on over mobile
  data, sharing `PhoneOffline`'s code) and rejoins it: the host is checked through the tunnel
  ("is not answering") and then directly, with no refresh asked for.

### The tunnel badge on Files' bookmarks (Unit C1's leftover)

- **Cause.** C1 put the shared `TunnelRouteBadge` on every host row but Files › Bookmarks, whose
  rows name a host too. **Fix.** The row is now its own `BookmarkRow` (the same layout, moved out
  of `SftpBookmarksTab`), and a bookmark on a host shows the compact badge after the host's name,
  from the same live route the host list reads. A share's bookmark has none.
- **Evidence.** `BookmarkTunnelBadgeRobolectricTest`: with a tunnel running and one host's
  connection through it, only that host's bookmark shows "Connected through tunnel office-wg"
  (a host reached directly and a share show none), and the badge goes when the tunnel stops.
  `TunnelRouteBadgeRobolectricTest` passes. On the device, `E2eVpnTunnelTest` adds a bookmark on
  the host it reached through the tunnel and checks the badge in Files › Bookmarks.
- **Negative control.** On the extracted row before the badge: "could not find any node that
  satisfies: (ContentDescription = 'Connected through tunnel office-wg')".

### Host Scan: the real subnet, pings per address, progress and Cancel (Unit C1's leftover and C2's base)

- **Cause.** Host Scan took the first IPv4 interface Java listed and swept its /24: with mobile
  data or a VPN listed first it swept the carrier's or the VPN's network, and on a /23 or /22 LAN
  it missed the rest. It pinged each address once, ran on the calling screen's scope (leaving the
  tab stopped it, with nothing said), and showed only a spinner. The share scan accepted only a
  typed /24 and guessed the phone's network the same way.
- **Fix.** One plain `LanNetwork` (in `data`) picks the network: the active Wi-Fi or Ethernet
  network, else the first one, never a VPN or mobile data; its real prefix, /24 to /22 (1,022
  addresses), a wider one refused with its size and the reason; a /30 is the narrowest.
  `AndroidLanLinks` reads the networks from Android (a network callback for Wi-Fi and Ethernet,
  once per scan; no deprecated `allNetworks`). Host Scan and the share scan both use it, and the
  old `expandScanTargets` and `localIpv4Prefixes` are gone. `LanScan` (plain) holds the sweep: at
  most 64 addresses at once, its progress, and "pings per address" 1 to 5 (0 is refused: a scan
  has to finish). The view model runs the scan as its own job, so moving between the network
  tools keeps it; it shows the subnet and "N of M addresses", lists devices as they answer, and
  "Cancel scan" stops it at once (the state changes on the tap; a probe already waiting is left
  to time out unseen) and keeps what was found. The result line says what was found and where,
  where it was cancelled, or why it did not run. The pings field is C1's count field, now one
  shared `CountField` that the Tools ping, a host's Ping and the alert rule's ping count use too.
  The count is kept from the last scan.
- **Evidence.** `LanNetworkTest` (5: the active Wi-Fi's /23 with mobile data and a VPN listed
  first, 510 addresses without network and broadcast; Ethernet's /22; the Wi-Fi behind another
  app's VPN; mobile data or a VPN alone refused; a /16 refused with the reason; typed share-scan
  targets). `LanScanTest` (2: the pings rule; at most the cap at once, every address counted).
  `HostScanRobolectricTest` (3, on the view model: the sweep covers exactly the Wi-Fi's /29, 3
  tries for an address that never answers and 2 for one that answers on its second; 0 and 6
  pings, a /16 and mobile data refused with their reasons and nothing pinged; Cancel stops at
  once, keeps the device found, starts no probe after, and is not taken for a fresh scan).
- **Negative control.** `LanNetworkTest` against the old rule (the first interface, as a /24):
  all 5 fail ("expected 192.168.4.0/23 but was 10.20.30.0/24", the carrier's network). The view
  model test with one ping per address whatever was set: "3 tries for one that never answers
  expected 3 but was 1"; with Cancel leaving the state to the scan's own end: the cancel test
  fails.
- **The cancel test's race (found by the release unit's full gate).** The gate's one-processor
  repeats failed `cancellingStopsTheScanAtOnceAndKeepsWhatItFound` once in five: "found the one
  that answers" timed out. The test held every address but the one that answers (192.0.2.1) until
  cancelled, and the scan probes 64 at once in the order its threads reach the limit, not address
  order; when 64 held ones got there first, the answering one was never asked and could not be.
  The app is not affected (a real probe times out and frees its place). The test now holds the
  first 32 addresses only, fewer than 64, so the scan stays under way and still reaches an
  answering address far past the first 64 (192.0.2.200) in any order; ports and SNMP are faked, so
  only that address's name lookup touches the network; the failure says how many addresses were
  asked and whether the answering one was. **Control,** the old shape (every other address held)
  with the answer at 192.0.2.200: "found the one that answers (64 addresses asked, 192.0.2.200
  not)".

### SNMP auto-discovery in Host Scan (Unit C2)

- **What.** No new screen: Host Scan's sweep probes each address with its pings, SNMP v2c with
  the community "public" (a GET of sysDescr and sysName), SNMP v3's unauthenticated engine-ID
  discovery (RFC 3414 §4; the agent's REPORT names its engine, which `EngineIds` reads as RFC 3411
  lays it out, naming a few makers by their enterprise number), and a TCP check of the SSH (22)
  and Proxmox VE (8006) ports, all at once. Any answer makes it a device, so a switch that drops
  pings is found. Each result shows its badges ("SNMP v2c", "SNMP v3", "SSH :22", "Proxmox VE
  :8006", in the tunnel badge's outlined style, now one shared `outlinedBadge`), the agent's name
  and description, and its engine ID. Its actions add it as an SNMP device (v2c with "public" when
  that answered, else v3 for the user to finish), a Proxmox VE server or an OmniTerm host on the
  SSH port found: each opens its own Add dialog filled in, through a one-shot prefill on the view
  model, and nothing is saved until the user saves. "Find devices" on Tools › SNMP devices opens
  Host Scan. Advanced options: SNMP on or off, and the SNMP, SSH and Proxmox VE ports (the
  visible "Port" fields the fixture's 1161 needs; no test-only path), each 1 to 65535. Kept from
  the last scan. Runs only when the user starts it; no custom communities, no mDNS.
- **Seams.** SNMP goes through `SnmpDiscoveryEngine` / `SnmpDiscoverySession` (plain, in
  `SnmpDiscovery.kt`), implemented in `Snmp4jEngine.kt` with one socket for the whole sweep and
  GET only; the community is fixed to `SnmpDiscovery.COMMUNITY` in the adapter, and no caller can
  pass another. TCP checks go through `PortProbe` (`EndpointPortProbe` dials with
  `EndpointChecks`); the share scan's and the common ports' checks moved onto it too.
  `LanScan.probe` holds the per-address rule. `EngineAdaptersStayThinTest` now lists
  `LanNetwork.kt`, `LanScan.kt`, `SnmpDiscovery.kt` and `PortProbe.kt` as using no network
  library, and checks that only `Snmp4jEngine.kt` implements the discovery engine and that its
  community is "public". The sweep's blocking probes run on their own `limitedParallelism`
  view of the IO pool, so 64 addresses at once do not queue behind its 64 threads.
- **Fixture.** `scripts/test-hosts/fixtures/snmp-device/start.sh` adds `rocommunity public
  default -V systemonly` with `view systemonly included .1.3.6.1.2.1.1`: "public" reads the
  system group only; the other readings stay behind the community from `.env`.
- **Evidence.** `EngineIdsTest` (3: net-snmp's own format, MAC, IPv4 and text formats, RFC 1910's
  layout, what is too short or long). `LanScanTest` (+3: an SNMP agent that drops pings and an
  SSH-only box are found with what they answered, on the ports set; with SNMP off no SNMP request
  is sent; ports 1 to 65535). `SnmpDevicesTest.hostScansDiscoveryReadsPublicOverV2cAndTheV3EngineId`
  (the adapter against SNMP4J's own agent on 127.0.0.1: "public" reads sw1 with one GET; an agent
  with another community does not answer it and sees no request; v3 discovery reads both agents'
  engine IDs). `HostScanRobolectricTest.discoveryFindsSnmpSshAndProxmoxAndAddingOneOnlyFillsItsEditor`
  (the view model: an SNMP-only agent, SSH on 2201 and Proxmox VE found on a /29, every SNMP probe
  on the port set, each "Add as" fills its editor and opens its screen, nothing saved, a port of 0
  refused, SNMP off sends nothing). `EngineAdaptersStayThinTest` (4).
- **Negative controls.** With a device counted only when it answers a ping (the old rule):
  "expected Found(count=3) but was Found(count=0)" and the probe test fails. With the SNMP switch
  ignored: "expected to be empty but was [v2c 192.0.2.2:161, v3 192.0.2.2:161]". With another
  community in the adapter: the adapter test gets null for sw1 and the guard test fails. Without
  the enterprise number's first bit cleared: "expected 8072" and "expected Cisco (enterprise 9)".
- **Host Scan's layout (found on device).** The tab was a fixed column whose results list took
  the room left over. With the advanced options open (and the keyboard up after typing a port)
  Scan sat below the screen and the results had no room, with nothing to scroll. The controls are
  now the first item of the results list, so the whole tab scrolls. Evidence:
  `HostScanLayoutRobolectricTest` (a 360×640 dp phone, advanced options open: Scan is scrolled to,
  shown and tapped, and the result line and the device found are scrolled to and shown).
  Negative control: with the old column, "Semantic Node has no parent layout with a Scroll
  SemanticsAction" for Scan.
- **Compose tests in the legacy graphics sandbox (found by the quick gate).** With
  `HostScanLayoutRobolectricTest` running first, `AppLockUserExitRobolectricTest`'s four tests
  failed with "Compose's main dispatcher is stuck". That test runs down to API 24 in Robolectric's
  legacy graphics, and a Compose test in the same sandbox ahead of it leaves Compose's main
  dispatcher stuck for it. Bisected with a fixed test order: just drawing Network tools there was
  enough; `BookmarkTunnelBadgeRobolectricTest` (C2's) did the same; a scan-only test, the
  qualifiers and an existing native-graphics Compose test did not. 30 of the 34 Compose tests
  already ran in native graphics; the other three (the two above and `PingRunRobolectricTest`)
  now do too, and `ComposeRuleTeardownRobolectricTest.everyComposeTestRunsInNativeGraphics` keeps
  it so. Negative control: on the three as they were, it names all three. The same order now
  passes, and `AppLockUserExitRobolectricTest` passes 15 of 15. `HostScanRobolectricTest`'s wait
  reads the view model on main through `clearsOnMainWithin`, as `RealMainPollingPolicyTest` asks.
  The layout test's negative control fails the same way in native graphics. **Found, not
  changed:** the aarch64 skip for native graphics is written out in 36 test files.
- **A Fleet screen test that timed out twice and not since (found by the quick gate). Cause not
  found.** `FleetOutputsCollapsedRobolectricTest` waited 10 s for "complete" and failed twice in
  one evening: in the full open-source run (with `HostScanLayoutRobolectricTest` first, the order
  Gradle picks after that test's negative control) and on the first one-processor repeat. It
  usually shows "complete" 40 to 300 ms after the run starts. More than 30 runs since have not
  failed:
  - that exact order;
  - the gate's own repeat, 5 runs on one processor, three times;
  - the full test and lint step;
  - the test six times on one processor with two busy loops on it;
  - a probe after each of the 73 changed classes, three times. It looked for Compose's main
    dispatcher left stuck and never found it.

  **What changed:** every Compose test now checks at its start that Compose's main dispatcher
  still runs. This happens in the project rule (`ComposeMainThread.kt`); before, only the App Lock
  harness checked. A dispatcher that an earlier test left stuck now fails there, by name. The
  Fleet test's wait also reports on a timeout whether the run itself ended, whether it ran in tmux,
  and each card's status.

  **Negative controls:**
  - With the rule's drain removed, the tests after the path-field test fail at their start with
    "Compose's main dispatcher is stuck".
  - With tmux left on, the Fleet test fails with "the run: running: false, in tmux: true, cards:
    [Failure]".

  **Results:** both full unit suites pass (1520 tests each, 9 skipped), and the one-processor
  repeat passes 5 of 5.

### Shares through tunnels (C3)

The maintainer asked "can shares also use tunnels", then to include them in this PR. Network shares
follow exactly the hosts' rules and reuse their code. No outside project's code or idea.

- **Cause.** Only hosts (and Proxmox VE servers) had a tunnel. A share behind a VPN could not be
  reached at all, or was reached directly when the phone happened to be on its LAN.
- **Data.** `network_shares` gains `tunnelId` (null: direct) and `tunnelHost` (the address
  through the tunnel; empty: the share's own), Room 33 with `MIGRATION_32_33` (two `ALTER TABLE`s,
  every share stays direct). `TunnelDao.hostsUsing` also names shares, so a tunnel a share uses
  cannot be deleted. Backups carry both fields; a backup of shares without hosts brings only the
  tunnels those shares use; a missing tunnel restores as `MISSING_TUNNEL_ID`, as a host's does; a
  share's route is part of its restore key, as a host's is.
- **Route.** `ShareRoute` (plain data) is the route now, from the hosts' `HostRoute.tunnelNow`: the
  tunnel, or direct on a Wi-Fi the tunnel is not needed on; an unknown network uses the tunnel;
  never a fallback. The share check, Test and the browser all take it. Through a tunnel the check
  dials through it (15 s, as the tunnel may be starting) and never asks `portProbe`; its result is
  the share's live route (`LiveRoutes.share(id)`, uses `check` and `browser`), which the badge reads.
  A failure that `TunnelManager.isTunnelDown` recognises becomes the card's "tunnel down" reason
  (`shareTunnelDownReasons`, as `tunnelDownReasons` for hosts).
- **Adapters.** `ShareTunnelSockets` is the one file that hands the libraries the tunnel: smbj's
  `withSocketFactory`, OkHttp's `socketFactory` and `TunnelDns` for WebDAV, commons-net's socket
  factory for FTP (control and passive data both pinned to the share's address through the tunnel,
  since a passive reply names the server's own view of its address; no lookup on the phone; remote
  verification off; active mode refused by a server socket factory that throws with the reason).
  SFTP's SSH session takes the route as a host's does (`SshCredentials.tunnelId`/`tunnelHost`).
  Cloudflare Access carries SSH only: `TunnelManager.dial` refuses the rest, and the editor and the
  view model refuse such a share up front with `ShareRoute.cannotCarry`'s reason.
- **Moves.** A share whose route changes leaves the old one (`leaveShareRoute`: its live route is
  forgotten, an SFTP share's pooled session is closed, its transfers stop, an open browser reopens
  over the new route) and is checked again at once: on save when its tunnel, tunnel address,
  address, port or protocol changed, and on every `RouteChanges.moves` (C2's) for its tunnel.
- **UI.** The host editor's tunnel picker is now `VpnTunnelPicker`, worded per use
  (`TunnelPickerText.HOST` / `SHARE`) with its tags prefixed (`host.tunnel.*` unchanged,
  `share.tunnel.*`), and shows a problem line (`share.tunnel.problem`). The share card shows
  `ShareTunnelRouteBadge` and the shared `TunnelDownNotice` (moved out of the host card); the open
  share's header and Bookmarks rows show the badge too. VPN tunnels lists shares among a tunnel's
  users.
- **Limit (documented).** smbj builds an `InetSocketAddress` from the share's name before it asks
  the socket factory, so a share saved by name makes the phone ask its resolver once (the answer is
  unused; the connection still goes through the tunnel by name). FTP and WebDAV look nothing up.
- **Review and finish (Unit C3V, 2026-11-30).** The merge `c912f4b` is exactly what `git
  merge-tree` gives for its two parents (no hand resolutions; only this file overlapped); it
  compiled with no fixes, and Room regenerates the same `33.json`. Each control listed below was
  undone in place on the final tree and seen failing for its reason. Decisions, the maintainer's
  through the coordinator: a share's checks start its tunnel as a host's do (both go through
  `TunnelManager.dial`, which starts a tunnel that is not up, and battery saver stops both); the
  smbj lookup cannot be avoided without replacing smbj (it connects by name, and the same string is
  the SMB server name), so `PRIVACY.md` says so, with "save it by IP address" as the way round it;
  OmniTerm has no FTPS client at all, so `PRIVACY.md` says FTP shares are plain FTP either way;
  active FTP stays refused. Fixed here:
  - A share whose tunnel no longer exists (deleted, or a backup's that did not come back) said
    "This host's tunnel no longer exists. Pick another in the host's settings." `TunnelOwner`
    (`HOST`, or `share(name)`) now goes with every dial (`TunnelManager.dial`, `javaSocket`, both
    socket factories, `SshCredentials.tunnelOwner` for SFTP), and `ShareRoute.now` names the share:
    "The VPN tunnel picked for share "media" no longer exists. Pick another in the share's
    settings, or None." `isTunnelDown` knows both, so the card says "tunnel down" with it.
  - Cloudflare Access's refusal said "not a SMB one"; it is "an SMB", "an FTP", "a WebDAV".
  - `ToolsPathTextRobolectricTest` still counted 12 "Tools →" strings; the share picker's "Add a
    tunnel under Tools → VPN tunnels" is the 13th (it names a real tile). The full suite found it.
  - Evidence: `ShareTunnelRouteRobolectricTest.aShareWhoseTunnelNoLongerExistsSaysSoInItsOwnNameAndIsNeverTriedDirectly`
    (new: its own name, not a host's, the card's reason, nothing dialled, never directly),
    `TunnelDownClassificationTest` (the share's message is a tunnel down too, with quotes in the
    name), `ShareTunnelSocketsTest.aSharesRouteIsPlainData` (the articles; an SFTP share's login
    carries the share). Controls: the host's message for every dial, "media: unreachable through
    tunnel "#999" on nas.invalid:445. This host's tunnel no longer exists. Pick another in the
    host's settings."; `isTunnelDown` without the share's, "its card says why: null" and "not
    offline with their reason: [The VPN tunnel picked for share …]"; the old article, "expected: …
    not an SMB one … but was: … not a SMB one"; `ShareRoute.ssh` without the owner, "an SFTP
    share's login names the share when its tunnel is gone".
- **Fixtures.** The `shares` fixture joins the internal network; the WireGuard peer forwards SMB,
  FTP (with its passive range) and WebDAV at 10.77.0.1 (`shares.lab.vpn`); the Nebula node gains
  `-forward` flags for the same ports and accepts them in its firewall; `shares_behind` gives the
  fixture's internal address for the tailnet. SFTP through a tunnel uses internal-a's SSH.
- **Evidence to collect.** `ShareTunnelSocketsTest` (8: FTP's control and passive data through
  the tunnel by name and at the tunnel address, the passive reply's own address never dialled;
  active FTP refused before any data connection; SMB at the tunnel address only; WebDAV by name
  with no lookup; a share without a tunnel never asks the tunnels; the check per protocol and
  Access refusing SMB; `ShareRoute`'s rules). `ShareTunnelRouteRobolectricTest` (7, the view
  model: checked only through the tunnel, the badge's route; direct on the tunnel's Wi-Fi; a tunnel
  not signed in gives the card's reason, then clears; Access refused for SMB, FTP and WebDAV and
  taken for SFTP; delete refused naming the share; taken off its tunnel and checked directly;
  joining the tunnel's Wi-Fi checks it again directly). `ShareTunnelEditorRobolectricTest` (3: the
  picker in a share's words, Access refused with Save disabled, the tunnel and address saved; an
  SFTP share on Access; the card's badge and "Offline (tunnel down)"). `ShareTunnelBackupRobolectricTest`
  (1). `AppDatabaseMigrationTest.migrationToThirtyThreeLeavesEveryShareDirect`.
  `BookmarkTunnelBadgeRobolectricTest` (a share through the tunnel now has its badge).
  `EngineAdaptersStayThinTest.sharesReachTheirTunnelThroughOneAdapter` and
  `TunnelRoutingTest.everyDialThroughATunnelSaysWhatItCarries` (two new dials). On a device:
  `E2eShareTunnelTest` (below).
- **Negative controls.** The tests are in an earlier commit than the code; that commit does not
  compile on its own (the API is new), so each control is the fix undone in place on the final
  tree: FTP's data socket renamed to itself, "but was [files.invalid:21, 192.0.2.9:…]"; no
  `NoActiveMode`, "expected IOException to be thrown, but nothing was thrown"; plain `SmbConfig`,
  "List is empty" (nothing went through the tunnel); no `TunnelDns`, `UnknownHostException:
  dav.invalid`; the old direct-only check, "expected: media: online through tunnel … but was:
  media: online on nas.invalid:445."; no `RouteChanges.moves` collector, "checked again directly:
  []"; no route check on save, the same; no `cannotCarry` in the view model, "Saved media."; no
  share in `hostsUsing`, "but was: null"; the export's old servers-only tunnels, "expected:<[Home]>
  but was:<[]>"; no migration, "A migration from 32 to 33 was required but not found."; no
  `tunnelProblem` in the editor's checks, Save is enabled; no badge on the card, "expected:<1> but
  was:<0>". The handover lists each with its file and line.

### Servers sort by CPU and memory use (Unit C4, 2026-11-29)

- **Change.** The existing sort menu gains "CPU use (highest first)" and "Memory use (highest
  first)" after Latency, in the same style, the other choices and their order unchanged
  (`HostSort.Cpu`, `HostSort.Memory`). They sort by the card's own current reading
  (`currentMetricsForServer`: none for a host that is offline, not checked yet, or whose reading is
  stale), highest first. Hosts without a reading go last in the list's name order (a stable sort);
  a memory reading without a memory total counts as none. The choice is the `host_sort` setting,
  saved when picked and carried by a settings backup. The cards move to their new places on the
  list spring (next entry).
- **Evidence.** `HostListTest`: CPU order with a tie and unread hosts, memory with a zero total,
  the saved values, and `host_sort` not among the device-only settings a backup leaves out.
  `E2eHostSortTest` on the phone (device checks).
- **Negative control.** Lowest first: the CPU test got `[bravo, delta, alpha, charlie]` for
  `[delta, bravo, alpha, charlie]`. Hosts without a reading first: `[alpha, charlie, delta, bravo]`.

### Swiping between tabs follows the finger (Unit C4, 2026-11-29)

- **Cause.** The shared swipe gesture waited for 96 dp of travel and then switched the tab in one
  frame, and each screen showed its tab with a plain `when`: nothing moved under the finger, there
  was nothing to settle, the line under the tabs jumped, a tapped tab's page cut in, and so did the
  next screen past the last tab.
- **Fix.** One shared component (`SwipePages.kt`), with every swipeable screen moved onto it:
  Fleet, Monitor, Files, Containers, and Tools' Alerts, Quick scripts and Network. The old
  `swipeTabs(onSwipe)` is gone. `rememberSubtabPages`, `SubtabRow` and `SubtabPager` (a
  `HorizontalPager`) give a screen its subtabs; `ScreenSwipeHost` holds the screens. One gesture
  on the screen area drags the pages, and past the first or last subtab the whole screen, with the
  neighbouring screen sliding in beside it; a list, text field or scrolling row inside keeps its
  own drag. On release a fling (over 400 dp/s, Pager's own threshold) or more than half the way
  commits, anything else slides back. The tab is chosen when the finger lifts, so no tab change
  runs mid-drag. The line under the tabs is drawn from the pages' position, so it follows the
  finger and the settle. In a right-to-left layout (the app allows one) the next tab and screen
  are on the left: the gesture is mirrored, so the page and the screen still move with the finger
  and the next screen comes in from the left. A tapped neighbour slides in; a tab two or more away fades through
  instead of sliding past the pages between; a bottom-bar tap fades through. The timings are UI
  direction 4.1's, as `OmniMotion` tokens: the settle 300 ms on emphasized decelerate after a
  release and on the standard curve after a tap; fade-through 90 ms out, then 210 ms in (also
  used for the bottom bar, which 4.1 gives only as "210 ms"); 200 ms for something opening in place
  (Files' host bar now opens and closes); list items on a 0.9 / 700 spring (the Servers cards
  re-sorting); opacity on a no-bounce 1600 spring. Removing animations in Android's settings makes
  all of it instant (Compose follows the animator scale).
- **Not changed.** The editor's tab row and the Compose builder's Form / Raw toggle take taps only
  and still switch at once (backlog).
- **Evidence.** `SwipePagesRobolectricTest`, frame by frame: the page moves with the finger and the
  next one is composed while it is down, with the indicator under it; on release it covers 30 to
  70 % of the rest in the first frame and arrives in 17 to 20 frames (300 ms); a short slow swipe
  slides back; a tapped tab covers under 20 % in its first frame, arrives in 300 ms and the
  indicator stays with the page; a jump of three tabs fades out and never shows the pages between;
  past the last subtab the screen follows the finger and a fling slides the next screen in;
  a little pull slides back; right to left, a finger moving right brings in the next page from the
  left and, past the last subtab, the next screen from the left; the line sits centred under the
  selected tab in both directions. `OmniMotionTest`: every duration and curve against 4.1.
  `TerminalNavigationRobolectricTest` (the swipe order between screens) unchanged and passing.
  Recordings and frame statistics on the phone (device checks).
- **Negative controls.** A tap that jumps (`scrollToPage`): "the page slides on the standard curve:
  [1.0]". The settle on the tap curve: "it settles fast, then slows: [0.035, 0.18, …]". The tap on
  the release curve: first frame 0.46. A far jump that slides: "the pages fade out before the
  jump". Pages that do not follow the finger: "the page moves with the finger, not after it: at
  0.0" and "moved at all: 0.0". A screen that does not follow: "the screen moves with the finger:
  0.0" and "it moved: 0.0". `PAGE_MS` 250: "expected:<300> but was:<250>". Right to left, the
  finger not mirrored: "the next page comes in as the finger moves right: at 0.0"; the screen's
  offset not mirrored: "the screen moves right with the finger: 0.0"; the next screen from the
  right: "slides in from the left: at 123.0"; the line placed without mirroring: no line under the
  tab. The line measured at its own width, as first written: "the line (156..180) is under tab 1
  (90..180)", off-centre to the right; the first recordings showed it, and they were made again.

### Dark theme contrast (Unit C4, design audit)

- **Cause.** Dark's muted text (#5F7B9E, times and hints) was 3.54 to 4.81:1 on its surfaces, 3.96:1
  on a card container, under the 4.5:1 text needs. Its card and field borders (`outline`, the old
  border token) were 1.11 to 1.51:1, 1.24:1 on a card, under the 3:1 a component boundary needs
  (WCAG 1.4.11). AMOLED's border was 1.98:1 on black, Light's 1.29 to 1.65:1, and Light's muted
  text 3.55:1 on its deepest surface.
- **Fix.** Theme tokens only: Dark muted #758EAC (4.58 to 6.22:1), Light muted #5B6676 (4.56 to
  5.82:1); `outline` Dark #5C708F (3.07 to 4.17:1), AMOLED #4B5B75 (3.05:1), Light #71829C (3.06 to
  3.91:1). Dividers (`outlineVariant`) keep the faint border. The High Contrast themes already met
  both.
- **Evidence.** `ThemeContrastTest`: muted text 4.5:1 and the new
  `cardAndFieldBordersStandOutFromEverySurface` 3:1, on every surface of all five themes. The
  phone's Dark and Light host lists: `unitC4-2026-11-29/sort`.
- **Negative controls.** Dark's old muted: "Dark muted on background: 4.43" and its other surfaces
  below 4.5. Dark's old border: "Dark outline on background: 1.39" and every other surface.

### Auto refresh per host (Unit C5, maintainer's ask, 2026-11-29)

- **Ask.** "add an option to the server menu to exclude it from automatic refreshes so a known
  offline server is not pinged or connected to showing the errors. have an indicator that auto
  refresh or connect is disabled similarly have a indicator for auto refresh enabled as well."
- **What.** `servers.autoRefresh` (Room 32 to 33, `DEFAULT 1`, so every upgraded host is still
  checked), set from the Servers row's ⋮ menu (the existing menu's own `TextButton` row, "Turn off
  auto refresh" / "Turn on auto refresh"). There is no other host screen with a menu. Off, nothing
  automatic reaches the host. Each place changed:
  - the polling loop (`startTelemetryPolling`): skipped, so no TCP, ping or SSH probe and no
    metrics; its host checks show "skipped: auto refresh off";
  - pull to refresh (`refreshAllServers`) and a route's re-check (`recheckHostsOf`): left out, so it
    is never marked "connecting"; a changed address is not probed either;
  - endpoint checks (`runEndpointChecks`): each rule's line for it says "skipped: auto refresh off",
    with no reading and no due time;
  - alerts (`evaluateAlertRules`, `startHostChecks`, `evaluateHostOffline`,
    `evaluateCachedAlertTargets`): never judged, even after a refresh the user asked for, so no
    incident and no runbook (`AlertRunbookRunner` also refuses the host);
  - a dropped terminal (the output loop's reconnect) and a route change (`leaveRouteOf`): no
    automatic reconnect; the terminal says "Connection lost. Auto refresh is off for this host, so it
    does not reconnect by itself: tap Reconnect.";
  - Fleet schedules (`FleetScheduleRunner`): the host is a "Not run" row with "skipped: auto refresh
    off" in the run's history; a run whose hosts are all paused contacts nobody, is kept as
    `UseOutcome.SKIPPED` ("Skipped: auto refresh off", muted) and its notification is not a failure;
  - Fleet Broadcast: All online, groups and tags leave it out (`allOnlineHosts`, `fleetRunHosts`);
    picked by name it can be chosen even while it shows offline (`isFleetPickable`) and runs;
  - Proxmox VE servers and SNMP devices have no host link, so nothing there changes.
  Still works: Connect / Open terminal, the card's REFRESH (`refreshServer`), Ping and Traceroute,
  Reconnect (`retrySession`), picking it in Fleet by name, and Tasker grants and MCP tools, which
  name their hosts. Turning it on checks the host at once.
- **Indicators.** `AutoRefreshMark` (one shared component): `Sync` / `SyncDisabled`, 14 dp,
  `onSurfaceVariant` (a theme token, no status colour), TalkBack "Auto refresh on" / "Auto refresh
  off"; in every card's header and in `ServerSelectorBar` (Monitor, Term, Files, Containers). A
  paused card says "Auto refresh off · Last seen 3h ago" (or "Last checked …", "Offline when
  checked …", "Not checked yet"), its dot is grey (not known) instead of red until the user checks
  it, its header has no "…", and instead of "Automatic SSH check failed" it has WAKE (with a WoL
  target), SSH, PING and REFRESH. The Offline counter counts it only when a check the user asked
  for found it offline.
- **Backup.** The server JSON carries `autoRefresh`; a backup from before restores it on.
- **Database.** `ALTER TABLE servers ADD COLUMN autoRefresh INTEGER NOT NULL DEFAULT 1`. Merged
  with Unit C3 it is one `MIGRATION_32_33`: the shares' two tunnel columns and this one, one
  `33.json` regenerated by Room, and `AppDatabaseMigrationTest` upgrades a version 32 database
  holding a share and a host and checks both. Should C3 be cut, C5's own 32 to 33 (on
  `kotlin-fixes-c5`) ships alone and C3 moves to 33 to 34. Nothing already pushed is renumbered.
- **Evidence.** `AutoRefreshRobolectricTest` (new): beside a host that is checked (reached; its
  TCP rule opens its incident), the paused host is never reached by polling or a pull, stays
  "offline" (not "connecting"), has no incident, and its TCP Port and Host offline rules read
  "skipped: auto refresh off"; Fleet's All online and a group leave it out, picked by name it runs
  even while it shows offline; its card's refresh reaches it and still raises no alert. A dropped
  terminal and a route change open no new connection, the terminal says why, and Reconnect opens
  one. `FleetScheduleRobolectricTest` (one new test): a paused host is not contacted, is "NotRun"
  with the note in the history, the run is OK; a schedule of only paused hosts contacts nobody
  and is SKIPPED. `HistoryBackupRobolectricTest`: a restored host keeps auto refresh off, and the
  phone's own copy of a host keeps its own. `AppDatabaseMigrationTest` (on the emulator, 17 of 17):
  an upgraded host has auto refresh on and can turn it off. The shared test fake
  `RecordingShellTransport` replaces `HostRouteChangeRobolectricTest`'s own copy.
- **Negative controls, each seen failing for its reason.** Polling not skipping the host: "the
  paused host was never reached expected 0 but was 2". Endpoint checks running: "its port rule says
  it was skipped … was not accepting connections: Connection refused". Host offline judged: "no
  incident from a check the user asked for". The pull not filtering: "nor shown as being checked
  expected offline but was connecting". A new rule not marked: "its Host offline rule too expected
  skipped … was null". The drop reconnecting: "no new connection by itself"; the route change
  reconnecting: "no new connection through the tunnel by itself". All online with paused hosts, and
  a group reaching them: "[live] but was [live, paused]" (lines 102 and 103); by name only while
  online: "even while it shows offline expected [paused] but was []". Schedules running on paused
  hosts: "pi is not contacted"; an all-skipped run as failed: "expected skipped but was failed".
  Backup without the field, and restore ignoring it: "{web=false, db=true} but was {db=true,
  web=true}". The migration with `DEFAULT 0`: "an upgraded host is still checked by itself
  expected 1 but was 0" (on the emulator).

### Backup and restore of the round's settings (2026-11-30)

- **Ask.** "don't forget backup and restore to save these config [for] the hosts".
- **Audit, every setting the round added or changed.** Covered before this unit, each with a JVM
  round trip: a host's tmux choice (`servers.tmuxControlMode`) and Auto refresh
  (`servers.autoRefresh`), a tmux session's control mode (`persistent_sessions.controlMode`), a
  share's tunnel and tunnel address (`network_shares.tunnelId`, `tunnelHost`), a Ping rule's count
  (`alert_rules.pingCount`), and the settings `background_keep_alive_prompt`, `host_sort`,
  `ping_count_tools`, `ping_count_host`, `host_scan_pings`, `host_scan_snmp` and `host_scan_ports`
  (settings travel whole, less the phone's own). The history chart's range is not remembered at all
  (it is per screen), so there is nothing to keep.
- **Fixed here.** The ping counts and Host Scan's choices were saved by a restore but read only when
  the app starts (`loadPingCounts`), so the screens kept the old values until a restart and the
  next ping saved the old count back over the restored one. The restore now reads them again once
  its database transaction has committed (inside the transaction the read saw the old rows: the
  first try failed its own test for that reason).
- **Guard (`BackupCoverageTest`, new).** Fails, naming the column or key, when:
  - a column of the newest exported schema is not written by its table's backup section and read by
    the restore, unless the test names it with why: carried under another name (`runbookScriptId`
    as `runbookScript`, a grant's or schedule's `scriptId` as `script`), carried by place (the
    settings object, a run's hosts, a token's uses, monitoring's compact arrays), or left out on
    purpose (each table's `id`; a host's live readings and last login result; `runbookAuto`, so a
    restored rule only offers its runbook; an incident's `runbookRunKey`; a port forward's
    `autoStart`, which is written but restored off so no port opens by itself; a tunnel's
    `createdAt` and Tailscale `nodeState`, this phone's sign-in; a schedule's `enabled`, restored
    paused, and its run times and last outcome);
  - a table has no backup section;
  - a setting the app saves or reads (by literal or constant: `insertSetting`, `getSetting`,
    `it.key ==`) is left out of backups without a reason. Left out, with reasons: biometrics, the
    wrong-PIN count and lockout (this phone's), and Automation's and the AI assistant's switch and
    settings (they travel in the Automation section and come back off). App Lock's PIN, switch and
    grace time go in and come back only to turn a lock on; a host's Files bookmarks go with it; its
    last Files folder does not;
  - a file keeps its own Android preferences without saying how they travel: the last crash, crash
    logs (opt-in section), trusted host keys (with the hosts), the current Wi-Fi (never sent), App
    Lock's "left at" time, and the home screen widgets' hosts (set up again on each phone).
  Export and restore now share one rule for which settings travel (`settingGoesInBackups`).
- **Evidence.** `BackupCoverageTest` 4 of 4; `HistoryBackupRobolectricTest` (one new test: six
  remembered choices and a Ping rule's count come back and show at once on a phone that starts
  fresh). On the emulator, `E2eBackupRestoreSettingsTest` (new, two runs with an uninstall between
  them), below.
- **Negative controls, each seen failing for its reason.** Dropping `put("autoRefresh", …)`:
  "servers.autoRefresh: not written into backups (as "autoRefresh"), and no reason given". The
  restore not reading it: "servers.autoRefresh: written into backups (as "autoRefresh") but never
  read back". `host_sort` made a phone-only setting: "host_sort: left out of backups, and no reason
  given". The guard's first run found three preference files it did not name (App Lock's and the
  widgets'). The restore not re-reading the counts: "and shows at once expected [0, 9, 3, false,
  1161,2222,8007, memory] but was [4, 4, 1, true, 161,22,8006, memory]", and on the emulator the
  restored phone never showed the count (`E2eBackupRestoreSettingsTest.kt:162`).

### Open alerts pause with auto refresh (2026-11-30)

- **Ask.** The maintainer's answer to what happens to a host's open alerts when its auto refresh is
  turned off: "PAUSE them". Listed and marked "Paused: auto refresh off"; no notifications,
  reminders or repeats; not counted anywhere (badges, counts, Fleet's totals, the Tasker/MCP alert
  state); back on, the next check decides (still failing: open again with at most one notification;
  passing: resolved); the history records when it was paused and resumed.
- **What.** `active_alerts` and `alert_history` get `pausedAt` and `resumedAt` (in the same 32 to 33
  upgrade as the round's other columns, `DEFAULT 0`: an upgraded alert was never paused). An alert
  is paused while `pausedAt > resumedAt`; one place says what that means (`OpenAlerts`: paused,
  muted, acknowledged, firing), and every count and list uses it.
  - Turning auto refresh off (`setAutoRefresh`) pauses that host's open alerts, withdraws their
    notifications and writes "paused" to their history, under the alert lock.
  - While paused nothing judges it (auto refresh off already skips the host's checks), and nothing
    else notifies it: turning alerts on again, unmuting it and **Ack All** leave it alone.
  - Back on, the first reading decides (`applyAlertSample`): over the threshold, `resumedAt` is set,
    the history says "reopened" and it notifies and forwards once, as a new alert does (not when it
    is acknowledged or muted); under it, it is resolved as usual. The open and resolve paths it
    shares with a new alert are now one function each (`forwardAlertOpened`, `resolveIncident`).
  - Counts: the bell's badge, the Alerts pop-up, the Active tab's count, the device alert line and
    MCP's `host_status` leave it out. Fleet's online and problem totals never counted alerts, and
    Tasker has no alert state to report.
  - Shown: a **Paused incidents** group in the pop-up and the Active tab (one shared list), each
    card saying "Paused: auto refresh off · since …" (or "Paused until this host's next check" once
    it is back on); a history card adds "Paused … · resumed …".
  - Backups carry both times; a restore pauses an open alert whose host comes back with auto
    refresh off, as turning it off on this phone would have.
- **Evidence.** `AlertPauseRobolectricTest` (new, 3 tests, each on a real Host offline incident on
  a closed loopback port through the app's own polling): pause (listed, notification withdrawn, not
  firing, not in MCP's alerts, history "paused" with the time; no notification from alerts off and
  on, unmuting or two polling rounds); back on and failing (one notification, none from the next two
  rounds, the same incident, history "reopened" with both times); back on and passing (resolved,
  both times kept, no notification). `HistoryBackupRobolectricTest` (one new test: a paused alert
  comes back paused; one on a host restored with auto refresh off pauses). `BackupCoverageTest`
  passes with the new columns. `AppDatabaseMigrationTest` on the emulator, 17 of 17, with an alert
  and its history saved before the upgrade. Full JVM suite 1,569 tests, 0 failed. On the emulator,
  `E2eAlertPauseTest` (new), below.
- **Negative controls, each seen failing for its reason.** Not pausing on turning off: all three
  "timed out: the alert pauses". No notification on reopening and no resolve: "timed out: the next
  check opens it again with a notification" and "timed out: the next check resolves it". Turning
  alerts on again notifying paused alerts: "turning alerts on again does not notify it", and not
  marking the resume: "no second notification from the checks after". Unmuting ignoring the pause:
  "nor does unmuting it". "Firing" ignoring the pause: "it is no firing alert expected 0 but was 1".
  MCP reporting paused alerts: "nor one MCP's host status reports expected [] but was
  [McpAlert(metric=Host Offline …)]". Backups without the times: "a paused alert comes back paused,
  with when expected 5000 but was 0" (and the guard: "active_alerts.pausedAt: not written into
  backups"); the restore not pausing a paused host's alert: "one on a host with auto refresh off
  pauses". The upgrade marking alerts paused (`DEFAULT 1`): "an upgraded alert was never paused
  expected [0, 0] but was [1, 0]". On the emulator, a build without the Paused group in the Active
  tab: `E2eAlertPauseTest.kt:112` timed out waiting for the paused card.
- **Ack All (release unit).** `AlertPauseRobolectricTest.ackAllLeavesAPausedAlertToItsNextCheck`
  (new): two hosts' incidents, one paused; **Ack All** acknowledges the firing one (history
  "acknowledged", notification withdrawn) and leaves the paused one unacknowledged, paused, its
  history "paused"; back on, its next check opens it again firing, with its notification. Controls,
  each seen failing: `acknowledgeAll()` without its paused filter: "Ack All leaves the paused alert
  unacknowledged"; the history and notification step picking unacknowledged alerts instead of
  firing ones: "its history still says paused expected:<[paus]ed> but was:<[acknowledg]ed>".
- **A check under way when auto refresh goes off (found by the release unit's full gate).** The
  gate's one-processor repeats failed `anOpenAlertPausesWithItsHostSendsNothingAndCountsNowhere`
  once in five: "its notification is withdrawn expected null, but was: Notification". Two causes.
  The test asserted the moment the paused row was saved, while the app withdraws the notification
  a step later (after writing the history); it now waits for the withdrawal. And a real race: every
  check read the host's auto refresh from its own copy of the host, taken when the check started,
  and never again under the alert lock, so a check already under way when auto refresh was turned
  off (a URL or TLS check, which can take seconds, a host check, or a probe) applied its reading
  after the host's alerts paused: it reopened the paused alert with a notification, or opened a new
  one on a host that raises none. **Fix.** `applyAlertSample`, which every check calls under the
  alert lock, reads the host's auto refresh there and takes no reading while it is off;
  `setAutoRefresh` saves the choice before it pauses the host's alerts under the same lock.
  `AlertPauseRobolectricTest.aCheckUnderWayWhenAutoRefreshGoesOffRaisesNothing` (new) holds a URL
  check at a loopback site until auto refresh is off, then answers HTTP 503: no alert opens, no
  notification, and the host's paused alert stays paused. **Negative control,** the app without
  the fix: "the check's HTTP 503 raises no alert on a host with auto refresh off expected null, but
  was:<kotlin.Unit>" (the alert opened). The alert, auto refresh, endpoint, host and device check
  classes (72 tests) pass, and the class passed 6 of 6 repeats on one processor (`taskset -c 0`, as the gate repeats it).

### Documentation checked against the code (final unit)

- The README, privacy and guide pages for this round were checked against the app's strings and
  code. Two corrections: the VPN guide quoted "Ping through the tunnel isn't available yet", but
  the app names the tunnel ("Ping through <tunnel> isn't available yet", and the same for
  Traceroute); and the privacy policy said Traceroute stops when you leave its screen, which only a
  host's Traceroute pop-up does. A traceroute from Network tools stops at the host, after 30 hops,
  or on Stop, and the policy now says so.
- New public documents for the next pull requests: `docs/IMPROVEMENT_BACKLOG.md` (improvements
  found but not built yet), `docs/IOS_PORT_GAPS.md` (what the iOS app needs, with the maintainer's
  answers of 2026-11-23) and `docs/EMULATOR_API36_37.md` (why device suites stay on API 35),
  which `AGENTS.md` now links where it defers API 36/37.
- Found, not changed: all six site screenshots in `docs/assets/` predate this round's theme
  changes (per-tab colours in the header dot and navigation, the host's colour in the status dot,
  copper and amber charts, and Dark as pure black). `E2eDocsScreenshotsTest` retakes them; its
  Containers shot needs a Compose project running on the Docker fixture.

## Device checks

API 35 emulator (clean install of this branch's debug build), repo SSH fixtures only. App Lock set
to a 60 s window with a throwaway test PIN. Device suites are opt-in; each ran with the arguments
shown and none was skipped.

| Check | Result |
| --- | --- |
| App Lock: Back twice, reopen inside the window | locked |
| App Lock: swipe from Recents, keep-alive on (session open, same process) | locked |
| App Lock: swipe from Recents, keep-alive off (process ended) | locked |
| App Lock: Home, return inside the window | unlocked |
| App Lock: `kill -9` in the background, reopen inside the window | unlocked (new process) |
| App Lock: rotate twice while unlocked | unlocked |
| `E2eAppLockWindowTest` (`omniterm_e2e_applock_window=yes`) | 1 of 1 passed |
| tmux 01a: a persistent host with no sessions shows its connect card with the choice | passed |
| tmux 01b: ticked on that host, connects; the host keeps the choice | passed |
| tmux 01c: after Leave, Term lists that host's own session, with the choice under New session | passed |
| tmux 01d: a second persistent host, while the first has a saved session, shows its own card, unticked | passed |
| tmux: the Open menu offers the choice under New session | passed |
| tmux: a control-mode session resumed after its host's choice was unticked is saved again as control mode | passed |
| `AppDatabaseMigrationTest`, 30 to 31 included | 15 of 15 passed |
| One Retry on a host that fails to sign in; Dismiss clears it | passed |
| Resume after a host key change: "Host Key Changed", Remove & Reconnect, trust prompt with the fingerprint, same session resumed | passed |
| Keep-alive question: asked once; Not now; rotation; Back exit and reopen with a new session | not asked again |
| Keep-alive question in Settings: Grant Permissions asks Android, the answer becomes "grant", the service notification posts; the row says "on" once both are granted; switching keep-alive off stops the service | passed |
| Leave a kept tmux session on a GPRS-delay, GSM-speed link: LEAVE, and leaving Term | 0.57 s and 0.39 s |
| `E2eTerminalStressTest` (`omniterm_e2e_terminal=yes`, 3 s leave bound; its "E2E Split Persistent" host added by hand, as no fixture step creates it) | 1 of 1 passed |

### Theme, swipe, history and editor checks (items 3, 5, 7 and 8)

Same emulator, a clean install of this branch's debug build, repo fixtures only (host names ending
in `.invalid` for editor drafts). The theme shots are 16 screens in each of the five themes, with
the phone in light mode and again in dark mode, before and after these changes.

| Check | Result |
| --- | --- |
| System bars, five themes × phone light and dark (status icons and gesture pill against the app's bar) | before: 5 of 10 wrong (dark icons on a dark bar, or light on light); after: 0 of 10 |
| Theme switched in Settings with the app open: Light to Dark and back, phone light and phone night | the bars followed all 6 switches; turning the phone to night left a Light app's icons dark |
| Terminal, the 16 ANSI colours printed by the lab host, Solarized Dark | all 16 text colours; 14 exact, 0 and 8 (the background's own colours) lifted by the legibility guard; 15 of 16 background blocks exact |
| Terminal, High Contrast Dark ("App theme") | every text colour from its own table; blocks keep xterm's |
| Terminal, Dark ("App theme") | xterm's colours, unchanged |
| History of an offline fixture host, 627 seeded rows, phone in India time, opened from its Servers card (⋮ → History) | 7 days (the default), 1 day and 30 days: every stretch and every gap drawn where the stored rows put it, within the line's width; cut in UTC, the 1-day chart's first stretch would sit 12 px off |
| The same chart after the gridline change, Dark and Light | still matches |
| Swiping: Fleet Dashboard, left three times, right once | Broadcast, Schedules, Monitor Overview, back to Fleet Schedules |
| Swiping back from Containers' first tab | Files' last tab, Transfers |
| Swiping on Term | stays on Term (app swipes are off on the terminal) |
| `E2eAppSurfaceStressTest` (`omniterm_e2e_surfaces=yes`, `omniterm_e2e_sftp_home`) | 1 of 1 passed |
| `E2eFleetTagsTest` (`omniterm_e2e_fleet_tags=yes`, `host`) | 1 of 1 passed |
| New host: port 70000, straight to Advanced, Save | refused; Connection opened with "SSH port: Must be 1-65535", tabs marked, no save-without-testing question |
| New host: Test from Connection, Credentials and Advanced | each tested the host and port as typed |
| New host: Cancel; Back or a tap outside | Cancel closes at once; Back or a tap outside closes an untouched editor, and asks for a changed one (Cancel keeps it, Discard closes it, nothing saved) |
| New host filled Advanced, then Credentials, then Connection, and saved | saved with every tab's values |
| Editing a host, every tab | Cancel, Test and Update Server; no Next |
| Tunnel editors | WireGuard and Tailscale: Cancel, Save. Nebula: Test off with no config. Cloudflare Access: Test's result above the buttons; Back asks |
| Marked tab names | one line, the marker after the name (before the follow-up: "Connectio" over "n") |
| Frames drawn in 5 s with the editor still, two tabs marked | 28 (20 with none marked: the cursor) |
| Not run | `E2eNebulaTunnelTest` and `E2eCloudflareAccessTunnelTest`: their fixtures are stopped, and Access needs a fixture library build; their Test buttons keep the tags they use |

### Tunnel, ping and Term checks (items 4 and 2, and Unit A's leftovers)

Same emulator, a clean install of this branch's debug build with the Access fixture's tunnel
library, repo fixtures only. Screens kept are named in brackets. The device suites save screens,
so each turns OmniTerm's screenshot block off for its run and back on after; a picture is taken
once the display shows the frame (before that, one host-list picture showed the screen just left).

| Check | Result |
| --- | --- |
| `E2eVpnTunnelTest` (`omniterm_e2e_vpn=yes`, `wg_client_key`, `wg_server_pub`, `user`, `pass`) | 1 of 1 passed: badge through WireGuard, its Ping refused; on the Wi-Fi it is not needed on, no badge and Ping runs; off that list, refused again (`vpn-*`) |
| `E2eTailscaleTunnelTest` (`omniterm_e2e_tailscale=yes`, `ts_key`, `ts_behind`, `user`, `pass`) | 1 of 1 passed: badge through Headscale; a host whose tunnel is not signed in reads "Offline (tunnel down)" with the reason, and its Ping is refused (`tailscale-*`) |
| `E2eNebulaTunnelTest` (`omniterm_e2e_nebula=yes`, `nebula_config`, `user`, `pass`) | 1 of 1 passed: badge through Nebula; none on the Wi-Fi it is not needed on (`nebula-*`) |
| `E2eCloudflareAccessTunnelTest` (`omniterm_e2e_access=yes`, `access_config`, `access_ca`, `user`, `pass`) | 1 of 1 passed: badge through Access; none on the Wi-Fi it is not needed on (`access-*`) |
| `E2ePingCountsTest` (`omniterm_e2e_ping=yes`) | 1 of 1 passed: the Ping tab, a host's Ping and a ping check each with an invalid count, 3 and 0 (a check refuses 0 with the reason) (`ping-tab-*`, `host-ping-*`, `alert-ping-*`) |
| A ping until stopped, then: the Ping tab left; the app in the background; the host pop-up closed; the app in the background | no `ping` process on the phone after 130, 41, 255 and 33 ms |
| `E2eTermHostErrorsTest` (`omniterm_e2e_term_hosts=yes`, `user`, `pass`) | 1 of 1 passed: the words tick the control-mode box; B's failed connect stays with B; offline C's shows on C's card; the split pane's PICK offers the choice for each tmux host (`term-*`) |
| `AppDatabaseMigrationTest` (no arguments) | 16 of 16 passed; without the 31 to 32 migration, the version 32 test failed ("A migration from 31 to 32 was required but not found") |
| Not run | rotation during a ping |

Found on the way, not changed here: on the Wi-Fi a tunnel is not needed on, a host the suite then
reached directly still showed its last check's result through the tunnel ("Offline", or "outside
this tunnel's AllowedIPs") until its next check: saving the Wi-Fi list does not check its hosts
again. Monitor's live memory gauge and chart are drawn in the warning
colour at any level (amber at 30%); history no longer is. A black background (`ESC[40m`) is stored
as the same value the terminal uses for "no background", so it draws as the theme's background:
Solarized shows base03 instead of base02, and a light terminal would show white.

### Unit C2 device checks

API 35 emulator (`omniterm-api35`, emulator 37.2.12), a clean install of this branch's debug build
(both packages uninstalled first), repo fixtures only: the SSH fleet (`up`), the SNMP device
(`snmp`, rebuilt with "public") and the Proxmox VE fake (`proxmox`). Each suite ran through
`./scripts/test-hosts.sh suite` with the arguments shown. The screenshots taken are kept outside
the repository.

| Check | Result |
| --- | --- |
| `E2eHostScanDiscoveryTest` (`omniterm_e2e_discovery=yes`) | 1 of 1 passed. Its first run failed for the app: with the advanced options open, Scan sat below the screen with nothing to scroll (fixed above) |
| Host Scan on the emulator's Wi-Fi (10.0.2.16/24) | scanned 10.0.2.0/24, 254 addresses; found 4 devices |
| 10.0.2.2 (the fixtures' machine), ports SNMP 1161, SSH 2201, Proxmox VE 8006 | SNMP v2c (name "omniterm-snmp-fixture", the fixture's description), SNMP v3 with engine ID 80001f8880… "Net-SNMP (enterprise 8072)", SSH :2201, Proxmox VE :8006 |
| 0 pings per address | refused with "A scan has to finish…", Scan disabled |
| Cancel during a scan | stopped at once: "Cancelled after 1 of 254 addresses on 10.0.2.0/24: 1 device found." |
| Add as SNMP device | the Add dialog filled in (name, 10.0.2.2, 1161, v2c, the community hidden); nothing saved until Save; saved, it was polled with "public" and read the fixture's name; removed again |
| Add as Proxmox VE server | its Add dialog filled in (10.0.2.2, 8006); Cancel saved nothing |
| SNMP devices › Find devices | opened Network › Host Scan |
| `E2eLabHostProvisioner#provisionLabHost` (`omniterm_e2e_provision_host=yes`, `host`, `port`, `user`, `pass`) and `#trustLabHostKey` (`omniterm_e2e_trust_host=yes`) | 1 of 1 each |
| `E2eSnmpDevicesTest` (`omniterm_e2e_snmp=yes`, `snmp_community`, `snmp_pass`) | 1 of 1 passed, with "public" added to the fixture |
| `E2eVpnTunnelTest` (`omniterm_e2e_vpn=yes`, `wg_client_key`, `wg_server_pub`, `user`, `pass`) | 1 of 1 passed on its third run (the two suite fixes above): bookmark badge, silent peer ("is not answering… has not replied since the tunnel started"), the Wi-Fi list saved, the Wi-Fi left and rejoined, each checked again without a refresh |
| `E2eProxmoxTest` (`omniterm_e2e_proxmox=yes`, `pve_token`, `pve_audit_token`, `pve_fingerprint`) | 3 run and passed; 1 skipped by its own opt-in (`omniterm_e2e_proxmox_tailnet`) |
| `E2eAppSurfaceStressTest` (`omniterm_e2e_surfaces=yes`, `omniterm_e2e_sftp_home`) | 1 of 1 passed |
| `E2eLevelColoursTest` (`omniterm_e2e_colours=yes`), new: Light theme, the lab host | 1 of 1 passed: memory at 20 to 23 % drawn green (the gauge pixel matches its own reading's level), SNMP's selected "v2c" chip Light's light cyan; Settings' sliders shown |
| Its negative controls (the app built with the old colours) | memory always amber: "memory at 20 %: gauge (0.53, 0.36, 0.0), its level's colour (0.0, 0.45, 0.23)"; Light without its own secondary container: "selected chip (0.91, 0.87, 0.97)", the lavender |
| Not shown on a device | a network wider than /24 and the VPN and mobile-data exclusions (the emulator's Wi-Fi is a /24; `LanNetworkTest` covers them); an SNMP v3-only device (the fixture answers both) |

### Dependency update checks (the automated PRs)

The API 35 emulator (emulator 37.2.12), a clean install of this branch's debug build with the
updates above, repo fixtures only, the lab host seeded by `E2eLabHostProvisioner`.

| Check | Result |
| --- | --- |
| `E2eAppLockWindowTest` (`omniterm_e2e_applock_window=yes`), for biometric and lifecycle | 1 of 1 passed |
| `E2eAppSurfaceStressTest` (`omniterm_e2e_surfaces=yes`, `omniterm_e2e_sftp_home`), for Kotlin 2.4.21's Compose compiler | 1 of 1 passed |
| Swiping: Fleet Dashboard, left three times, right once | Broadcast, Schedules, Monitor Overview, back to Fleet Schedules |
| Swiping back from Containers' first tab | Files' last tab, Transfers |
| Swiping on Term | stays on Term |
| Camera or QR scan screen | none exists: no screen or module uses CameraX |

The same checks after the BOM commit (Compose 1.13.0, compileSdk 37.1), clean install again:

| Check | Result |
| --- | --- |
| `E2eAppSurfaceStressTest` (`omniterm_e2e_surfaces=yes`, `omniterm_e2e_sftp_home`) | 1 of 1 passed |
| `E2eAppLockWindowTest` (`omniterm_e2e_applock_window=yes`) | 1 of 1 passed |
| The three swipe checks above | the same results |

### Newer emulator (the maintainer's ask)

The newest stable emulator, 37.3.10 (2026-11-19), was installed beside the gate's SDK and booted
API 35, 36.1 and 37.0 for five minutes each. API 35 is clean: system_server never restarted and the
app installed and opened. API 36.1 and 37.0 still crash-loop as on 37.1.11: surfaceflinger aborts on
`hasReadColorBufferDma`, system_server restarts every 15 to 20 seconds, 19 to 24 crashes per boot,
in all six boots. The gate's 37.2.12 does the same on both. So API 36/37 suites stay deferred and
`AGENTS.md` now says to retest when 37.4.x reaches stable. CI stays on API 29. The check, with its
versions and per-boot results, is in `docs/EMULATOR_API36_37.md`.

### Shares through tunnels (C3) device checks

API 35 emulator, its own AVD (`c3v-api35`) as `emulator-5554`, a clean install of the fix round
with C4 and C5 merged, 2026-11-30. Fixtures rebuilt first, in the handover's order: `rebuild
shares` (now on the internal network too), `rebuild wireguard` (its server key unchanged; from
inside it `nc -z 10.77.0.1` answers on 21, 445, 8080 and 21100), and `nebula` (its Go tests pass,
`nebulalab` rebuilt, the node forwarding the share ports). Each suite ran alone through
`./scripts/test-hosts.sh suite`. Pictures: `unitC3-2026-11-24/device-2026-11-30` in the internal
validation folder.

| Check | Result |
| --- | --- |
| `E2eShareTunnelTest#sharesBehindAWireGuardTunnelAreReachedOnlyThroughIt` (`omniterm_e2e_share_tunnels=yes wg_client_key wg_server_pub user pass network_host`) | 1 of 1, 74 s, before and after the card fix below: SMB, FTP and WebDAV at `shares.lab.vpn` and SFTP at `internal-a.lab.vpn` online through the tunnel, badge on card and header, `fixture.txt` listed; active FTP refused; the broken tunnel's share "Offline (tunnel down)" and never reached directly; direct on the listed Wi-Fi; back through the tunnel off it; delete refused naming the share |
| Its pictures, first run | the stranded share's card showed no name at all: "Offline (tunnel down)" and the badge took the room the four buttons leave (`wireguard-before-card-fix/share-tunnel-down`). Fixed below; the second run's pictures show the names (`wireguard/`) |
| `E2eShareTunnelTest#sharesBehindATailnetAreReachedOnlyThroughIt` (`omniterm_e2e_share_tailscale=yes ts_key shares_behind user pass`) | 1 of 1, 21 s. Its first run failed in 6 s for the fixture: the disposable phone key had expired ("The control server refused this device: authkey expired"); `./scripts/test-hosts.sh tailnet-phone` made a new one |
| `E2eShareTunnelTest#sharesBehindANebulaNodeAreReachedOnlyThroughIt` (`omniterm_e2e_share_nebula=yes nebula_config user pass`) | 1 of 1, 11 s: SMB, FTP, WebDAV and SFTP at 10.88.0.3 through Nebula, listings shown |
| `AppDatabaseMigrationTest` (the combined 32 to 33) | 17 of 17. Control, the migration without the shares' `tunnelHost`: "Migration didn't properly handle: network_shares" |
| `E2eVpnTunnelTest` (`omniterm_e2e_vpn=yes wg_client_key wg_server_pub user pass`) | 1 of 1, 111 s |
| `E2eNebulaTunnelTest` (`omniterm_e2e_nebula=yes nebula_config user pass`) | 1 of 1, 48 s |
| `E2eCloudflareAccessTunnelTest` (`omniterm_e2e_access=yes access_config access_ca user pass`) | 1 of 1, 129 s, on the Access fixture library its README describes (`build-tunnel.sh --access-fixture`); on the normal build it stops at once, as it must, because the test seam is not there (`NoSuchMethodException … cloudflareFixture`). The normal app was rebuilt after it; `check-tunnel-seam.py --built` finds no seam |
| `E2eTailscaleTunnelTest` (`omniterm_e2e_tailscale=yes ts_key ts_behind user pass`) | 1 of 1, 26 s |

**Share card name (fixed here).** A share card's header row held the name, the status dot and
label, and the tunnel badge beside four 48 dp buttons, which leaves about 120 dp on a phone. The
name is the only text that can shrink, so it shrank first: "E2…" beside "Available" and the
badge, and nothing at all beside "Offline (tunnel down)". The name now has its own line with the
badge; the dot and status go on the next, then the address as before.
`ShareTunnelEditorRobolectricTest.aShareCardShowsItsNameAndStatusInFullBesideTheBadge` (new, at
a 411 dp phone width with real text measuring) checks that the name and the status of a share with
the badge and of one whose tunnel is down are not cut. Control, the old row with a test tag on the
name: "share.name.11 is cut short: "media library" ends at 44.0 of 44px" (beside "Available" and
the badge), and with a short name, "share.name.12 is cut short: "photos" ends at 10.0 of 2px"
(beside "Offline (tunnel down)").

### Unit C4 device checks

API 35 emulator, its own AVD (`c3v-api35`, Pixel 6, 1080 × 2400) as `emulator-5554`, emulator 37.2.12,
software rendering (SwiftShader); a clean install of each build. Recordings and screenshots:
`unitC4-2026-11-29/swipe` and `sort` in the internal validation folder.

| Check | Result |
| --- | --- |
| `E2eHostSortTest` (`omniterm_e2e_sort=yes`, `host`, `port`, `user`, `pass`, `second_port`, `third_port=2206`), new | 1 of 1 passed: three fixture hosts with readings and one at a closed port; the sort menu shows both new choices in its own style; CPU use put 37 %, 30 %, 20 % in that order, memory use its own order, the host without a reading last, in Light and Dark; the choice saved as `host_sort` |
| Its first run | failed for the test, not the app: it looked for the cards on screen, and the fourth is below the fold of the lazy list; it now reads the list's own order |
| Swipes and taps, recorded with `screenrecord`, before (main's build) and after, the same script: Fleet's three tabs and on into Monitor, back, two tab taps, then Files' four tabs and a slow partial drag | before: each swipe switches in one frame, the line under the tabs jumps. After: the page follows the finger, the line moves with it centred under the tabs, the release settles, past Fleet's last tab Monitor slides in, a short slow drag slides back, a tab two away fades through |
| Frame statistics for that script (`dumpsys gfxinfo`, relative only: on software rendering every build misses most 16 ms frames) | before, 2 runs: 269 and 277 frames, median 53 ms, 90th percentile 65 to 73 ms, 99th 121 to 125 ms. After, 3 runs: 345 to 354 frames (the motion is drawn now), median 53 to 57 ms, 90th 69 to 73 ms, 99th 105 to 150 ms. Page changes cost no more per frame than before |
| The first swipe after a fresh start, 7 tries with `input swipe` | 5 moved, 2 slid back. A build logging the gesture showed why: while the app composed the next page for the first time, `input swipe` delivered only 2 moves, 120 ms apart, and its release 250 px further on, so the swipe had no speed and was under half the way. Real touch input arrives batched with its history and is not affected. Not shown on a physical phone |
| Right to left on the phone | not shown: Android's "force right-to-left" did not apply on this image without a restart of the system; the unit tests above cover it |

### Backup and restore device check (2026-11-30)

API 35 emulator, my own AVD `c3v-api35` on `emulator-5554`. Screenshots:
`unitC5-2026-11-29/backup` in the internal validation folder (`backup-made-*` before the backup,
`backup-restored-*` after the restore).

| Check | Result |
| --- | --- |
| `E2eBackupRestoreSettingsTest#makeABackupWithTheSettingsChanged` (`omniterm_e2e_backup_settings=make`), on a clean install | passed: a host with control mode ticked and Auto refresh off, its tmux session in control mode, a share through a WireGuard tunnel at 10.77.0.20, a Ping rule of 5 pings, ping counts 0 (until stopped) and 9, Host Scan 3 pings with SNMP off and ports 1161, 2222 and 8007, Memory sort, the keep-alive question answered; each shown on its screen, then an encrypted backup written |
| The backup copied off, the app uninstalled and installed again, the backup copied back | 2,023 bytes, the new install had no hosts and none of the settings |
| `#restoreItOnACleanInstallAndSeeEachSettingBack` (`omniterm_e2e_backup_settings=check`) | passed: the restore brought each back, in the database and on the same six screens (sort menu with Memory ticked, the sync mark crossed out, "Attach in control mode" ticked, Ping count 0, Host Scan's fields, the rule's 5, the share's tunnel chip and address) |
| The same restore on a build without the re-read | failed: the restored phone did not show the counts within 15 s |
| Not on a device | the keep-alive answer and the session's control mode are checked in the database only (no screen shows them without a live session) |

### Alert pause device check (2026-11-30)

API 35 emulator, my own AVD `c3v-api35` on `emulator-5554`, a clean install of this branch's
debug build, repo fixtures only. Screenshots: `unitC5-2026-11-29/alert-pause` in the internal
validation folder.

| Check | Result |
| --- | --- |
| `E2eAlertPauseTest` (new; `omniterm_e2e_alert_pause=yes host port user pass second_port`) | 1 of 1 passed, twice. Two lab hosts with a Memory Usage rule at 0 % (always over): both alerts open and notify. Auto refresh turned off on one from its ⋮ menu: its alert pauses and its notification goes; over 3 polling rounds at 5 s it never notifies again and stays paused while the other's notification stays. The Active tab says "Active (1)", lists the other alert and, under **Paused incidents**, this one with "Paused: auto refresh off · since …"; the bell's badge says 1 (`1-paused-alert-light`, `-dark`, `2-bell-counts-one-light`). Back on: the next check opens the same incident again with a notification, "Active (2)" (`3-open-again-light`); History shows it "REOPENED" with "Paused … · resumed …" (`4-history-paused-resumed-light`) |
| The first run's pictures | the phone's heads-up banner of the withdrawn notification still covered the top (Android's banner lags the cancel; the app's own notification list no longer had it); the pictures are now taken after the polling rounds |
| A build without the Paused group | failed at `E2eAlertPauseTest.kt:112`: the paused card never showed |
| `AppDatabaseMigrationTest` | 17 of 17; with the upgrade marking alerts paused, the 33 test failed "an upgraded alert was never paused" |

### Unit C5 device checks

API 35 emulator, my own AVD `c3v-api35` on `emulator-5554` (the shared `omniterm-api35` was left
alone), a clean install of this branch's debug build, repo fixtures only. Screenshots:
`unitC5-2026-11-29/auto-refresh` in the internal validation folder.

| Check | Result |
| --- | --- |
| `E2eAutoRefreshTest` (new; `omniterm_e2e_autorefresh=yes host port user pass second_port`) | 1 of 1 passed, twice (the first run's pictures had the emulator's "Pixel Launcher isn't responding" dialog over them; dismissed and run again). Polling at 5 s |
| Before | three hosts on: the down host (port 2298) shows "Automatic SSH check failed", Offline 1 (`1-all-on-down-shows-errors-light`) |
| Turned off from the ⋮ menu, two hosts | sync mark crossed out on both, plain on the third (TalkBack "Auto refresh off" / "Auto refresh on" asserted); the down host's card: grey dot, "Auto refresh off · Not checked yet", SSH, PING, REFRESH, no error; Offline 0; the online one keeps its last reading with "Auto refresh off · Last seen just now" (`2-two-off-indicators-light`, `-dark`) |
| Four polling rounds | the checked host got a new reading; the paused host none; neither was ever "connecting"; no error shown (`3-after-4-rounds-light`) |
| Host bar on Monitor | the crossed-out mark, "Auto refresh off" (`4-host-bar-off-light`) |
| Open Terminal Console from its menu | connected (`5-connected-by-hand-light`) |
| Turned on again | a new reading at once; plain mark (`6-on-again-light`) |
| `AppDatabaseMigrationTest` | 17 of 17; with the control above, 1 failed for its reason |
| Not shown on a device | a schedule's or alert's "skipped" lines (JVM only); a terminal dropping by itself (JVM only) |

### Release device sweep (2026-11-30)

API 35 emulator (own AVD `c3v-api35`, `emulator-5554`), clean installs of the debug build, repository
fixtures only (`./scripts/test-hosts.sh verify` passed, nothing rebuilt), each suite through
`./scripts/test-hosts.sh suite`. The suites ran on `ffedd63`; backup, Access and the normal rebuild
on the merge with the vulnerability scans (`a99af73`), which changes no app code. 42 tests run, 42
passed, none failed; one skipped by its opt-in and then run on its own. The first-handshake fix
(above, under the dependency updates) changed how every tunnel dials, so the tunnel suites it
touches ran again on it, as the last rows say.

| Install | Suite (arguments) | Result |
| --- | --- | --- |
| clean, no lab host | `E2eHostSortTest` (`omniterm_e2e_sort=yes host port user pass second_port third_port=2206`) | 1 of 1, 13 s |
| clean, no lab host | `E2eAlertPauseTest` (`omniterm_e2e_alert_pause=yes host port user pass second_port`) | 1 of 1, 37 s |
| clean, no lab host | `E2eAutoRefreshTest` (`omniterm_e2e_autorefresh=yes host port user pass second_port`) | 1 of 1, 47 s |
| clean, no lab host | `data.AppDatabaseMigrationTest` | 17 of 17, 7 s |
| clean, lab host provisioned and trusted | `E2eFleetTagsTest` (`omniterm_e2e_fleet_tags=yes host`) | 1 of 1, 16 s |
| same, plus the persistent split host | `E2eAppSurfaceStressTest` (`omniterm_e2e_surfaces=yes omniterm_e2e_sftp_home`) | 1 of 1, 17 s |
| same | `E2eAppLockWindowTest` (`omniterm_e2e_applock_window=yes`) | 1 of 1, 92 s |
| same | `E2eTerminalStressTest` (`omniterm_e2e_terminal=yes`) | 1 of 1, 79 s |
| same | `E2ePingCountsTest` (`omniterm_e2e_ping=yes`) | 1 of 1, 39 s |
| same | `E2eTermHostErrorsTest` (`omniterm_e2e_term_hosts=yes user pass`) | 1 of 1, 26 s |
| same | `E2eHostScanDiscoveryTest` (`omniterm_e2e_discovery=yes`) | 1 of 1, 25 s |
| same | `E2eSnmpDevicesTest` (`omniterm_e2e_snmp=yes snmp_community snmp_pass`) | 1 of 1, 34 s |
| same | `E2eProxmoxTest` (`omniterm_e2e_proxmox=yes pve_token pve_audit_token pve_fingerprint`) | 3 of 3; 1 skipped by its opt-in |
| same | `E2eProxmoxTest#aServerBehindATailnetIsReadThroughItAndNeverDirectly` (`omniterm_e2e_proxmox=yes omniterm_e2e_proxmox_tailnet=yes pve_token pve_fingerprint ts_key pve_behind`) | 1 of 1 |
| same | `E2eLevelColoursTest` (`omniterm_e2e_colours=yes`) | 1 of 1, 10 s |
| same | `E2eVpnTunnelTest` (`omniterm_e2e_vpn=yes wg_client_key wg_server_pub user pass`) | 1 of 1, 127 s, then 1 of 1 on the fix (218 s) |
| same | `E2eTailscaleTunnelTest` (`omniterm_e2e_tailscale=yes ts_key ts_behind user pass`) | 1 of 1, 27 s (Tailscale 1.104.7), then 1 of 1 on the fix |
| same | `E2eNebulaTunnelTest` (`omniterm_e2e_nebula=yes nebula_config user pass`) | 1 of 1, 63 s |
| same | `E2eShareTunnelTest#sharesBehindAWireGuardTunnelAreReachedOnlyThroughIt` (`omniterm_e2e_share_tunnels=yes wg_client_key wg_server_pub user pass network_host`) | 1 of 1, 75 s, then 5 of 5 on the fix (134 s) |
| same | `E2eShareTunnelTest#sharesBehindATailnetAreReachedOnlyThroughIt` (`omniterm_e2e_share_tailscale=yes ts_key shares_behind user pass`) | 1 of 1, 22 s, then 5 of 5 on the first-handshake fix with no wait in the test |
| same | `E2eShareTunnelTest#sharesBehindANebulaNodeAreReachedOnlyThroughIt` (`omniterm_e2e_share_nebula=yes nebula_config user pass`) | 1 of 1, 12 s, then 5 of 5 on the fix |
| clean | `E2eBackupRestoreSettingsTest#makeABackupWithTheSettingsChanged` (`omniterm_e2e_backup_settings=make`), the backup copied off, a clean install, copied back, then `#restoreItOnACleanInstallAndSeeEachSettingBack` (`=check`) | 1 of 1 and 1 of 1, 16 s and 14 s |
| clean, Access fixture library (`build-tunnel.sh --access-fixture`), lab hosts | `E2eCloudflareAccessTunnelTest` (`omniterm_e2e_access=yes access_config access_ca user pass`) | 1 of 1, 130 s; then the normal app rebuilt and `check-tunnel-seam.py --built`: 7 files free of the seam |

The first pass (on `8cf7b95`, with Tailscale 1.106.1) had seven failures. Two were the Tailscale
regression (`E2eTailscaleTunnelTest`, and the tailnet share case's run). Five came from the sweep's
setup and one-offs. `E2eFleetTagsTest`, `E2eHostSortTest`, `E2eAlertPauseTest` and
`E2eAutoRefreshTest` met a second row with the lab host's address, and the app refused the
duplicate, as it should: the sweep's copied persistent host for the first, the provisioned lab host
for the other three. Hence the installs above. `E2eHostScanDiscoveryTest` once lost window focus
(Espresso found no focused root when it closed the keyboard) and passed on the next run.

## CI vulnerability scans (2026-11-30)

The maintainer: "make sure these are part of ci vulnerability scans in git so other maintainers prs get
this caught". govulncheck found GO-2026-6865 (a panic on two-block frames in
github.com/klauspost/compress 1.20.1, reachable through Tailscale's control client) after main and
the release had it. Every pull request now checks everything the app ships, not only what it changes.

- **Why it was missed.** GitHub's advisory database has it as GHSA-fpmh-frq8-7rj8, rated **high**,
  but under the package `github.com/klauspost/compress/zstd`, and `check-dependency-advisories.py`
  asked only about the modules in `tunnel/go.mod`. It now also asks about each package the shipped
  library compiles in (`go list -deps`, the Android build with its tags: 444 Go names instead of 78)
  and fails on unrated advisories as well (`unknown`, which the Go database's entries are); low ones
  warn. The script ran only in the local gate, and Dependency review sees only changed dependencies.
- **govulncheck** (golang.org/x/vuln 1.10.0, pinned in the new tools module `tunnel/tools/go.mod`,
  which Dependabot keeps current) runs on `./omnitunnel` for `android/arm64`, no cgo, with the
  library's build tags (`scripts/check-go-vulnerabilities.py`). It fails only on code the library can
  call and prints the ID, the module, the fixed version and how to raise it.
- **Where.** Both run in **Review dependency changes** (`dependency-review.yml`, already required,
  run on every PR with no path filter); the advisory check on both release graphs runs in **Validate
  release SBOM generation** (already required, which builds them). No required check changes. The
  same workflow runs weekly on main (Monday 02:23 UTC) and by hand, with main's release Maven graph
  from GitHub's SPDX export of the dependency graph. Permissions stay `contents: read`; `GH_TOKEN` is
  the job's token, read by `gh` only. `scripts/test-workflow-guards.sh` fails if a scan leaves either
  job, gains a condition, or runs before the Go toolchain; PR Check's change filter now includes
  `dependency-review.yml` and `codeql.yml`, so that guard runs when they change.
- **Release (maintainer, 2026-11-30: "make the release runs run the scans before it published a release
  as part of this pr").** `android-release.yml` has a new first job, **Scan for known
  vulnerabilities**, on the exact commit the run would publish (`BUILD_SHA`, now set for the whole
  workflow): govulncheck, then both release Maven graphs (`scripts/generate-release-sboms.sh`, the
  Gradle configurations and init script the release's own SBOMs use, now shared with PR Check's SBOM
  job), and the advisory check over them, the Go modules and packages and the Actions. It has the
  release job's own `if`, so the main prerelease, a tag and a dispatch (dry run included) all run it;
  `contents: read`, no environment, no secrets. The build job `needs:` it, so a finding stops the run
  before the build job asks for its environment (production's approval), decodes a secret or uploads
  anything. The Maven graphs are built in the scan job, not taken from the release job's SBOMs,
  because that job only builds them after it holds the environment and its secrets. The release
  workflow first runs on GitHub after this merges, as the next `main` prerelease.
- **Exceptions.** `.github/vulnerability-exceptions.toml`, empty, read by both checks
  (`scripts/vulnerability_checks.py`). Each entry has an ID, reason, reachability, impact, fixed
  version, added and expiry dates and its approver; an expired or incomplete one fails, one within 7
  days warns, and every suppressed finding is still printed. AI agents may add one under the
  maintainer's delegation (no working fix, at most 30 days, one renewal, a backlog row, listed in the
  PR body; `AI_FIRST_DEVELOPMENT.md`); CODEOWNERS makes a code maintainer the file's required reviewer.

| Check | Result |
| --- | --- |
| govulncheck, main's `tunnel/` (tailscale.com 1.104.7, compress 1.20.1), scratch copy | failed: GO-2026-6865, compress v1.20.1, fixed in v1.20.2 |
| the same with compress 1.20.2 (`go get`, `go mod tidy`) | passed: none reachable |
| advisory check, the same two sets (`--go-mod --go-package --actions`) | failed: GHSA-fpmh-frq8-7rj8 (high) on `compress/zstd@1.20.1`; then passed |
| this branch's own `tunnel/` | both passed |
| exception for GHSA-fpmh-frq8-7rj8: current / expired / another ID / agent's for 31 days / 4 days left | passed with "suppressed by exception ..., expires ..." / failed / failed / failed / passed with a warning |
| `test-vulnerability-checks.py`, `test-check-dependency-advisories.py`, `test-check-go-vulnerabilities.py` | passed; each of 10 rules removed from a copy of the scripts made them fail |
| `test-workflow-guards.sh` | passed; its 5 new broken copies fail for their reasons |
| govulncheck step (build govulncheck, then scan) | 4 to 8 s with a warm module cache; 49 s with empty module and build caches, as on a CI runner |
| release scan's commands, on a copy of this commit with main's `tunnel/go.mod` and `go.sum` and the release SBOMs | govulncheck failed on GO-2026-6865; the advisory check failed on GHSA-fpmh-frq8-7rj8 (210 Maven, 443 Go, 13 Actions) |
| the same on this branch's `tunnel/`, with the release SBOMs the release unit built (read, not changed) | both passed: none reachable; no advisory (210 Maven, 444 Go, 13 Actions) |
| `generate-release-sboms.sh` with a stand-in `gradlew` (no Gradle: the machine lock was held) | passed: placeholder settings and a throwaway keystore (mode 600) given to each build, both baselines checked, each SBOM kept, the keystore removed |
| `test-workflow-guards.sh`, release rules | passed; 7 broken copies fail: scan missing, publishing not waiting for it, scan after an upload, a tag push skipping the job, a condition on govulncheck, the job holding an environment, the Maven graphs left out |
| release scan job's steps | govulncheck 2 to 8 s warm (49 s cold); advisory check 9 s; SBOMs 73 s and Gradle setup 15 s on a GitHub runner (PR Check's SBOM job, 2026-11-30); about 3 minutes in all before the build job starts |

# Kotlin Multiplatform, phase 1 — 2026-11-09

Scope: the shared Kotlin module and an iOS app that builds and tests on CI, the first step of
OmniTerm on iOS (decision: `docs/adr/0004-kotlin-multiplatform-for-ios.md`). This branch starts
from main 06474d5. New features land first on `kotlin-automation` (PR #138); this branch merges
main as they do. Independent review and merge remain the user's responsibility.

- `shared/`: a Kotlin Multiplatform module for Android and iOS (`iosArm64`,
  `iosSimulatorArm64`), building the dynamic `OmniTermShared` framework.
- Pure logic moved to `shared/src/commonMain` under its old package, so app imports are unchanged:
  `HealthScoring`, `SshConfig`, `RefreshOutcome`, `RemoteModels`, `HostTools`.
  - `HostTool`'s PATH and time bounds moved to a new shared `HostShell` object; `RemoteCommands`
    points at it, so there is still one copy.
  - `SshConfig`'s JVM-only `putIfAbsent` became `getOrPut` (first value wins, as before).
- Their tests moved to `shared/src/commonTest` on `kotlin.test`. The JVM run is
  `:shared:testAndroidHostTest`; the iOS run is `:shared:iosSimulatorArm64Test` (macOS only).
  Kotlin/Native refuses a comma in a backtick test name, so `RefreshOutcomeTest` uses camelCase.
- Compose Multiplatform 1.12.2 and the Compose compiler apply to the iOS source set only. The
  Android app's dependencies are unchanged.
- `iosApp/`: an XcodeGen project (iOS 17, Swift 6) for a SwiftUI app hosting a shared Compose
  screen that says the iOS app is in development, a privacy manifest, and an XCTest suite that calls
  the shared ssh_config parser from Swift and loads the screen.
- CI:
  - New `iOS Check` workflow on macOS: shared tests on the simulator, then `xcodebuild test` on the
    newest iPhone simulator. Actions pinned to the Android workflows' commits; XcodeGen 2.46.0
    checked against its SHA-256.
  - `:shared:testAndroidHostTest` added to PR Check, the debug and release workflows, the
    main-branch gate (`scripts/ci-gradle-gate.sh` and its test) and `scripts/local-pr-check.sh`.
  - `shared/` added to the PR Check and CodeQL change detectors, with a detector test that fails
    without it.
- Dependency verification: the refresh resolves the shared module and its iOS libraries. The
  macOS Kotlin/Native prebuilt, which only a Mac downloads, has hand-added checksums from Maven
  Central (its SHA-1 matches Maven Central's published one).
- Dependency updates the gate requires, the same versions `kotlin-automation` took in 82702ea: AGP
  9.5.1, Gradle 9.9.0, biometric 1.4.0-beta01, mockk 1.14.12, Roborazzi 1.78.0, UI Automator
  2.4.1, setup-java 6.2.0, codeql-action 4.39.3. Kotlin stays at 2.4.0 (CodeQL lists up to 2.4.20;
  Dependabot would propose 2.4.21); the hold now names `org.jetbrains.kotlin.multiplatform` too.

## Validation

- On this Linux host: `:shared:compileAndroidMain`, `:shared:compileKotlinIosArm64`,
  `:shared:compileKotlinIosSimulatorArm64` and `:shared:compileTestKotlinIosSimulatorArm64`
  pass; linking and running iOS tests need macOS, so CI does those.
- `:shared:testAndroidHostTest`: HealthScoringTest 4, RefreshOutcomeTest 9, SshConfigParserTest 4,
  all passed.
- `scripts/test-change-detectors.sh`: 29 checks passed; the shared case fails with `shared/`
  removed. `scripts/test-ci-gradle-gate.sh` passed. Actions allowlist: every action allowed.
- `./scripts/local-pr-check.sh --full` passed on this tree: unit tests with the shared JVM run,
  lint, strict dependency verification, no advisories or outstanding updates, secret scan, the API
  35 device matrix (15 tests), and CodeQL 2.27.4 with no alerts (75,852 lines).
- iOS Check on macOS: pending until the branch is pushed.

## Next on this branch

1. Merge main as `kotlin-automation` features land.
2. More pure logic into `commonMain` (the remote parsers need `String.format` and UTF-16LE
   encoding replaced first).
3. The Go network core behind `SshTransport` on Android, then iOS adapters (Keychain,
   notifications, background limits) with a warning wherever Apple does not allow a feature.

Before an authorized merge, consolidate this tracker into the private handover and remove it from
the merge tree.

## Automation (Ansible playbooks + Terraform configs) — 2026-12-11 late

Branch `automation-tabs` @ `3f305f3` (base `8d336a3`, unpushed). Maintainer decisions: runs execute on a control host (no on-device binaries, iOS-portable by design); credentials resolved at run time into a 0600 temp dir, deleted after; servers identity for backup = control host.

Implemented: Room v36 entities/DAOs/migration/schema; pure-Kotlin `AutomationGen` (YAML/inventory/variables + parser) with JVM tests; VM run pipelines (sync, chmod 0600 secrets, streamed output, temp dir cleanup); Infrastructure placement with **Ansible | Containers | Terraform section partition** (playbooks/configs scoped to the selected host, new configs default to it; Ansible targets still span saved hosts/groups); backup export/import/counts for both sections (no credentials travel); runtime fixture carries real ansible-core 2.18.6 + sshpass + pinned Terraform 1.9.8 (SHA-256 verified; stubs remain podman-only). Fixes from real-binary device proof: blank-group inventory under `all.hosts` (Ansible rejects a child group named `all`); control host targeting itself uses `ansible_connection=local` with no credentials written.

Validation so far: JVM `AutomationGenTest` pass; debug/androidTest compile pass; device (pre-partition): `ansible-playbook`, `terraform-plan`, `app-surfaces` suites pass on emulator-5594 (real binaries). Also carries the AppLock harness sync fix (same as picker branch).

Remaining: device re-proof of the section structure (`app-surfaces` walks sections), lean gate (`./scripts/local-pr-check.sh`, ANDROID_SERIAL=emulator-5594; note the parked AppLock device-step flake history — fix now included), push as jetsetslow-dev (dedicated SSH key), PR (Lane: app), rebase onto post-#201 main, a maintainer merges. Machine lock (the shared lock command, owner `oc`) required for builds/device work; emulator-5594 now 8GB guest (local AVD config only).
## UI Console phases 2–4 — 2026-12-11 late

Branch `ui-phase2-components` @ `2b9fbe0` (base `b8b07b9`, unpushed, one commit for phases 2+3+4 per maintainer "together"). Phase 1 (tokens) merged as #196; design record `docs/design/UI_DIRECTION.md` §6.

Phase 2: `OmniBadge` (≠OmniTag), `OmniActionButton` roles (Filled/Tonal/Text/Destructive; small=Tonal) at 81 sites, `MetricBar` (≠OmniStatBox/MiniMetric), `IdentitySwatch`/`StatusMark`, sentence-case `SectionHeader`, restyled `OmniBottomNav`, `leftAccent` retired (78 sites), `ScoreRing`/`RefreshCountdown` rings retired (`HealthScoreText`/`healthScoreColor`, `UpdatedAgoText`).
Phase 3: Tools grid→list; Monitor (updated-ago text, 2-column cores, neutral charts); Fleet (tiles deleted, removable target chips, sentence-case filled Run, hairline outputs); Servers (title+count, status chips with counts, hairline host rows with swatch/Terminal/Files icons, online footer buttons removed); Files (hairline rows: files/shares/transfers/bookmarks); Term (single session bar: picker visible, session actions in ⋮ menu with the old chips' content descriptions preserved verbatim; 5 androidTest files updated to open the menu first).
Phase 4: `EmptyState`/`LoadingState` adopted in blank lists (WOL, alert rules, profiles, keys, services, Fleet outputs); font-scale fixes (app bar `heightIn`, bottom-nav ellipsis, KeyCap `heightIn`+ellipsis, transfers badge auto-width); `animateItem` + stable keys (servers already, files, transfers, outputs, processes, services).
Also carries the AppLock harness sync fix (same as picker/automation branches). Deviations: Monitor memory keeps tagged `GaugeBar`; Files banners/toolbar stay cards; countdown replacement is text-only.

Validation so far: debug + androidTest compile green; full JVM unit suite green (1674 tests, 9 skipped; IconButtonLabels + LazyListKeys guards fixed during validation). Repro: `./gradlew :app:testOpenSourceDebugUnitTest` (machine lock, owner `oc`).

Remaining (not run at this commit): device suites for touched areas (`app-surfaces`, terminal family incl. lifecycle/options/typing/paste suites for the menu move, fleet, monitor, files/shares, host-sort/ux/alert-pause/auto-refresh/ping), theme tour at font scales 1.0/1.3/2.0 (`E2eThemeTourTest`), crash smoke, Roborazzi verify (`-Proborazzi.test.verify=true`), docs screenshot retakes (`E2eDocsScreenshotsTest` + manual pull/resize/rename into `docs/assets`, alt-text updates in docs HTML), `UI_DIRECTION.md` as-built notes for phases 2–4, lean gate, push, PR (Lane: app), rebase over automation branch (InfraScreen/AppViewModel overlaps expected), maintainer merges. Remove this file before merge per root AGENTS.md (consolidate into secrets handover first).

## Next app PR: fewer buttons, clearer empty and error states

- Done: Kubernetes, Monitor and Containers rows with fewer buttons; an error per container list; Ansible check mode wording;
  Fleet and host bar at large text; 14 corrections in the docs.
- Not yet run at this commit: compile, unit suites, lint, device pass.
- Open: Stats in the container menu; Kubernetes and Telnet route per host (its own branch, Room 39).
- Validate: `./scripts/local-pr-check.sh`, then `ANDROID_SERIAL=<serial> ./scripts/device-sweep.sh`.
