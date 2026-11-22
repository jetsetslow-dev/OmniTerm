# Term screen sessions and App Lock after an exit — 2026-11-22

Scope: fixes from the owner's 2026-11-22 report against main after #154. Branch
`kotlin-fixes-nov22`. The private investigation is in the internal docs as
`BUG_INVESTIGATION_2026-11-22.md` (items 1, 9 and 10, and the host-key finding). The previous
round's tracker (#154) is archived in the internal docs. Review and merge remain the owner's.

## User-visible changes

- App Lock now asks again after you close the app (Back twice, or swiping it away in Recents), even
  inside the time you chose. Switching apps, Home, turning the screen off, rotating, and Android
  closing OmniTerm in the background keep it unlocked for that time, as before.

## Fixes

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
