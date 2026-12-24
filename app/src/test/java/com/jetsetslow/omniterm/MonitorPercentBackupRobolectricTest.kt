package com.jetsetslow.omniterm

import com.jetsetslow.omniterm.ui.BackupHistory
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** org.json needs the Android runtime: restored backup rows are held to 0-100 like live ones. Uses only main's API. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class MonitorPercentBackupRobolectricTest {
    @Test
    fun restoredBackupHistoryIsHeldToZeroToOneHundred() {
        val point = JSONArray().put(1_700_000_000_000L).put(350.0).put(140.0).put(-5.0).put(4).put(0.0).put(0.0).put(JSONObject.NULL)
        val backup = JSONArray().put(JSONObject().put("serverId", 1).put("stepMs", 60_000L).put("points", JSONArray().put(point)))
        val row = BackupHistory.monitoringFrom(backup).getValue(1).single()
        assertEquals(100f, row.cpuUsage, 0f)
        assertEquals(100f, row.ramUsage, 0f)
        assertEquals(0f, row.diskUsage, 0f)
    }
}
