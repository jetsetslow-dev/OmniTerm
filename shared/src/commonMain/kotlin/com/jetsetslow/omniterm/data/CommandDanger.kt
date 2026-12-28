package com.jetsetslow.omniterm.data

/**
 * Heuristic danger patterns for commands: pure data/logic, shared by the Fleet/Monitor UI
 * warnings and by the automation, schedule, runbook and MCP paths that must refuse an
 * unattended destructive command. Lives in `data` so those layers do not depend on `ui`.
 */

/**
 * The danger patterns, compiled once. This list used to be built inside [commandDangerHits], so
 * every call — several per recomposition of the dialogs that validate a script — recompiled all
 * of them. The `(?<!\b(?:qm|pct)\s)` lookbehind below is the one pattern ICU could in principle
 * reject where the JVM accepts it; it is unchanged, so that risk stays exactly where it was.
 */
private val COMMAND_DANGER_PATTERNS: List<Pair<Regex, String>> = listOf(
    Regex("""\brm\s+(-+\w*[rfRF]\w*\s+)+""") to "recursive/forced delete",
    Regex("""\b(mkfs|wipefs|blkdiscard|mkswap)\b""") to "filesystem format/wipe",
    Regex("""\b(fdisk|parted|sgdisk|sfdisk)\b""") to "partition table changes",
    // `[^;&|\n]*` rather than `\S*`: `\S*` cannot cross a space, so it only reached an `of=`
    // inside the same token. `dd if=/dev/zero of=/dev/sda` — the textbook disk-destroyer, and
    // the way every tutorial writes it — was the one form this did not catch.
    Regex("""\bdd\s+[^;&|\n]*of=""") to "raw write with dd",
    Regex(""">+\s*/dev/(sd|nvme|mmcblk|vd|hd)""") to "writing directly to a block device",
    // `qm shutdown 101` shuts down a guest, not the host it runs on.
    Regex("""(?<!\b(?:qm|pct)\s)\b(shutdown|poweroff|halt)\b""") to "host shutdown",
    Regex("""\breboot\b|\binit\s+[06]\b|\bsystemctl\s+(reboot|poweroff|halt|kexec|emergency|rescue)\b""") to "host reboot/shutdown",
    Regex("""\b(userdel|groupdel)\b""") to "account deletion",
    // Same shape: `(-\w+\s+)*` stops at the first non-flag token, so `iptables -t nat -F`
    // slipped through because `nat` is not a flag.
    Regex("""\biptables\s+[^;&|\n]*-F\b|\bnft\s+flush\b|\bufw\s+disable\b""") to "firewall teardown",
    Regex("""\bchmod\s+(-\w+\s+)*[0-7]*777\s+/\S*""") to "world-writable permission change",
    Regex(""":\s*\(\s*\)\s*\{""") to "fork bomb",
    Regex("""\btruncate\s+(-\w+\s+)*-s\s*0\b""") to "file truncation",
    Regex("""\bfind\s+[^;&|\n]*-delete\b""") to "recursive/forced delete",
    Regex("""\b(zpool\s+(destroy|labelclear)|zfs\s+destroy|lvremove|vgremove|pvremove)\b|\bmdadm\s+[^;&|\n]*--zero-superblock""") to
        "storage pool or volume destruction",
    Regex("""\b(docker|podman)\s+(system|volume|image|container|network|builder)\s+prune\b|\b(docker|podman)\s+volume\s+rm\b|\b(docker|podman)[\s-]compose\s+[^;&|\n]*\bdown\s+[^;&|\n]*(-v\b|--volumes\b)""") to
        "container data removal",
    Regex("""\bkubectl\s+[^;&|\n]*\b(delete|drain)\b|\bhelm\s+(uninstall|delete)\b""") to "Kubernetes resource deletion",
    Regex("""\b(qm|pct)\s+(destroy|stop)\b""") to "Proxmox VM or container destroy/hard stop",
    Regex("""\bcrontab\s+(-\w+\s+)*-r\b""") to "deleting every cron job",
    // Fleet's own risk: one command that ends SSH access to every host it reaches.
    Regex("""\bsystemctl\s+(stop|disable|mask)\s+[^;&|\n]*\bssh(d)?(\.service)?\b|\bufw\s+(enable|default\s+deny)\b|\biptables\s+[^;&|\n]*-P\s+INPUT\s+DROP\b""") to
        "may cut off SSH access",
    // Windows hosts.
    Regex("""(?i)\bRemove-Item\b[^;&|\n]*-Recurse\b|\b(rd|rmdir)\s+/s\b|\bdel\s+[^;&|\n]*/[sq]\b""") to "recursive/forced delete",
    Regex("""(?i)\b(Format-Volume|Clear-Disk|Initialize-Disk)\b|\bformat\s+[a-z]:""") to "filesystem format/wipe",
    Regex("""(?i)\b(Remove-Partition|diskpart)\b""") to "partition table changes",
    Regex("""(?i)\b(Stop-Computer|Restart-Computer)\b""") to "host reboot/shutdown",
)

/** The matched danger labels for [command] (empty when nothing suspicious matched). */
fun commandDangerHits(command: String): List<String> =
    COMMAND_DANGER_PATTERNS.mapNotNull { (re, label) -> label.takeIf { re.containsMatchIn(command) } }.distinct()
