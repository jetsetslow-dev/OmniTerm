# App rules (UX and saved servers)

Referenced from `AGENTS.md`, "Validate before publishing".

- User-triggered work shows a visible busy/progress state while pending and a clear result, skip reason or actionable error
  when finished. Never silently discard work or report completion before it finishes; use indeterminate progress when no
  trustworthy percentage exists.
- A setting changes only on Save. A screen or dialog of settings keeps drafts, shows Save and Cancel (`SaveCancelBar`,
  `UnsavedChangesDialog`, `SCREENS_THAT_SAVE` in `ui/SettingsDraft.kt`), and asks before it is left with unsaved changes. Any
  question or check a change needs belongs to the switch or to Save, never instead of Save. Only these act at once: a master
  on/off switch (a rule, a schedule, a tunnel, a server), sort and view choices on the list they change, and options that
  belong to one run or one open session.
- Scrollable popups, dialogs, menus and sheets visibly indicate hidden content in each scroll direction before the first
  gesture, update the indicators as the user scrolls, and remove them when nothing overflows. Do not rely on fading scrollbars
  alone. Keep primary actions and the terminal Visible screen / Full buffer range switch discoverable without scrolling.
- Saved-server identity is host + port + effective SSH username + authentication method, not display name. Resolve credential
  profiles before comparison. Apply it to add, edit, clone, import and restore. Restoring a matching connection reuses its
  existing id without changing its name/credentials and remaps dependent records to it. Report every skipped backup server and
  the existing name it matched. Do not silently delete or merge pre-existing duplicate rows.
