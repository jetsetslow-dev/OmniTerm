# App rules (UX and saved servers)

Referenced from `AGENTS.md`, "Validate before publishing".

- User-triggered work shows a visible busy/progress state while pending and a clear result, skip reason or actionable error
  when finished. Never silently discard work or report completion before it finishes; use indeterminate progress when no
  trustworthy percentage exists.
- Scrollable popups, dialogs, menus and sheets visibly indicate hidden content in each scroll direction before the first
  gesture, update the indicators as the user scrolls, and remove them when nothing overflows. Do not rely on fading scrollbars
  alone. Keep primary actions and the terminal Visible screen / Full buffer range switch discoverable without scrolling.
- Saved-server identity is host + port + effective SSH username + authentication method, not display name. Resolve credential
  profiles before comparison. Apply it to add, edit, clone, import and restore. Restoring a matching connection reuses its
  existing id without changing its name/credentials and remaps dependent records to it. Report every skipped backup server and
  the existing name it matched. Do not silently delete or merge pre-existing duplicate rows.
