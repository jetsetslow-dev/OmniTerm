package com.jetsetslow.omniterm

import com.jetsetslow.omniterm.automation.AutomationRunner
import com.jetsetslow.omniterm.data.ServerEntity
import com.jetsetslow.omniterm.ui.FleetTargetMode
import com.jetsetslow.omniterm.ui.FleetTargets
import com.jetsetslow.omniterm.ui.fleetHosts
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * A host left out of Fleet in its server form (owner, 2026-12-08: "an option in server config to
 * exclude servers from fleet mode") is reached by no Fleet pick, schedule, Tasker or AI assistant
 * run, however it is named, and the runs that name it say it was skipped.
 */
class FleetExclusionTest {
    private val inFleet = ServerEntity(id = 1, name = "web", host = "192.0.2.1", username = "u", groupName = "lab", tags = "prod")
    private val leftOut = ServerEntity(id = 2, name = "nas", host = "192.0.2.2", username = "u", groupName = "lab", tags = "prod", inFleet = false)

    @Test
    fun noFleetPickReachesAHostLeftOutOfFleet() {
        val picks = listOf(
            FleetTargets(FleetTargetMode.Servers, serverIds = setOf(1, 2)),
            FleetTargets(FleetTargetMode.Groups, groups = setOf("lab")),
            FleetTargets(FleetTargetMode.Tags, tags = listOf("prod")),
            FleetTargets(FleetTargetMode.Tags, tags = listOf("prod"), allTags = true),
        )
        for (targets in picks) {
            assertEquals("${targets.mode}", listOf("web"), fleetHosts(listOf(inFleet, leftOut)).filter(targets::matches).map { it.name })
        }
    }

    @Test
    fun aTaskerOrAssistantRunSkipsItAndSaysWhy() {
        val (run, skipped) = AutomationRunner.inFleetOnly(listOf(inFleet, leftOut), "left out of Fleet")
        assertEquals(listOf("web"), run.map { it.name })
        assertEquals(listOf("nas"), skipped.map { it.name })
        assertTrue(skipped.single().skipped)
        assertEquals("left out of Fleet", skipped.single().note)
    }
}
