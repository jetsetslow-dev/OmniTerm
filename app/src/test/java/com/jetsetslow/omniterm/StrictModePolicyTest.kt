package com.jetsetslow.omniterm

import android.os.StrictMode
import androidx.test.core.app.ApplicationProvider
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** StrictMode reports every violation in the log in debug builds, and is not installed in release builds. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class StrictModePolicyTest {
    private val detectedThread = StrictMode.ThreadPolicy.Builder().detectAll().penaltyLog().build()
    private val detectedVm = StrictMode.VmPolicy.Builder().detectAll().penaltyLog().build()

    @After
    fun reset() {
        StrictMode.setThreadPolicy(StrictMode.ThreadPolicy.LAX)
        StrictMode.setVmPolicy(StrictMode.VmPolicy.LAX)
    }

    @Test
    fun aDebugBuildDetectsEverythingAndOnlyLogs() {
        assertTrue("unit tests build the debug variant", BuildConfig.DEBUG)
        StrictMode.setThreadPolicy(StrictMode.ThreadPolicy.LAX)
        StrictMode.setVmPolicy(StrictMode.VmPolicy.LAX)
        ApplicationProvider.getApplicationContext<OmniTermApplication>().onCreate()
        assertEquals(detectedThread.toString(), StrictMode.getThreadPolicy().toString())
        assertEquals(detectedVm.toString(), StrictMode.getVmPolicy().toString())
    }

    @Test
    fun aReleaseBuildInstallsNoPolicy() {
        StrictMode.setThreadPolicy(StrictMode.ThreadPolicy.LAX)
        StrictMode.setVmPolicy(StrictMode.VmPolicy.LAX)
        installStrictMode(debug = false)
        assertEquals(StrictMode.ThreadPolicy.LAX.toString(), StrictMode.getThreadPolicy().toString())
        assertEquals(StrictMode.VmPolicy.LAX.toString(), StrictMode.getVmPolicy().toString())
    }
}
