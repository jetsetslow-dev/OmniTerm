# Next app PR: fewer buttons, clearer empty and error states

- Done: Kubernetes, Monitor and Containers rows with fewer buttons; an error per container list; Ansible check mode wording;
  Fleet and host bar at large text; 14 corrections in the docs. Empty, loading and failed states of Monitor, Files, Terminal,
  Tools and Fleet say only what the app knows.
- Done: a stack's Edit asks before it replaces unsaved Builder text; the host picker, the widget, pinning, unreadable files and
  alert notifications; scripts by last known OS; one identity check for ssh_config import; in-use lists survive rotation.
- Done: scroll arrows no longer cover content; whole chart labels; dialogs name the hosts a jump host change cuts off.
- Done: landscape keys keep SYM and FN in place, two rows below 600 dp; container Stats only while running; networks listed
  before their details, an unknown container count left out; the update check on every OS but Windows; guide pages for
  schedules, Ansible, Terraform, Proxmox, SNMP, tunnels, widget, health score and what a backup holds.
- Not yet run at this commit: compile, unit suites, lint, device pass.
- Open: Kubernetes and Telnet route per host (its own branch, Room 39); other shell presets are still offered on Windows.
- Validate: `./scripts/local-pr-check.sh`, then `ANDROID_SERIAL=<serial> ./scripts/device-sweep.sh`.
