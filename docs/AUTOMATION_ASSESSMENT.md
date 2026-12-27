# Ansible and Terraform: should OmniTerm add them?

## Outcome

- Ansible: playbook storage (`AnsiblePlaybookEntity`), editor, run (including check mode), and delete are implemented as the **Ansible** subtab of the host-scoped Infrastructure screen (`app/src/main/java/com/jetsetslow/omniterm/ui/InfraScreen.kt`, `app/src/main/java/com/jetsetslow/omniterm/ui/AutomationScreens.kt`).
- Terraform: config storage (`TerraformConfigEntity`) and an editor are implemented as the **Terraform** subtab of the same Infrastructure screen (`app/src/main/java/com/jetsetslow/omniterm/ui/InfraScreen.kt`, `app/src/main/java/com/jetsetslow/omniterm/ui/AutomationScreens.kt`).

Assessment requested 2026-12-11 ("add it as a new tab at the bottom, similar to how
visual Compose works — deploy/plan visually as well as code-based, if it makes sense").
Verdict up front: **Ansible yes, phased, starting inside Fleet. Terraform no on-device;
remote-exec editor only, later and only on demand.** Neither belongs in the bottom bar
yet: it already carries seven destinations (Servers, Fleet, Monitor, Term, Files,
Containers, Tools), and an eighth crowds touch targets and truncates labels — already
visible at font scale 2.0. Fleet is the natural home to start: playbooks are automation,
next to scripts, schedules, runbooks and run history.

## Why Ansible fits OmniTerm

Ansible is agentless SSH configuration management. That is OmniTerm's core: saved hosts,
groups, credential profiles and keys, tmux/SSH sessions, and Fleet's broadcast runs with
history. A playbook is a YAML document, like a Compose file; editing it visually (hosts,
become, tasks) with a Raw YAML fallback mirrors the Compose builder's Form/Raw duality
exactly, and `ansible-playbook` output maps onto Fleet's existing run-progress and
history patterns.

## The constraint that decides the design: credentials

`ansible-playbook` must authenticate to every target host. Ansible itself runs somewhere:
on a control host over SSH (the app's existing transport), or on the phone. The control
host needs each target's SSH credentials, which OmniTerm holds in credential profiles
(encrypted at rest). Three options, in increasing invasiveness:

1. **Export per-run credential files to the control host** (inventory vars/files with
   `0600`, in a temp dir deleted after the run). Works with any control host that has
   Ansible installed. This expands where plaintext key/password material exists, so it
   needs an explicit user warning, per-run consent naming the control host, and a
   security review — the same seriousness as the sudo flows.
2. **Run Ansible on the phone** by bundling Python (e.g. Chaquopy) and ansible-core.
   No credential export, but a large native dependency, slow first runs, and a licensing
   check (Ansible is GPLv3; OmniTerm is GPLv3, so compatible, but the dependency and
   size still need review).
3. **Bastion/agent forwarding**: Ansible on the control host tunnels through OmniTerm's
   live connections. Cleanest credential story, hardest implementation.

Recommendation: design option 1 for Phase 1 (it works with hosts users already have),
keep per-host credentials out of any synced backup, and delete the temp dir on every
exit path. Revisit option 2 only if control-host Ansible proves too rare in practice.

## Terraform does not fit on-device

Terraform providers are per-platform binaries (linux_amd64/arm64, windows, darwin).
There are no Android provider builds, so `terraform plan/apply` cannot run on the phone
for real infrastructure; state, backends and provider credentials are also a poor fit
for saved-host SSH profiles. What *could* fit later is a remote-exec editor: edit `.tf`
files in the app (Raw only — HCL has no meaningful visual form at Compose's level),
sync them to a host that has Terraform, and stream plan/apply output with an explicit
approval step for apply. That is a niche editor+runner, not a visual planner. Defer
until users actually ask for that workflow; do not build it speculatively.

## Phasing if Ansible proceeds

- **P1 (smallest useful slice):** playbook storage (new entity + Room migration +
  backup inclusion), list/editor with Raw YAML (existing code editor), inventory
  generated from a picked group/hosts, Run on a chosen control host with streamed
  output and run history. Shell-task playbooks only need no Ansible modules beyond
  `ansible.builtin.shell`, so P1 can be exercised against any control host with
  `ansible-playbook` installed. Device proof needs a fixture control host: add
  `ansible` to the Alpine runtime fixture (or stub `ansible-playbook` for pipeline
  proof first, real run second).
- **P2:** visual form builder (hosts/become/tasks: shell, copy, service, package)
  generating the same YAML, mirroring ComposeBuilder's form/raw sync and validation.
- **P3:** schedules/alerts integration, check-mode runs, diff mode output.
- Bottom bar: revisit only if a destination is retired or merged (e.g. Tools/Settings
  overlap). *(Superseded during implementation, maintainer decision: both features live as
  subtabs of the host-scoped Infrastructure screen — formerly "Containers" — not Fleet.
  Runs bind one control host, like the stacks/images/Kubernetes tabs there; Fleet keeps
  the cross-host operations. Ansible targets still span the saved hosts from that
  control host.)*

## Non-goals

No credential export to backups, no silent apply (every run is a user press, like
Fleet), no Terraform on-device execution.
