# Next app PR: fewer buttons, clearer empty and error states

- Done: Kubernetes, Monitor and Containers rows with fewer buttons; an error per container list; Ansible check mode wording;
  Fleet and host bar at large text; 14 corrections in the docs. Empty, loading and failed states of Monitor, Files, Terminal,
  Tools and Fleet say only what the app knows.
- Done: a stack's Edit asks before it replaces unsaved Builder text; the host picker, the widget, pinning, unreadable files and
  alert notifications; scripts by last known OS; one identity check for ssh_config import; in-use lists survive rotation.
- Done: scroll arrows no longer cover content; whole chart labels; dialogs name the hosts a jump host change cuts off.
- Done: landscape keys keep SYM and FN in place, two rows below 600 dp; container Stats only while running; networks listed
  before their details, an unknown container count left out; the update check and other shell built-in
  scripts not offered on Windows; guide pages for schedules, Ansible, Terraform, Proxmox, SNMP, tunnels, widget, health score and what a backup holds.
- Done: a restore brings back the built-in scripts whose switch is on, and the tokens and schedules that run them; schedules
  are ticked by themselves; empty exports and restores are refused; only as many hosts are ticked as the edition allows; the
  backup texts name everything that travels; the tunnel editor saves only a checked text; run notifications ask for
  Android's permission; a bookmark is called removed once that is saved.
- Not yet run at this commit: compile, unit suites, lint, device pass.
- Open: Kubernetes and Telnet route per host (its own branch, Room 39).
- Validate: `./scripts/local-pr-check.sh`, then `ANDROID_SERIAL=<serial> ./scripts/device-sweep.sh`.
