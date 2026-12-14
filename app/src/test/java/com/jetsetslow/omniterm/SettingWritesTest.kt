package com.jetsetslow.omniterm

import com.jetsetslow.omniterm.data.AppSettingEntity
import com.jetsetslow.omniterm.ui.SettingWrites
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

/**
 * A setting saved on screen is not put back by a list of settings read before its write landed
 * (FleetRollingRunRobolectricTest's rolling options read 0 for a moment after 25 was picked).
 */
class SettingWritesTest {

    private fun value(list: List<AppSettingEntity>, key: String) = list.singleOrNull { it.key == key }?.value

    @Test
    fun aListReadBeforeTheWriteLandedKeepsTheSavedValue() {
        val writes = SettingWrites()
        writes.saving("broadcast_batch_size", "1")
        writes.saving("broadcast_failure_percent", "25")
        // The first list, read before either write landed: neither row yet.
        assertEquals("25", value(writes.over(emptyList()), "broadcast_failure_percent"))
        assertEquals("1", value(writes.over(emptyList()), "broadcast_batch_size"))
        // The list the batch size's write sent: the failure share's write has not landed yet.
        val between = listOf(AppSettingEntity("broadcast_batch_size", "1"), AppSettingEntity("broadcast_failure_percent", "0"))
        assertEquals("25", value(writes.over(between), "broadcast_failure_percent"))
        assertEquals("1", value(writes.over(between), "broadcast_batch_size"))
    }

    @Test
    fun onceTheValueIsBackALaterChangeFromElsewhereShows() {
        val writes = SettingWrites()
        writes.saving("host_sort", "cpu")
        val back = listOf(AppSettingEntity("host_sort", "cpu"))
        assertEquals(back, writes.over(back))
        // A restore writes another value afterwards: it is shown, not the old save.
        val restored = listOf(AppSettingEntity("host_sort", "memory"))
        assertEquals(restored, writes.over(restored))
    }

    @Test
    fun aWriteThatEndedWithItsValueAlreadyListedOrFailedWaitsNoLonger() {
        val writes = SettingWrites()
        writes.saving("host_sort", "cpu")
        // Saved as it already was: no new list comes, the newest one holds it.
        writes.ended("host_sort", "cpu", listOf(AppSettingEntity("host_sort", "cpu")), failed = false)
        val other = listOf(AppSettingEntity("host_sort", "name"))
        assertEquals(other, writes.over(other))

        writes.saving("host_sort", "cpu")
        writes.ended("host_sort", "cpu", other, failed = true)
        assertEquals("a failed write lets the stored value back", other, writes.over(other))
    }

    /**
     * The restore discard: a write that captured the epoch before [SettingWrites.discardPending]
     * (a restore draining pending writes) no longer matches after it, so persistSettingNow
     * discards it instead of overwriting the restored value — the epoch Pin-throttle writes
     * now capture at record time travels through this same check.
     */
    @Test
    fun aWriteLaunchedBeforeARestoreDiscardIsInvalidatedByTheEpoch() {
        val writes = SettingWrites()
        val epochAtRecord = writes.discardEpoch()
        writes.discardPending()
        assertNotEquals(epochAtRecord, writes.discardEpoch())
        // A write captured after the discard matches the new epoch and goes through.
        assertEquals(writes.discardEpoch(), writes.discardEpoch())
    }

    @Test
    fun aNewerSaveOfTheSameSettingKeepsWaitingWhenTheOlderOneEnds() {
        val writes = SettingWrites()
        writes.saving("host_sort", "cpu")
        writes.saving("host_sort", "memory")
        writes.ended("host_sort", "cpu", listOf(AppSettingEntity("host_sort", "cpu")), failed = false)
        assertEquals("memory", value(writes.over(listOf(AppSettingEntity("host_sort", "cpu"))), "host_sort"))
    }
}
