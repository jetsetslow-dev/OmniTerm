package com.jetsetslow.omniterm

import android.app.Application
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.test.core.app.ApplicationProvider
import com.jetsetslow.omniterm.data.AppDatabase
import com.jetsetslow.omniterm.data.AppRepository
import com.jetsetslow.omniterm.data.TunnelEntity
import com.jetsetslow.omniterm.data.TunnelKinds
import com.jetsetslow.omniterm.data.tunnel.GoTunnelEngine
import com.jetsetslow.omniterm.data.tunnel.LiveRoutes
import com.jetsetslow.omniterm.data.tunnel.RunningTunnel
import com.jetsetslow.omniterm.data.tunnel.TunnelEngine
import com.jetsetslow.omniterm.data.tunnel.TunnelLink
import com.jetsetslow.omniterm.data.tunnel.TunnelManager
import com.jetsetslow.omniterm.data.tunnel.TunnelNode
import com.jetsetslow.omniterm.ui.ShareTunnelRouteBadge
import com.jetsetslow.omniterm.ui.TunnelRouteBadge
import com.jetsetslow.omniterm.ui.theme.MyApplicationTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.After
import org.junit.Assume.assumeFalse
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.IOException

/**
 * A tunnel renamed while it runs is named by its new name wherever a connection through it shows
 * (owner, 2026-12-01: "when an existing tunnel name is updated the server on which it is
 * configured still shows the old name in the overview screen"). The running tunnel kept the name
 * it started with, and every badge read that copy until the tunnel started again.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35])
class TunnelRenameRobolectricTest {
    @get:Rule val compose = createComposeRule()
    // A saved tunnel's settings are encrypted with the phone's key store.
    @get:Rule val keyStore = TestAndroidKeyStore()

    private lateinit var repository: AppRepository

    @Before
    fun fakeEngine() {
        assumeFalse(
            "Robolectric native runtime is not available on Linux aarch64 hosts.",
            System.getProperty("os.name").equals("Linux", ignoreCase = true) &&
                System.getProperty("os.arch").equals("aarch64", ignoreCase = true),
        )
        TunnelManager.stopAll()
        LiveRoutes.clear()
        TunnelManager.engine = object : TunnelEngine {
            override fun check(kind: String, config: String): String? = null
            override fun start(kind: String, config: String, resolve: (String) -> List<String>, node: TunnelNode) = object : RunningTunnel {
                override fun dial(host: String, port: Int, timeoutMs: Int): TunnelLink = throw IOException("the test's tunnel carries nothing")
                override val connections = 0
                override val lastHandshake = 1L
                override val bytesIn = 0L
                override val bytesOut = 0L
                override fun close() {}
            }
        }
        repository = AppRepository(AppDatabase.getDatabase(ApplicationProvider.getApplicationContext<Application>()))
    }

    @After
    fun stopIt() {
        TunnelManager.stopAll()
        TunnelManager.engine = GoTunnelEngine
        LiveRoutes.clear()
    }

    @Test
    fun aHostAndAShareThroughARenamedTunnelShowItsNewName() = runBlocking {
        val tunnel = withContext(Dispatchers.IO) {
            repository.insertTunnel(TunnelEntity(name = "home-wg", kind = TunnelKinds.WIREGUARD, config = "conf"))
        }
        try {
            TunnelManager.attach(repository)
            withContext(Dispatchers.IO) { TunnelManager.start(tunnel) }
            LiveRoutes.record(LiveRoutes.host(HOST), LiveRoutes.COMMANDS, tunnel)
            LiveRoutes.record(LiveRoutes.share(SHARE), LiveRoutes.CHECK, tunnel)
            compose.setContent {
                MyApplicationTheme(darkTheme = false) {
                    androidx.compose.foundation.layout.Column {
                        TunnelRouteBadge(HOST)
                        TunnelRouteBadge(HOST, compact = true)
                        ShareTunnelRouteBadge(SHARE)
                    }
                }
            }
            compose.waitUntil(5_000) { badges("home-wg") == 3 }

            // Renamed in its editor, as the app saves it: the name alone, the tunnel keeps running.
            withContext(Dispatchers.IO) { repository.updateTunnel(tunnel, "lab-wg", null, "") }
            compose.waitUntil(5_000) { badges("lab-wg") == 3 }
            check(badges("home-wg") == 0) { "a badge still names the old name" }
        } finally {
            withContext(Dispatchers.IO) { repository.deleteTunnel(tunnel) }
        }
    }

    private fun badges(name: String) =
        compose.onAllNodesWithContentDescription("Connected through tunnel $name", useUnmergedTree = true).fetchSemanticsNodes().size

    private companion object {
        const val HOST = 41
        const val SHARE = 42
    }
}
