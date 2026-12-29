package com.jetsetslow.omniterm.ui

import com.jetsetslow.omniterm.data.HostChecks
import com.jetsetslow.omniterm.data.QuickScriptEntity

/**
 * Pending package updates from whichever package manager the host has. `dnf`/`yum check-update`
 * exit 100 when updates exist, which is success here, not a failed script.
 */
const val HOMELAB_UPDATES_COMMAND =
    "if command -v apt >/dev/null 2>&1; then apt list --upgradable 2>/dev/null | tail -n +2; " +
        "elif command -v dnf >/dev/null 2>&1; then dnf -q check-update; r=\$?; [ \"\$r\" -eq 0 ] || [ \"\$r\" -eq 100 ]; " +
        "elif command -v yum >/dev/null 2>&1; then yum -q check-update; r=\$?; [ \"\$r\" -eq 0 ] || [ \"\$r\" -eq 100 ]; " +
        "elif command -v zypper >/dev/null 2>&1; then zypper -q list-updates; " +
        "elif command -v pacman >/dev/null 2>&1; then checkupdates 2>/dev/null || pacman -Qu 2>/dev/null || true; " +
        "elif command -v apk >/dev/null 2>&1; then apk version -l '<'; " +
        "elif command -v pkg >/dev/null 2>&1; then pkg version -vRL=; " +
        "elif command -v brew >/dev/null 2>&1; then brew outdated; " +
        "else echo 'Package updates are not supported on this host.'; fi"

/** Whether a reboot is pending ([HostChecks.rebootCheck]); a host that cannot tell says so, not "no reboot needed". */
val HOMELAB_REBOOT_COMMAND: String =
    HostChecks.rebootCheck() +
        "case \"\$rb\" in yes) echo 'reboot required';; no) echo 'no reboot needed';; *) echo 'This host cannot tell whether a reboot is needed.';; esac"

/**
 * Curated read-mostly command snippets popular in the homelab community (Proxmox VE, CasaOS,
 * Home Assistant, Linux, plus general ops). Toggled on/off from Scripts.
 */
val homelabPresetScripts: List<QuickScriptEntity> = listOf(
    QuickScriptEntity(0, "PVE", "PVE: list VMs", "qm list", "orange", false, "Proxmox", presetKey = "homelab.pve_vms"),
    QuickScriptEntity(0, "PCT", "PVE: list containers", "pct list", "orange", false, "Proxmox", presetKey = "homelab.pve_containers"),
    QuickScriptEntity(0, "CLS", "PVE: cluster status", "pvecm status 2>/dev/null || echo 'standalone node'", "orange", false, "Proxmox", presetKey = "homelab.pve_cluster"),
    QuickScriptEntity(0, "STO", "PVE: storage status", "pvesm status", "orange", false, "Proxmox", presetKey = "homelab.pve_storage"),
    QuickScriptEntity(0, "RUN", "PVE: start VM", "qm start {{vmid}}", "orange", false, "Proxmox", notes = "Asks for the VM ID, as qm list shows it.", presetKey = "homelab.pve_start_vm"),
    QuickScriptEntity(0, "STP", "PVE: shut down VM", "qm shutdown {{vmid}}", "orange", false, "Proxmox", notes = "Asks for the VM ID. A clean ACPI shutdown; qm stop would cut power.", presetKey = "homelab.pve_stop_vm"),
    QuickScriptEntity(0, "CAS", "CasaOS: status", "systemctl status 'casaos*' --no-pager 2>&1 | head -40", "green", false, "CasaOS", presetKey = "homelab.casaos_status"),
    QuickScriptEntity(0, "RST", "CasaOS: restart", "sudo systemctl restart 'casaos*'", "green", false, "CasaOS", presetKey = "homelab.casaos_restart"),
    QuickScriptEntity(0, "VER", "CasaOS: version", "casaos -v 2>/dev/null || cat /etc/casaos/* 2>/dev/null | head", "green", false, "CasaOS", presetKey = "homelab.casaos_version"),
    QuickScriptEntity(0, "HA", "HA: info", "ha info 2>/dev/null || docker ps --filter name=homeassistant", "cyan", false, "Home Assistant", presetKey = "homelab.ha_info"),
    QuickScriptEntity(0, "LOG", "HA: core logs", "ha core logs 2>/dev/null || docker logs --tail 100 homeassistant 2>&1", "cyan", false, "Home Assistant", presetKey = "homelab.ha_core_logs"),
    QuickScriptEntity(0, "RST", "HA: restart core", "ha core restart 2>/dev/null || docker restart homeassistant", "cyan", false, "Home Assistant", presetKey = "homelab.ha_restart_core"),
    QuickScriptEntity(0, "SUP", "HA: supervisor logs", "ha supervisor logs 2>/dev/null | tail -100", "cyan", false, "Home Assistant", presetKey = "homelab.ha_supervisor_logs"),
    QuickScriptEntity(0, "TMP", "Temperature", "if [ \"\$(uname -s 2>/dev/null)\" = Linux ]; then max=\"\"; for f in /sys/class/thermal/thermal_zone*/temp; do [ -r \"\$f\" ] || continue; v=\$(cat \"\$f\" 2>/dev/null); case \"\$v\" in ''|*[!0-9]*) continue;; esac; [ -z \"\$max\" ] || [ \"\$v\" -gt \"\$max\" ] && max=\"\$v\"; done; if [ -n \"\$max\" ]; then awk -v t=\"\$max\" 'BEGIN { printf \"CPU %.1f°C\\n\", t / 1000 }'; elif command -v vcgencmd >/dev/null 2>&1; then vcgencmd measure_temp; else echo \"No thermal sensor exposed\"; fi; else echo \"Temperature preset supports Linux hosts\"; fi", "red", false, "Linux", presetKey = "homelab.temperature"),
    QuickScriptEntity(0, "UPD", "Updates available", HOMELAB_UPDATES_COMMAND, "amber", false, "Homelab", presetKey = "homelab.updates"),
    QuickScriptEntity(0, "RBT", "Reboot required?", HOMELAB_REBOOT_COMMAND, "amber", false, "Homelab", presetKey = "homelab.reboot_required"),
    QuickScriptEntity(0, "CPU", "Top 10 by CPU", "ps aux --sort=-%cpu | head -11", "purple", false, "Homelab", presetKey = "homelab.top_cpu"),
    QuickScriptEntity(0, "CTR", "Docker stats", "docker stats --no-stream 2>/dev/null || podman stats --no-stream", "purple", false, "Homelab", presetKey = "homelab.docker_stats"),
    QuickScriptEntity(0, "DSK", "Disk usage", "df -h | grep -vE 'tmpfs|udev'", "purple", false, "Homelab", presetKey = "homelab.disk_usage"),
)
