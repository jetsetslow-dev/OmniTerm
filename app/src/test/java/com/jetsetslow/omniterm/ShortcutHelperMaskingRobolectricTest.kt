package com.jetsetslow.omniterm

import android.app.Application
import android.content.Intent
import androidx.core.content.pm.ShortcutInfoCompat
import androidx.core.content.pm.ShortcutManagerCompat
import androidx.test.core.app.ApplicationProvider
import com.jetsetslow.omniterm.data.NetworkShareEntity
import com.jetsetslow.omniterm.data.ServerEntity
import com.jetsetslow.omniterm.incoming.LaunchProof
import com.jetsetslow.omniterm.ui.HostDisplay
import com.jetsetslow.omniterm.ui.ShortcutHelper
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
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

    @Test
    fun hidingOnKeepsUnnamedHostsAddressOutOfTheSplitShortcut() {
        HostDisplay.hideSensitiveInfo = true
        ShortcutHelper.pushSplitTerminalShortcut(application, server(name = ""), server(name = "", id = 2))

        val shortcut = ShortcutManagerCompat.getDynamicShortcuts(application).single()
        assertEquals("Split: host / host", shortcut.shortLabel.toString())
        assertEquals("Split Terminal: host and host", shortcut.longLabel.toString())
    }

    @Test
    fun hidingOffStillShowsTheSplitHostsAddresses() {
        HostDisplay.hideSensitiveInfo = false
        ShortcutHelper.pushSplitTerminalShortcut(application, server(name = ""), server(name = "", id = 2))

        val shortcut = ShortcutManagerCompat.getDynamicShortcuts(application).single()
        assertEquals("Split: $ADDRESS / $ADDRESS", shortcut.shortLabel.toString())
        assertEquals("Split Terminal: $ADDRESS and $ADDRESS", shortcut.longLabel.toString())
    }

    @Test
    fun aNamedSplitKeepsItsNamesWhileHiding() {
        HostDisplay.hideSensitiveInfo = true
        ShortcutHelper.pushSplitTerminalShortcut(application, server(name = "prod-db"), server(name = "prod-cache", id = 2))

        val shortcut = ShortcutManagerCompat.getDynamicShortcuts(application).single()
        assertEquals("Split: prod-db / prod-cache", shortcut.shortLabel.toString())
        assertEquals("Split Terminal: prod-db and prod-cache", shortcut.longLabel.toString())
    }

    @Test
    fun hidingOnKeepsAnUnnamedSharesAddressOutOfItsShortcut() {
        HostDisplay.hideSensitiveInfo = true
        ShortcutHelper.pushNetworkShareShortcut(application, share(name = ""))

        val shortcut = ShortcutManagerCompat.getDynamicShortcuts(application).single()
        assertEquals("Share: share", shortcut.shortLabel.toString())
        assertEquals("Open Network Share share", shortcut.longLabel.toString())
    }

    @Test
    fun hidingOffStillShowsTheShareAddress() {
        HostDisplay.hideSensitiveInfo = false
        ShortcutHelper.pushNetworkShareShortcut(application, share(name = ""))

        val shortcut = ShortcutManagerCompat.getDynamicShortcuts(application).single()
        assertEquals("Share: $ADDRESS", shortcut.shortLabel.toString())
        assertEquals("Open Network Share $ADDRESS", shortcut.longLabel.toString())
    }

    @Test
    fun aNamedShareKeepsItsNameWhileHiding() {
        HostDisplay.hideSensitiveInfo = true
        ShortcutHelper.pushNetworkShareShortcut(application, share(name = "media"))

        val shortcut = ShortcutManagerCompat.getDynamicShortcuts(application).single()
        assertEquals("Share: media", shortcut.shortLabel.toString())
        assertEquals("Open Network Share media", shortcut.longLabel.toString())
    }

    @Test
    fun everyShortcutCarriesTheProofAndAnOlderOneGetsIt() {
        ShortcutHelper.pushServerShortcut(application, server(name = "prod-db", id = 1))
        ShortcutHelper.pushSplitTerminalShortcut(application, server(name = "prod-db", id = 1), server(name = "prod-cache", id = 2))
        ShortcutHelper.pushNetworkShareShortcut(application, share(name = "media"))
        val made = ShortcutManagerCompat.getDynamicShortcuts(application)
        assertEquals(3, made.size)
        made.forEach { assertTrue(it.id, LaunchProof.isOn(application, it.intent)) }

        val older = made.map { shortcut ->
            ShortcutInfoCompat.Builder(application, shortcut.id)
                .setShortLabel(shortcut.shortLabel).setLongLabel(shortcut.longLabel!!)
                .setIntent(Intent(shortcut.intent).also(LaunchProof::consume))
                .build()
        }
        ShortcutManagerCompat.removeAllDynamicShortcuts(application)
        older.forEach { ShortcutManagerCompat.pushDynamicShortcut(application, it) }
        ShortcutManagerCompat.getDynamicShortcuts(application).forEach { assertFalse(it.id, LaunchProof.isOn(application, it.intent)) }

        ShortcutHelper.proveOlderShortcuts(application)
        val updated = ShortcutManagerCompat.getDynamicShortcuts(application).associateBy { it.id }
        assertEquals(made.map { it.id }.toSet(), updated.keys)
        made.forEach { shortcut ->
            val now = updated.getValue(shortcut.id)
            assertTrue(shortcut.id, LaunchProof.isOn(application, now.intent))
            assertEquals(shortcut.shortLabel.toString(), now.shortLabel.toString())
            assertEquals(
                shortcut.intent.getIntExtra("shortcut_server_id", 0),
                now.intent.getIntExtra("shortcut_server_id", 0),
            )
        }
    }

    private fun server(name: String, id: Int = 0) = ServerEntity(id = id, name = name, host = ADDRESS, username = "deploy")

    private fun share(name: String) = NetworkShareEntity(name = name, address = ADDRESS)

    private companion object {
        const val ADDRESS = "10.0.0.8"
    }
}
