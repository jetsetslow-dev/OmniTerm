package com.jetsetslow.omniterm

import com.jetsetslow.omniterm.ui.alertMountOptions
import com.jetsetslow.omniterm.ui.alertMountPoint
import org.junit.Assert.assertEquals
import org.junit.Test

class AlertMountTest {
    @Test
    fun aBlankMountFallsBackToTheRootAndTheEnteredOneIsTrimmed() {
        assertEquals("/", alertMountPoint("Disk Usage", ""))
        assertEquals("/", alertMountPoint("Disk Usage", "   "))
        assertEquals("/", alertMountPoint("Disk Usage", "/"))
        assertEquals("/data", alertMountPoint("Disk Usage", " /data "))
        assertEquals("/srv/media", alertMountPoint("Disk Usage", "/srv/media"))
    }

    @Test
    fun savingADiskRuleCarriesTheChosenMountNotTheRootLiteral() {
        // The value the editor hands to addAlertRule / updateAlertRule for a Disk rule.
        assertEquals("/data", alertMountPoint("Disk Usage", "/data"))
        assertEquals("/data", alertMountPoint("Disk Usage", " /data "))
    }

    @Test
    fun aMountIsOnlySavedForADiskRule() {
        assertEquals("/", alertMountPoint("CPU Usage", "/data"))
        assertEquals("/", alertMountPoint("Memory Usage", ""))
    }

    @Test
    fun mountOptionsComeFromThePickedHostsLastSeenMounts() {
        val byHost = mapOf(
            1 to listOf("/", "/data"),
            2 to listOf("/data", "/srv"),
        )
        assertEquals(listOf("/", "/data"), alertMountOptions(byHost, listOf(1)))
        assertEquals(listOf("/data", "/srv"), alertMountOptions(byHost, listOf(2)))
        assertEquals(listOf("/", "/data", "/srv"), alertMountOptions(byHost, listOf(1, 2)))
        assertEquals(listOf("/data", "/srv", "/"), alertMountOptions(byHost, listOf(2, 1)))
    }

    @Test
    fun allHostsOffersTheUnionOfEveryHostsMounts() {
        val byHost = mapOf(
            1 to listOf("/", "/data"),
            2 to listOf("/srv", "/data"),
            3 to listOf("/mnt"),
        )
        assertEquals(listOf("/", "/data", "/srv", "/mnt"), alertMountOptions(byHost, listOf(0)))
    }

    @Test
    fun mountOptionsAreTrimmedDedupedAndBlankFree() {
        val byHost = mapOf(1 to listOf(" /data ", "", "  ", "/data", "/srv"))
        assertEquals(listOf("/data", "/srv"), alertMountOptions(byHost, listOf(1)))
        assertEquals(emptyList<String>(), alertMountOptions(byHost, listOf(9)))
        assertEquals(emptyList<String>(), alertMountOptions(emptyMap(), listOf(0)))
        assertEquals(emptyList<String>(), alertMountOptions(byHost, emptyList()))
    }
}
