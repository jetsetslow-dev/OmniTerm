package com.jetsetslow.omniterm.data

import java.util.Locale

/**
 * Alert rules about a host's state rather than a usage figure: whether it answers at all, failed
 * services, containers in trouble, storage health, the last ZFS scrub, a UPS on battery, a
 * pending reboot, a saved script's exit status ([ScriptChecks]), and the age of the newest backup
 * in a repository ([BackupChecks]), and the images with a newer build in their registry
 * ([ImageUpdates]). Each reading is a plain number, so it fits the same incident and
 * history rows as every other metric: a count, a number of days or hours, an exit status, or 1 for yes.
 *
 * Credit: the alert classes follow Beszel (henrygd/beszel#437 host down, #716 containers, #1813
 * systemd services) and Uptime Kuma (louislam/uptime-kuma#177, #819).
 */
object HostChecks {
    const val HOST_OFFLINE = "Host Offline"
    const val FAILED_SERVICES = "Failed Services"
    const val CONTAINER_PROBLEMS = "Container Problems"
    const val STORAGE_HEALTH = "Storage Health"
    const val SCRUB_AGE = "ZFS Scrub Age"
    const val UPS_ON_BATTERY = "UPS On Battery"
    const val REBOOT_REQUIRED = "Reboot Required"
    const val SCRIPT_CHECK = "Script Check"
    const val BACKUP_AGE = "Backup Age"
    const val IMAGE_UPDATES = "Image Updates"

    val ALL = listOf(
        HOST_OFFLINE, FAILED_SERVICES, CONTAINER_PROBLEMS, STORAGE_HEALTH, SCRUB_AGE, UPS_ON_BATTERY, REBOOT_REQUIRED,
        SCRIPT_CHECK, BACKUP_AGE, IMAGE_UPDATES,
    )

    fun isHostCheck(metricName: String) = metricName in ALL

    /** Checks that run a command on the host. Host Offline comes from the reachability probe itself. */
    fun runsOnHost(metricName: String) = isHostCheck(metricName) && metricName != HOST_OFFLINE

    /**
     * Checks read with [PROBE]. A script check runs its own script ([ScriptChecks]); a backup
     * check reads its own repository ([BackupChecks]); an image check asks registries ([ImageUpdates]).
     */
    fun needsProbe(metricName: String) =
        runsOnHost(metricName) && metricName != SCRIPT_CHECK && metricName != BACKUP_AGE && metricName != IMAGE_UPDATES

    /**
     * Yes-or-no checks: the threshold is fixed at 0, so the rule editor does not ask for one. A
     * script check alerts on any exit status but 0.
     */
    fun isYesNo(metricName: String) =
        metricName == HOST_OFFLINE || metricName == UPS_ON_BATTERY || metricName == REBOOT_REQUIRED ||
            metricName == SCRIPT_CHECK

    fun defaultThreshold(metricName: String): Float = when (metricName) {
        SCRUB_AGE -> 35f
        BACKUP_AGE -> BackupChecks.DEFAULT_THRESHOLD_HOURS
        else -> 0f
    }

    /** Whether [value] alerts against [threshold]. A backup check's errors read below 0 and alert too. */
    fun breached(metricName: String, value: Float, threshold: Float): Boolean =
        if (metricName == BACKUP_AGE) BackupChecks.breached(value, threshold) else value > threshold

    /** How long a reading must hold before it alerts; a pending reboot, an old scrub or backup at once. */
    fun defaultWindow(metricName: String): String = when (metricName) {
        HOST_OFFLINE, SCRIPT_CHECK -> "2m"
        REBOOT_REQUIRED, SCRUB_AGE, BACKUP_AGE, IMAGE_UPDATES -> "0m"
        else -> "5m"
    }

    /** Exit statuses of a container someone stopped: 130 SIGINT, 137 SIGKILL, 143 SIGTERM. */
    private val STOPPED_EXIT_CODES = setOf(0, 130, 137, 143)

    /**
     * Shell text that sets `rb` to `yes` or `no`: whether a reboot is pending. It stays empty where
     * the host cannot tell. Debian family: the reboot-required flag, or a newer installed kernel of
     * the running flavour (plain Debian and Proxmox never write the flag); the Red Hat family:
     * needs-restarting exits 1 (0 is no, anything else is a failed check); Arch: the running
     * kernel's modules are gone; FreeBSD: installed != running kernel. [limit] is put in front of
     * needs-restarting, which can be slow; [late] is a `case` branch for when that limit ended it.
     */
    fun rebootCheck(limit: String = "", late: String = ""): String =
        "rb=; if [ -f /etc/debian_version ]; then rb=no; r=\$(uname -r); f=\$(printf '%s' \"\$r\" | sed 's/^[0-9.]*-[0-9]*//'); " +
            "k=\$(ls /boot/vmlinuz-*\"\$f\" 2>/dev/null | sed 's#.*/vmlinuz-##' | sort -V 2>/dev/null | tail -n 1); " +
            "if [ -f /var/run/reboot-required ] || { [ -n \"\$k\" ] && [ \"\$k\" != \"\$r\" ]; }; then rb=yes; fi; " +
            "elif command -v needs-restarting >/dev/null 2>&1; then ${limit}needs-restarting -r >/dev/null 2>&1; case \$? in 0) rb=no;; 1) rb=yes;;$late esac; " +
            "elif [ -f /etc/arch-release ] && [ -d /usr/lib/modules ]; then if [ -d \"/usr/lib/modules/\$(uname -r)\" ]; then rb=no; else rb=yes; fi; " +
            "elif command -v freebsd-version >/dev/null 2>&1; then if [ \"\$(freebsd-version -k)\" = \"\$(freebsd-version -r)\" ]; then rb=no; else rb=yes; fi; fi; "

    /**
     * One round trip for every probed check. Each section prints `!OK` only when its tool ran, so
     * a host without systemd, ZFS or NUT says nothing about them instead of reporting "none".
     * A tool that is there but hangs or fails says why (`!UNAVAILABLE`, or `!PARTIAL` beside rows).
     * POSIX sh with the [RemoteCommands.OT_HELPER] time limits, so one wedged tool cannot hang it.
     */
    val PROBE: String = buildString {
        append(RemoteCommands.OT_HELPER + PartialReads.TRY)
        // systemd as PID 1, not merely installed (containers often ship systemctl without it).
        append("echo '@FAILED'; if command -v systemctl >/dev/null 2>&1 && [ -d /run/systemd/system ]; then ")
        append("if ot_try 10 systemctl --failed --no-legend --plain; then echo '!OK'; printf '%s\\n' \"\$OT_O\" | awk '{print \$1}'; fi; fi; ")
        // The container list Docker → Containers uses, so a row reads the same in both places.
        append("echo '@CONTAINERS'; if o=\$( ( ${RemoteCommands.DOCKER_PS} ) 2>&1 ); then echo '!OK'; printf '%s\\n' \"\$o\"; ")
        append("else printf '%s\\n' \"\$o\" | grep 'did not answer' | head -n 1 | sed 's/^/!UNAVAILABLE /'; fi; ")
        append("echo '@ZFS'; if command -v zpool >/dev/null 2>&1 && ot_try 10 zpool list -H -o name,health; then echo '!OK'; ")
        append("printf '%s\\n' \"\$OT_O\" | while read -r p h; do [ -n \"\$p\" ] || continue; ")
        append("s=\$(ot 10 zpool status \"\$p\" 2>/dev/null </dev/null); ")
        append("if ot_late \$?; then echo \"${PartialReads.MARKER} zpool status did not answer within 10s for \$p\"; fi; ")
        append("d=\$(printf '%s\\n' \"\$s\" | sed -n 's/.*scrub repaired.* on //p' | head -n 1); ")
        // GNU and BusyBox date take -d; FreeBSD (TrueNAS CORE) parses the same ctime text with -j -f.
        append("e=; [ -n \"\$d\" ] && e=\$(date -d \"\$d\" +%s 2>/dev/null || date -j -f '%a %b %d %H:%M:%S %Y' \"\$d\" +%s 2>/dev/null); ")
        append("printf '%s\\t%s\\t%s\\n' \"\$p\" \"\$h\" \"\$e\"; done; fi; ")
        append("echo '@MDSTAT'; if [ -r /proc/mdstat ]; then echo '!OK'; cat /proc/mdstat; fi; ")
        append("echo '@UPS'; if command -v upsc >/dev/null 2>&1 && ot_try 5 upsc -l; then echo '!OK'; ")
        append("for u in \$OT_O; do if s=\$(ot 5 upsc \"\$u\" ups.status 2>/dev/null); then printf '%s\\t%s\\n' \"\$u\" \"\$s\"; ")
        append("else echo \"${PartialReads.MARKER} upsc could not read \$u\"; fi; done; fi; ")
        // Only where the host can tell, so other systems stay unknown rather than "no reboot needed".
        append("echo '@REBOOT'; ${rebootCheck("ot 30 ", " 124|137|142|143) echo '!UNAVAILABLE needs-restarting did not answer within 30s';;")}[ -z \"\$rb\" ] || echo '!OK'; [ \"\$rb\" != yes ] || echo yes; true")
    }

    /** What [PROBE] found; a null field is a check the host could not answer. */
    data class Reading(
        val failedServices: List<String>? = null,
        /** Each as "name (why)". */
        val containerProblems: List<String>? = null,
        /** ZFS pools not ONLINE and degraded or inactive md arrays, each as "name (state)". */
        val arrayProblems: List<String>? = null,
        /** Pool name to the epoch second of its last finished scrub. */
        val scrubbedAt: Map<String, Long>? = null,
        /** UPS units on battery or low battery. */
        val upsOnBattery: List<String>? = null,
        val rebootRequired: Boolean? = null,
        /**
         * Why a check could not see everything, by its metric. What it did see still counts when it
         * is a problem, but it no longer proves that nothing is wrong ([sample]).
         */
        val missing: Map<String, String> = emptyMap(),
    )

    fun parse(raw: String): Reading {
        val sections = RemoteParsers.splitSections(raw)
        fun known(name: String): List<String>? {
            val lines = sections[name]?.lineSequence()?.map { it.trimEnd() }?.filter { it.isNotBlank() }?.toList() ?: return null
            if (lines.firstOrNull()?.startsWith("!OK") != true) return null
            return lines.drop(1).filterNot { it.startsWith("!") }
        }
        fun reason(name: String): String? = sections[name]?.lineSequence()?.map { it.trim() }
            ?.filter { it.startsWith("!UNAVAILABLE ") || it.startsWith("${PartialReads.MARKER} ") }
            ?.map { it.substringAfter(' ').trim() }?.distinct()?.joinToString("; ")?.ifEmpty { null }
        val zfs = known("ZFS")?.map { it.split('\t') }
        val pools = zfs?.mapNotNull { cells -> cells.getOrNull(0)?.takeIf { it.isNotBlank() }?.let { it to cells } }
        val poolProblems = pools?.filter { (_, cells) -> !cells.getOrElse(1) { "" }.equals("ONLINE", ignoreCase = true) }
            ?.map { (name, cells) -> "$name (${cells.getOrElse(1) { "unknown" }.trim().lowercase(Locale.ROOT)})" }
        val mdProblems = known("MDSTAT")?.let(::mdArrayProblems)
        return Reading(
            failedServices = known("FAILED")?.map { it.trim() },
            containerProblems = known("CONTAINERS")?.let { rows -> containerProblems(rows.joinToString("\n")) },
            arrayProblems = if (poolProblems == null && mdProblems == null) null else poolProblems.orEmpty() + mdProblems.orEmpty(),
            scrubbedAt = pools?.mapNotNull { (name, cells) -> cells.getOrNull(2)?.trim()?.toLongOrNull()?.let { name to it } }?.toMap(),
            upsOnBattery = known("UPS")?.mapNotNull { line ->
                val name = line.substringBefore('\t').trim()
                val status = line.substringAfter('\t', "").split(' ').map { it.trim().uppercase(Locale.ROOT) }
                name.takeIf { it.isNotEmpty() && ("OB" in status || "LB" in status) }
            },
            rebootRequired = known("REBOOT")?.any { it.trim() == "yes" },
            missing = listOfNotNull(
                reason("FAILED")?.let { FAILED_SERVICES to it },
                // A Docker client without its daemon beside a working Podman hides nothing: only a
                // runtime that hangs, or that answers and then cannot list, does.
                reason("CONTAINERS")?.takeIf { "did not answer" in it || "failed (exit" in it }?.let { CONTAINER_PROBLEMS to it },
                // `zpool` without the kernel module fails too, and has no pools to miss.
                reason("ZFS")?.takeIf { it.startsWith("zpool did not answer") }?.let { STORAGE_HEALTH to it },
                reason("ZFS")?.let { SCRUB_AGE to it },
                reason("UPS")?.let { UPS_ON_BATTERY to it },
                reason("REBOOT")?.let { REBOOT_REQUIRED to it },
            ).toMap(),
        )
    }

    /** Containers that are unhealthy, restarting, or exited with an error (not a stop). */
    fun containerProblems(dockerPs: String): List<String> =
        RemoteParsers.parseDockerPs(dockerPs).mapNotNull { c -> containerProblem(c)?.let { "${c.name} ($it)" } }

    /** What is wrong with [c], or null when nothing is. The Containers tab marks the same ones. */
    fun containerProblem(c: SimContainer): String? = when {
        c.health == "unhealthy" -> "unhealthy"
        c.status == "restarting" -> "restarting"
        c.status == "exited" && c.exitCode != null && c.exitCode !in STOPPED_EXIT_CODES -> "exited ${c.exitCode}"
        else -> null
    }

    /** md arrays with a missing member (`[U_]`) or not running, from /proc/mdstat. */
    fun mdArrayProblems(lines: List<String>): List<String> {
        val problems = mutableListOf<String>()
        var array: String? = null
        for (line in lines) {
            val head = Regex("""^(md\S+)\s*:\s*(\S+)""").find(line)
            if (head != null) {
                array = head.groupValues[1]
                if (head.groupValues[2] == "inactive") problems += "$array (inactive)"
                continue
            }
            val members = Regex("""\[\d+/\d+\]\s*\[([U_]+)\]""").find(line)?.groupValues?.get(1) ?: continue
            if ('_' in members && array != null) problems += "$array (degraded)"
        }
        return problems.distinct()
    }

    /**
     * The value [metricName] reads from [reading] (and a failing-disk list from the metrics
     * probe), with the names behind it; null when the host could not tell.
     */
    fun valueOf(metricName: String, reading: Reading, disks: List<DiskUsage>, nowEpochSec: Long): Pair<Float, List<String>>? =
        when (metricName) {
            FAILED_SERVICES -> reading.failedServices?.let { it.size.toFloat() to it }
            CONTAINER_PROBLEMS -> reading.containerProblems?.let { it.size.toFloat() to it }
            STORAGE_HEALTH -> {
                val failing = disks.filter { it.health.isNotBlank() && !it.health.equals("PASSED", true) && !it.health.equals("OK", true) }
                    .map { "${it.filesystem} (SMART ${it.health})" }.distinct()
                // An answered mdstat with no arrays is not a healthy reading when no disk's
                // SMART was read either: nothing said the storage is fine.
                val arrayProblems = reading.arrayProblems.orEmpty()
                if (arrayProblems.isEmpty() && failing.isEmpty() && disks.none { it.health.isNotBlank() }) null
                else (arrayProblems + failing).let { it.size.toFloat() to it }
            }
            SCRUB_AGE -> reading.scrubbedAt?.takeIf { it.isNotEmpty() }?.let { pools ->
                val (pool, at) = pools.minBy { it.value }
                ((nowEpochSec - at).coerceAtLeast(0) / 86_400f) to listOf(pool)
            }
            UPS_ON_BATTERY -> reading.upsOnBattery?.let { (if (it.isEmpty()) 0f else 1f) to it }
            REBOOT_REQUIRED -> reading.rebootRequired?.let { (if (it) 1f else 0f) to emptyList() }
            else -> null
        }

    /**
     * The value a rule acts on: [valueOf], except that a check with a part [Reading.missing] counts
     * only when what it did see alerts by itself. "Nothing wrong in the rest" would end an incident
     * nobody fixed.
     */
    fun sample(metricName: String, reading: Reading, disks: List<DiskUsage>, nowEpochSec: Long, threshold: Float): Pair<Float, List<String>>? =
        valueOf(metricName, reading, disks, nowEpochSec)
            ?.takeIf { metricName !in reading.missing || breached(metricName, it.first, threshold) }

    /** A reading as the rule list and notifications show it. */
    fun describe(metricName: String, value: Float): String = when (metricName) {
        HOST_OFFLINE -> if (value > 0f) "offline" else "online"
        UPS_ON_BATTERY -> if (value > 0f) "on battery" else "on mains"
        REBOOT_REQUIRED -> if (value > 0f) "reboot required" else "no reboot needed"
        SCRUB_AGE -> "${value.toInt()} days"
        FAILED_SERVICES -> plural(value.toInt(), "failed service")
        CONTAINER_PROBLEMS -> plural(value.toInt(), "container in trouble", "containers in trouble")
        STORAGE_HEALTH -> plural(value.toInt(), "storage problem")
        SCRIPT_CHECK -> if (value > 0f) "exit ${value.toInt()}" else "passed"
        BACKUP_AGE -> BackupChecks.describe(value)
        IMAGE_UPDATES -> plural(value.toInt(), "image with an update", "images with updates")
        else -> value.toString()
    }

    /**
     * The notification line for an alert, naming up to five of the items behind it. For a script
     * check, [names] is the script's name and then the first line it printed, if any.
     */
    fun alertText(metricName: String, value: Float, threshold: Float, names: List<String>): String {
        if (metricName == SCRIPT_CHECK) {
            val script = names.firstOrNull()?.takeIf { it.isNotBlank() } ?: "The check script"
            return "$script failed (${describe(SCRIPT_CHECK, value)})" + (names.getOrNull(1)?.takeIf { it.isNotBlank() }?.let { ": $it" } ?: "")
        }
        val listed = names.take(5).joinToString(", ") + if (names.size > 5) " and ${names.size - 5} more" else ""
        return when (metricName) {
            HOST_OFFLINE -> "Not reachable over SSH"
            SCRUB_AGE -> (if (listed.isEmpty()) "Last scrub" else "Pool $listed last scrubbed") +
                " ${value.toInt()} days ago (limit ${threshold.toInt()})"
            REBOOT_REQUIRED -> "Updates need a reboot"
            IMAGE_UPDATES -> if (listed.isEmpty()) describe(metricName, value) else "Updates for $listed"
            UPS_ON_BATTERY -> if (listed.isEmpty()) "A UPS is on battery" else "On battery: $listed"
            else -> describe(metricName, value) + if (listed.isNotEmpty()) ": $listed" else ""
        }
    }

    /** The last reading as the rule list shows it, naming up to three items. */
    fun summary(metricName: String, value: Float, names: List<String>): String {
        val listed = names.take(3).joinToString(", ") + if (names.size > 3) " and ${names.size - 3} more" else ""
        return when {
            metricName == SCRIPT_CHECK -> describe(SCRIPT_CHECK, value) + (names.getOrNull(1)?.takeIf { it.isNotBlank() }?.let { ": $it" } ?: "")
            metricName == SCRUB_AGE -> "Last scrub ${value.toInt()} days ago" + if (listed.isNotEmpty()) " ($listed)" else ""
            value > 0f && listed.isNotEmpty() -> describe(metricName, value) + ": $listed"
            else -> describe(metricName, value)
        }
    }

    private fun plural(n: Int, one: String, many: String = one + "s") = "$n ${if (n == 1) one else many}"
}
