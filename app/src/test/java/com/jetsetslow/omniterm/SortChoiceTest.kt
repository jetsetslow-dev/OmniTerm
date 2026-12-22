package com.jetsetslow.omniterm

import com.jetsetslow.omniterm.data.DiskRate
import com.jetsetslow.omniterm.data.SimProcess
import com.jetsetslow.omniterm.ui.FileSortField
import com.jetsetslow.omniterm.ui.HostSort
import com.jetsetslow.omniterm.ui.ProcessSort
import com.jetsetslow.omniterm.ui.SftpSortOption
import com.jetsetslow.omniterm.ui.SortChoice
import com.jetsetslow.omniterm.ui.SortDirection
import com.jetsetslow.omniterm.ui.sortProcesses
import com.jetsetslow.omniterm.ui.sortedByReading
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The one sort every list uses (owner, 2026-12-08: "keep the sort items and add an arrow which
 * says up or down"): a tap on the field in use turns it round, a tap on another starts that one its
 * own way, and the arrow follows.
 */
class SortChoiceTest {
    @Test
    fun readingsSortStablyWithUnknownValuesLast() {
        val readings = listOf(
            "middle-first" to 2.0,
            "missing-first" to null,
            "high" to 3.0,
            "not-a-number" to Double.NaN,
            "low" to 1.0,
            "middle-second" to 2.0,
            "missing-last" to null,
        )
        val unknown = listOf("missing-first", "not-a-number", "missing-last")
        val lowToHigh = listOf("low", "middle-first", "middle-second", "high") + unknown
        val highToLow = listOf("high", "middle-first", "middle-second", "low") + unknown
        val cases = listOf(
            Triple(SortDirection.Natural, false, lowToHigh),
            Triple(SortDirection.Reversed, false, highToLow),
            Triple(SortDirection.Natural, true, highToLow),
            Triple(SortDirection.Reversed, true, lowToHigh),
        )

        for ((direction, highestFirst, expected) in cases) {
            val sorted = readings.sortedByReading(direction, highestFirst) { it.second }
            assertEquals("$direction, highestFirst=$highestFirst", expected, sorted.map { it.first })
        }
    }

    @Test
    fun aSecondTapTurnsTheFieldRoundAndAnotherFieldStartsItsOwnWay() {
        val byName = SortChoice(HostSort.Name)
        val zToA = byName.pick(HostSort.Name)
        assertEquals(SortChoice(HostSort.Name, SortDirection.Reversed), zToA)
        assertEquals(byName, zToA.pick(HostSort.Name))
        // CPU after Name Z to A: busiest first, its own way, not "the other way" carried over.
        assertEquals(SortChoice(HostSort.Cpu, SortDirection.Natural), zToA.pick(HostSort.Cpu))
    }

    @Test
    fun theArrowPointsUpForAToZAndLowestFirst() {
        assertTrue("Name A to Z", SortChoice(HostSort.Name).runsUp(HostSort.Name.naturalUp))
        assertFalse("Name Z to A", SortChoice(HostSort.Name, SortDirection.Reversed).runsUp(HostSort.Name.naturalUp))
        assertFalse("CPU busiest first", SortChoice(HostSort.Cpu).runsUp(HostSort.Cpu.naturalUp))
        assertTrue("CPU idlest first", SortChoice(HostSort.Cpu, SortDirection.Reversed).runsUp(HostSort.Cpu.naturalUp))
        assertFalse("Modified newest first", FileSortField.Modified.natural.choice.runsUp(FileSortField.Modified.naturalUp))
    }

    /** Every saved Files order is one field one way, and comes back as itself: old backups keep their order. */
    @Test
    fun everySavedFilesOrderIsOneFieldOneWay() {
        for (option in SftpSortOption.entries) {
            val choice = option.choice
            assertEquals(option.name, option, choice.field.option(choice.direction))
        }
        assertEquals(SortChoice(FileSortField.Modified, SortDirection.Reversed), SftpSortOption.ModifiedAsc.choice)
        assertEquals(SortChoice(FileSortField.Size), SftpSortOption.SizeDesc.choice)
    }

    @Test
    fun processesSortIdlestFirstTheOtherWayWithUnreadOnesLast() {
        val procs = listOf(
            SimProcess(1, "a", "u", 5f, 1f, "S", "1K", disk = null),
            SimProcess(2, "b", "u", 50f, 3f, "S", "1K", disk = DiskRate(10, 0)),
            SimProcess(3, "c", "u", 1f, 2f, "S", "1K", disk = DiskRate(0, 50)),
        )
        assertEquals(listOf(2, 1, 3), sortProcesses(procs, ProcessSort.Cpu).map { it.pid })
        assertEquals(listOf(3, 1, 2), sortProcesses(procs, ProcessSort.Cpu, SortDirection.Reversed).map { it.pid })
        assertEquals(listOf(2, 3, 1), sortProcesses(procs, ProcessSort.Disk, SortDirection.Reversed).map { it.pid })
    }
}
