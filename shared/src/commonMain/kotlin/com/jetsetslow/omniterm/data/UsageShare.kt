package com.jetsetslow.omniterm.data

/**
 * The one place a usage figure becomes a percentage the app may show.
 *
 * Convention: every CPU percentage means "share of the whole machine", 0 to 100, the same as the
 * host CPU card. Tools such as `ps`, `docker stats` and Windows' per-process counters count one
 * core as 100%, so a busy multi-threaded process reads 350% on four cores; [cpuShare] divides
 * that by the core count. Memory, disk and other percentages go through [clamp] so a bad reading
 * (a filesystem reporting more used than size, a counter that wrapped) never shows above 100 or
 * below 0.
 */
object UsageShare {
    /** [percent] held to 0 to 100; a reading that is not a number counts as 0. */
    fun clamp(percent: Float): Float = if (percent.isNaN()) 0f else percent.coerceIn(0f, 100f)

    /** [used] of [total] as a percentage held to 0 to 100; 0 when [total] is not positive. */
    fun ratio(used: Long, total: Long): Float = if (total > 0) clamp(used * 100f / total) else 0f

    /** A 0 to 1 fraction (Proxmox reports CPU this way) as a percentage held to 0 to 100. */
    fun fraction(fraction: Float): Float = clamp(fraction * 100f)

    /**
     * A per-core CPU reading ([perCorePercent]: 100 is one core fully busy) as a share of a machine
     * with [cores] cores. With no usable core count the raw reading is kept and marked
     * [CpuShare.normalised] = false, so the screen can say "of one core" instead of showing a
     * wrong share.
     */
    fun cpuShare(perCorePercent: Float, cores: Int?): CpuShare {
        val raw = if (perCorePercent.isNaN()) 0f else perCorePercent.coerceAtLeast(0f)
        return if (cores != null && cores > 0) {
            CpuShare(percent = clamp(raw / cores), cores = raw / 100f, normalised = true)
        } else {
            CpuShare(percent = raw, cores = raw / 100f, normalised = false)
        }
    }

    /** [value] to one decimal without a locale-dependent formatter: 0.5, 1.2, 3.5, 4. */
    fun formatTenths(value: Float): String {
        val tenths = kotlin.math.round(value.coerceAtLeast(0f) * 10f).toInt()
        return if (tenths % 10 == 0) (tenths / 10).toString() else "${tenths / 10}.${tenths % 10}"
    }

    /** The core count in [text] (the first whole number, positive), or null. */
    fun parseCores(text: String?): Int? =
        text?.lineSequence()?.map { it.trim() }?.firstNotNullOfOrNull { it.toIntOrNull()?.takeIf { n -> n > 0 } }
}

/**
 * One CPU reading. [percent]: share of the whole machine, 0 to 100, when [normalised]; otherwise
 * the raw per-core figure ("of one core", may exceed 100). [cores]: how many cores' worth is busy.
 */
data class CpuShare(val percent: Float, val cores: Float, val normalised: Boolean)
