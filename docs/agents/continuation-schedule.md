# Continuation schedule (reference setup)

Rules live in `AGENTS.md`, "External continuation retries". This file holds the working Linux setup (Codex adapter). Claude
Code does not use it (see the exception in `AGENTS.md`); other clients use their own verified session-targeted mechanism.

Two user units under the user's systemd configuration directory. Replace every angle-bracket placeholder with a verified local
value. Use a session-specific basename such as `omniterm-codex-<session-id>-continue`; never copy another session's ID.

`<unit>.service`:

```ini
[Unit]
Description=Continue the authorized OmniTerm AI session

[Service]
Type=oneshot
WorkingDirectory=<absolute-repository-path>
ExecStart=<absolute-codex-path> queue --thread <exact-session-id> --message continue
TimeoutStartSec=60
UMask=0077
```

`<unit>.timer`:

```ini
[Unit]
Description=Continue OmniTerm work every 30 minutes

[Timer]
OnActiveSec=30min
OnUnitActiveSec=30min
AccuracySec=5s
Unit=<unit>.service

[Install]
WantedBy=timers.target
```

1. After writing and verifying the resolved units: `systemctl --user daemon-reload`, then `systemctl --user enable --now <unit>.timer`.
2. Verify: `systemctl --user list-timers <unit>.timer --no-pager`.
3. Check delivery: `systemctl --user start <unit>.service`; read the acknowledgement with `journalctl --user -u <unit>.service -n 10 --no-pager`.
4. Stop: `systemctl --user disable --now <unit>.timer`.

This is an external wrapper around the installed client's queue command, not a built-in universal rate-limit-retry feature.
Consult the installed CLI help and the
[official Codex instruction-file guidance](https://learn.chatgpt.com/docs/agent-configuration/agents-md) when configuring a Codex
client to read `AGENTS.md`.
