package com.jetsetslow.omniterm.billing

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.jetsetslow.omniterm.TestAndroidKeyStore
import com.jetsetslow.omniterm.withHostLimitFixture
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The source build has no purchases and no host limit, so it never asks which host to keep. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class SourceBuildHostLimitRobolectricTest {
    @get:Rule val keyStore = TestAndroidKeyStore()

    @Test
    fun theSourceBuildNeverAsksWhichHostToKeep() = withHostLimitFixture {
        addHosts("Alpha", "Beta", "Gamma")
        val licence = createLicenseController(ApplicationProvider.getApplicationContext<Context>())
        listOf(licence::start, licence::refresh, licence::onResume).forEach { step ->
            step()
            val state = licence.state.value
            onMain { model.updateLicenseEntitlement(state.enabled, state.unlock) }
            assertFalse(promptShows())
        }
        assertFalse(onMain { model.hasHostLimit })
        assertEquals(listOf("Alpha", "Beta", "Gamma"), hostNames())
    }
}
