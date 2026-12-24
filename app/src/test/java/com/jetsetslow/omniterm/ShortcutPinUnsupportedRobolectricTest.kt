package com.jetsetslow.omniterm

import android.content.Context
import android.content.pm.ShortcutManager
import androidx.test.core.app.ApplicationProvider
import com.jetsetslow.omniterm.data.ServerEntity
import com.jetsetslow.omniterm.ui.ShortcutHelper
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowToast

/** Pinning a host's shortcut on a launcher that cannot pin says so instead of doing nothing. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ShortcutPinUnsupportedRobolectricTest {

    @Test
    fun pinningOnALauncherWithoutPinSupportTellsTheUser() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        shadowOf(context.getSystemService(ShortcutManager::class.java)).setIsRequestPinShortcutSupported(false)

        ShortcutHelper.pinServerShortcut(
            context,
            ServerEntity(name = "fixture", host = "fixture.invalid", username = "fixture"),
        )

        assertEquals(
            context.getString(R.string.pin_shortcut_unsupported),
            ShadowToast.getTextOfLatestToast(),
        )
    }
}
