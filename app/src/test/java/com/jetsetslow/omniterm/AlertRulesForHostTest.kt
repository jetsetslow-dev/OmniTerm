package com.jetsetslow.omniterm

import com.jetsetslow.omniterm.data.AlertRuleEntity
import com.jetsetslow.omniterm.ui.alertRulesForHost
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AlertRulesForHostTest {
    private fun rule(id: Int, serverId: Int) = AlertRuleEntity(
        id = id, serverId = serverId, metricName = "CPU Usage", thresholdValue = 80f, severity = "CRITICAL",
    )

    private val rules = listOf(rule(1, 4), rule(2, 0), rule(3, 5))

    @Test
    fun withoutAHostEveryRuleIsListed() {
        assertEquals(listOf(1, 2, 3), alertRulesForHost(rules, null).map { it.id })
    }

    @Test
    fun aHostListsItsOwnRulesAndTheAllHostOnes() {
        assertEquals(listOf(1, 2), alertRulesForHost(rules, 4).map { it.id })
    }

    @Test
    fun anotherHostsRuleIsLeftOut() {
        assertTrue(alertRulesForHost(rules, 4).none { it.serverId == 5 })
    }
}
