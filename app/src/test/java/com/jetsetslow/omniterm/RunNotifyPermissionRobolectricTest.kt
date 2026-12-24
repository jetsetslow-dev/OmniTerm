package com.jetsetslow.omniterm

import android.Manifest
import android.app.Application
import android.app.NotificationManager
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContract
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.core.app.ActivityOptionsCompat
import androidx.test.core.app.ApplicationProvider
import com.jetsetslow.omniterm.data.RunNotify
import com.jetsetslow.omniterm.ui.RunNotifyPicker
import com.jetsetslow.omniterm.ui.theme.MyApplicationTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Choosing to be notified about a run asks for Android's permission when it is missing, and says so when it stays missing. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35])
class RunNotifyPermissionRobolectricTest {
    @get:Rule val compose = createComposeRule()

    private val asked = mutableListOf<Any?>()
    private val notifications = shadowOf(
        ApplicationProvider.getApplicationContext<Application>().getSystemService(NotificationManager::class.java),
    )
    private var current by mutableStateOf(RunNotify.OFF)

    /** Answers each permission question at once: the person allows it or not. */
    private inner class Answering(val allow: Boolean) : ActivityResultRegistry() {
        override fun <I, O> onLaunch(requestCode: Int, contract: ActivityResultContract<I, O>, input: I, options: ActivityOptionsCompat?) {
            asked += input
            notifications.setNotificationsEnabled(allow)
            dispatchResult(requestCode, allow)
        }
    }

    private fun show(allowed: Boolean, allow: Boolean = false) {
        notifications.setNotificationsEnabled(allowed)
        val owner = object : ActivityResultRegistryOwner {
            override val activityResultRegistry: ActivityResultRegistry = Answering(allow)
        }
        compose.setContent {
            CompositionLocalProvider(LocalActivityResultRegistryOwner provides owner) {
                MyApplicationTheme { RunNotifyPicker(current, { current = it }, "run") }
            }
        }
    }

    @Test
    fun aRefusalSaysThatNothingWillBeShown() {
        show(allowed = false)
        compose.onNodeWithTag("run.blocked").assertDoesNotExist()
        compose.onNodeWithTag("run.${RunNotify.FAILURES}").performClick()
        compose.waitForIdle()
        assertEquals(listOf<Any?>(Manifest.permission.POST_NOTIFICATIONS), asked)
        assertEquals("the choice is kept", RunNotify.FAILURES, current)
        compose.onNodeWithTag("run.blocked").assertIsDisplayed()
    }

    @Test
    fun allowingItLeavesNoWarning() {
        show(allowed = false, allow = true)
        compose.onNodeWithTag("run.${RunNotify.ALWAYS}").performClick()
        compose.waitForIdle()
        assertEquals(1, asked.size)
        compose.onNodeWithTag("run.blocked").assertDoesNotExist()
    }

    @Test
    fun nothingIsAskedForOffOrWhenAlreadyAllowed() {
        show(allowed = true)
        compose.onNodeWithTag("run.${RunNotify.ALWAYS}").performClick()
        compose.waitForIdle()
        notifications.setNotificationsEnabled(false)
        compose.onNodeWithTag("run.${RunNotify.OFF}").performClick()
        compose.waitForIdle()
        assertEquals(emptyList<Any?>(), asked)
        compose.onNodeWithTag("run.blocked").assertDoesNotExist()
    }
}
