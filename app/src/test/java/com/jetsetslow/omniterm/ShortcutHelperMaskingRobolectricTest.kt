package com.jetsetslow.omniterm

import android.app.Application
import androidx.core.content.pm.ShortcutManagerCompat
import androidx.test.core.app.ApplicationProvider
import com.jetsetslow.omniterm.data.ServerEntity
import com.jetsetslow.omniterm.ui.HostDisplay
import com.jetsetslow.omniterm.ui.ShortcutHelper
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * The launcher shortcut of a host carries its name. A host saved without a name has only its
 * address, which "Hide sensitive info" must keep out of the published shortcut.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ShortcutHelperMaskingRobolectricTest {

    private val application = ApplicationProvider.getApplicationContext<Application>()

    @After
    fun reset() {
        HostDisplay.hideSensitiveInfo = false
        ShortcutManagerCompat.removeAllDynamicShortcuts(application)
    }

    @Test
    fun hidingOnKeepsAnUnnamedHostsAddressOutOfItsShortcut() {
        HostDisplay.hideSensitiveInfo = true
        ShortcutHelper.pushServerShortcut(application, server(name = ""))

        val shortcut = ShortcutManagerCompat.getDynamicShortcuts(application).single()
        assertEquals("host", shortcut.shortLabel.toString())
        assertEquals("Connect to host", shortcut.longLabel.toString())
    }

    @Test
    fun hidingOffStillShowsTheAddress() {
        HostDisplay.hideSensitiveInfo = false
        ShortcutHelper.pushServerShortcut(application, server(name = ""))

        val shortcut = ShortcutManagerCompat.getDynamicShortcuts(application).single()
        assertEquals(ADDRESS, shortcut.shortLabel.toString())
        assertEquals("Connect to $ADDRESS", shortcut.longLabel.toString())
    }

    @Test
    fun aNamedHostKeepsItsNameWhileHiding() {
        HostDisplay.hideSensitiveInfo = true
        ShortcutHelper.pushServerShortcut(application, server(name = "prod-db"))

        val shortcut = ShortcutManagerCompat.getDynamicShortcuts(application).single()
        assertEquals("prod-db", shortcut.shortLabel.toString())
        assertEquals("Connect to prod-db", shortcut.longLabel.toString())
    }

    private fun server(name: String) = ServerEntity(name = name, host = ADDRESS, username = "deploy")

    private companion object {
        const val ADDRESS = "10.0.0.8"
    }
}
