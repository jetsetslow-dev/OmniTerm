package com.jetsetslow.omniterm

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import com.jetsetslow.omniterm.automation.RunNotifications
import com.jetsetslow.omniterm.data.Automation
import com.jetsetslow.omniterm.data.RunNotify
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class RunNotificationsRobolectricTest {
    private val application: Application get() = ApplicationProvider.getApplicationContext()

    @Test
    fun keysThatCollidedInTheOldHashSpaceGetDistinctLiveIds() {
        assertNotEquals(RunNotifications.idFor("run-20"), RunNotifications.idFor("run-101"))
    }

    @Test
    fun twoThousandLiveRunsGetDistinctIds() {
        val ids = (0 until 2_000).map { RunNotifications.idFor("live-run-$it") }

        assertEquals(2_000, ids.toSet().size)
    }

    @Test
    fun theSameLiveRunKeepsItsId() {
        val id = RunNotifications.idFor("stable-run")

        assertEquals(id, RunNotifications.idFor("stable-run"))
    }

    @Test
    fun idsAvoidOtherComponentRanges() {
        val ids = (0 until 2_000).map { RunNotifications.idFor("range-run-$it") }

        assertFalse(ids.any { it == SessionService.MAIN_NOTIFICATION_ID })
        assertFalse(ids.any { it == 7_101 || it in 7_200..8_199 })
        assertFalse(ids.any {
            it == LongOperationService.PROGRESS_NOTIFICATION_ID ||
                it == LongOperationService.COMPLETION_NOTIFICATION_ID
        })
        assertFalse(ids.any { it in 0x4F4D0000..0x4F4DFFFF })
    }

    @Test
    fun aPostedResultKeepsItsIdSoNoLaterRunOverwritesIt() {
        val firstId = RunNotifications.idFor("posted-result-keeps")

        finish("posted-result-keeps", RunNotify.ALWAYS)

        assertEquals(firstId, RunNotifications.idFor("posted-result-keeps"))
        assertNotEquals(firstId, RunNotifications.idFor("posted-result-later-run"))
    }

    @Test
    fun cancellingAResultReleasesItsIdForAnotherRun() {
        val firstId = RunNotifications.idFor("cancelled-result-release")

        finish("cancelled-result-release", RunNotify.OFF)

        assertEquals(firstId, RunNotifications.idFor("cancelled-result-successor"))
    }

    private fun finish(runKey: String, policy: String) {
        RunNotifications(application, runKey, "script", "test", policy)
            .finished(Automation.RunResult(emptyList(), "stopped", runKey))
    }
}
