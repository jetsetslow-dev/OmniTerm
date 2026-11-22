# Term screen sessions and App Lock after an exit — 2026-11-22

Scope: fixes from the owner's 2026-11-22 report against main after #154. Branch
`kotlin-fixes-nov22`. The private investigation is in the internal docs as
`BUG_INVESTIGATION_2026-11-22.md` (items 1, 9 and 10, and the host-key finding). The previous
round's tracker (#154) is archived in the internal docs. Review and merge remain the owner's.

## User-visible changes

- The Term tab shows the selected host's own sessions, or its connect card when it has none, so
  "Attach in control mode" is there for every persistent host even while another host has
  sessions. The choice is also under New session in the session list and in the Open menu, each
  host remembers it, and a saved tmux session resumes the way it was started.
- A failed connection on a host's connect card shows its error once, with one Retry and a Dismiss
  in the card. Elsewhere (a session list, a live terminal, split view) the error row above stays.
- App Lock now asks again after you close the app (Back twice, or swiping it away in Recents), even
  inside the time you chose. Switching apps, Home, turning the screen off, rotating, and Android
  closing OmniTerm in the background keep it unlocked for that time, as before.

## Fixes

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

## Device checks

API 35 emulator, repo SSH fixtures. Filled in as each check runs.

| Check | Result |
| --- | --- |
| App Lock: Back twice, reopen inside the window | pending |
| App Lock: swipe from Recents, keep-alive on | pending |
| App Lock: swipe from Recents, keep-alive off | pending |
| App Lock: Home, return inside the window | pending |
| App Lock: `kill -9`, reopen inside the window | pending |
| tmux: 01a to 01d, the choice on the session list and on a second host | pending |
| Migration test 30 to 31 on API 35 | pending |
| One Retry on a host that fails to sign in | pending |
