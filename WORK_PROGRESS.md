# Next app PR: fewer buttons, clearer empty and error states

- Done: Kubernetes, Monitor and Containers rows with fewer buttons; an error per container list; Ansible check mode wording;
  Fleet and host bar at large text; 14 corrections in the docs. Empty, loading and failed states of Monitor, Files, Terminal,
  Tools and Fleet say only what the app knows.
- Done: a stack's Edit asks before it replaces unsaved Builder text; the host picker, the widget, pinning, unreadable files and
  alert notifications; scripts by last known OS; one identity check for ssh_config import; in-use lists survive rotation.
- Not yet run at this commit: compile, unit suites, lint, device pass.
- Open: Stats in the container menu; Kubernetes and Telnet route per host (its own branch, Room 39).
- Validate: `./scripts/local-pr-check.sh`, then `ANDROID_SERIAL=<serial> ./scripts/device-sweep.sh`.
