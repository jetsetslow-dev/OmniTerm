package com.jetsetslow.omniterm.ui

import com.jetsetslow.omniterm.data.AppSettingEntity

/**
 * The settings the screens' model has saved and not yet seen come back from the database.
 *
 * A setter shows its new value at once and writes it in the background, and the model reads every
 * setting again from each list the database sends. A list read before a write landed (the first
 * read, or the one a neighbouring setting's write sent) still held the old value, and put it back
 * on screen until the write's own list came: a Fleet run's rolling options are three settings
 * written one after another, so the failure share read 0 for a moment after 25 was picked, and a
 * run or a check in that moment used 0. [over] keeps each saved value in such a list until a list
 * holds it; a write that fails lets the stored value back.
 *
 * Used on the main thread only.
 */
internal class SettingWrites {
    private val pending = LinkedHashMap<String, String>()

    /**
     * Bumped when the pending writes are discarded wholesale (a backup restore, whose values must
     * win): a write launched before the bump checks it before it touches the database, so a value
     * queued before the restore cannot land after it and overwrite the restored one.
     */
    private var discardEpoch = 0

    fun discardEpoch(): Int = discardEpoch

    /** Forget every pending value and invalidate writes launched so far. Restore-only. */
    fun discardPending() {
        pending.clear()
        discardEpoch++
    }

    /** [key] is being saved as [value]; until it is back, lists read before keep showing [value]. */
    fun saving(key: String, value: String) {
        pending[key] = value
    }

    /**
     * The write of [key] as [value] has ended. When it [failed], or [latest] (the newest list) holds
     * it already, nothing is waiting for it any more. A newer save of [key] keeps waiting.
     */
    fun ended(key: String, value: String, latest: List<AppSettingEntity>, failed: Boolean) {
        if (pending[key] != value) return
        if (failed || latest.any { it.key == key && it.value == value }) pending.remove(key)
    }

    /** [stored] with every saved value that has not come back yet in place of what it holds. */
    fun over(stored: List<AppSettingEntity>): List<AppSettingEntity> {
        if (pending.isEmpty()) return stored
        val values = stored.associate { it.key to it.value }
        pending.entries.removeAll { (key, value) -> values[key] == value }
        if (pending.isEmpty()) return stored
        return stored.filterNot { it.key in pending } + pending.map { (key, value) -> AppSettingEntity(key, value) }
    }
}
