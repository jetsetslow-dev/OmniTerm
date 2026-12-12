package com.jetsetslow.omniterm

import com.jetsetslow.omniterm.ui.FleetScheduleZeroHosts
import com.jetsetslow.omniterm.ui.FleetTargetMode
import com.jetsetslow.omniterm.ui.FleetTargets
import com.jetsetslow.omniterm.ui.fleetScheduleZeroHosts
import org.junit.Assert.assertEquals
import org.junit.Test

/** Saving a schedule that matches no host today: explicit picks block, group/tag picks warn. */
class FleetScheduleZeroHostsTest {

    @Test
    fun explicitPicksResolvingToNoHostBlockSaving() {
        val targets = FleetTargets(FleetTargetMode.Servers, serverIds = setOf(9, 10))
        assertEquals(FleetScheduleZeroHosts.BLOCK_EXPLICIT, fleetScheduleZeroHosts(targets, hostsNow = 0))
    }

    @Test
    fun groupAndTagPicksResolvingToNoHostOnlyWarn() {
        val byGroup = FleetTargets(FleetTargetMode.Groups, groups = setOf("gone"))
        val byTag = FleetTargets(FleetTargetMode.Tags, tags = listOf("gone"))
        assertEquals(FleetScheduleZeroHosts.WARN_GROUP_OR_TAG, fleetScheduleZeroHosts(byGroup, hostsNow = 0))
        assertEquals(FleetScheduleZeroHosts.WARN_GROUP_OR_TAG, fleetScheduleZeroHosts(byTag, hostsNow = 0))
    }

    @Test
    fun anyMatchOrNothingPickedIsNotAZeroHostSchedule() {
        val explicit = FleetTargets(FleetTargetMode.Servers, serverIds = setOf(9))
        assertEquals(FleetScheduleZeroHosts.NONE, fleetScheduleZeroHosts(explicit, hostsNow = 1))
        assertEquals(FleetScheduleZeroHosts.NONE, fleetScheduleZeroHosts(FleetTargets(FleetTargetMode.Servers), hostsNow = 0))
        assertEquals(FleetScheduleZeroHosts.NONE, fleetScheduleZeroHosts(FleetTargets(FleetTargetMode.Groups), hostsNow = 0))
    }
}
