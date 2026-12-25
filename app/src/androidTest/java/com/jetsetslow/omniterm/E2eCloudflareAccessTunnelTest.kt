package com.jetsetslow.omniterm

import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.lifecycle.ViewModelProvider
import androidx.test.platform.app.InstrumentationRegistry
import com.jetsetslow.omniterm.data.AppDatabase
import com.jetsetslow.omniterm.data.AppRepository
import com.jetsetslow.omniterm.data.ServerEntity
import com.jetsetslow.omniterm.data.TunnelKinds
import com.jetsetslow.omniterm.data.tunnel.CloudflareAccessSettings
import com.jetsetslow.omniterm.data.tunnel.TunnelCannotCarry
import com.jetsetslow.omniterm.data.tunnel.TunnelManager
import com.jetsetslow.omniterm.data.tunnel.TunnelUse
import com.jetsetslow.omniterm.gotunnel.omnitunnel.Omnitunnel
import com.jetsetslow.omniterm.ui.AppViewModel
import com.jetsetslow.omniterm.ui.BroadcastStatus
import com.jetsetslow.omniterm.ui.Screen
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test

/**
 * Contract fake only; this test makes no connection to the Cloudflare service. It needs the
 * fixture's test library, which trusts the fake's CA (scripts/test-hosts/fixtures/cloudflare-access):
 * `scripts/build-tunnel.sh --access-fixture`, then the app built with `-Pomniterm.tunnelAar` set to
 * that library. With `./scripts/test-hosts.sh cloudflare-access` up, run
 * `./scripts/test-hosts.sh suite E2eCloudflareAccessTunnelTest omniterm_e2e_access=yes access_config access_ca user pass`:
 * the service token and CA reach the app's private files on adb's standard input. The host list's
 * badge names the tunnel for a host reached through it, and none on the Wi-Fi it is not needed on.
 */
class E2eCloudflareAccessTunnelTest {
    @get:Rule val rule = createAndroidComposeRule<MainActivity>()

    @Test fun serviceTokenSshRejectionsEncryptedEditingAndWifiBypass() {
        assumeTrue(E2eArgs.on("omniterm_e2e_access"))
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val settings = CloudflareAccessSettings.parse(E2eArgs.privateFile("access_config"))!!
        val access = settings.hostnames.single()
        val ca = E2eArgs.privateFile("access_ca")
        val user = E2eArgs.require("user")
        val pass = E2eArgs.require("pass")
        // The symbol is absent from production AARs. No production trust or endpoint setting.
        Omnitunnel::class.java.getMethod("cloudflareFixture", String::class.java, String::class.java)
            .invoke(null, ca, E2eArgs.get("access_endpoint") ?: "127.0.0.1:8447")
        val repo = AppRepository(AppDatabase.getDatabase(context))
        val vm = ViewModelProvider(rule.activity)[AppViewModel::class.java]
        val label = "E2E Access ${System.nanoTime()}"
        var tunnelId: Int? = null
        val hosts = mutableListOf<Int>()
        fun shown(tag: String) = rule.showsNode(hasTestTag(tag))
        fun action(block: ((String?) -> Unit) -> Unit) {
            val result = java.util.concurrent.CompletableFuture<String?>()
            rule.runOnUiThread { block { result.complete(it) } }
            rule.waitUntil(15_000) { result.isDone }
            assertNull(result.get())
        }
        fun addHost(inside: String): Int = runBlocking {
            repo.insertServer(ServerEntity(
                name = "$label ${hosts.size}", host = "127.0.0.1", port = 2201,
                username = user, authType = "password",
                authPassword = pass, tunnelId = tunnelId, tunnelHost = inside,
            )).toInt().also { id -> hosts += id; rule.waitUntil(15_000) { vm.servers.value.any { it.id == id } } }
        }
        fun command(id: Int, succeeds: Boolean) {
            val marker = "access-proof-${System.nanoTime()}"
            val (status, output) = rule.tunnelBroadcast(vm, id, "echo $marker")
            if (succeeds) { assertEquals(output, BroadcastStatus.Success, status); assertTrue(output.contains(marker)) }
            else { assertNotEquals(output, BroadcastStatus.Success, status); assertFalse(output.contains(marker)) }
        }
        fun testEditor(host: String, expected: String) {
            rule.onNodeWithTag("vpn.access.hostname").performScrollTo().performTextReplacement(host)
            rule.onNodeWithTag("vpn.access.test").performClick()
            rule.waitUntil(20_000) { shown("vpn.access.result") }
            rule.onNodeWithTag("vpn.access.result").assert(hasText(expected, substring = true))
        }
        val screenshotsBlocked = rule.allowE2eScreenshots(vm)
        try {
            rule.runOnUiThread { vm.isAppLocked = false; vm.navigateTo(Screen.VpnTunnels) }
            rule.waitUntil(15_000) { shown("vpn.add") }
            rule.onNodeWithTag("vpn.add").performClick()
            rule.waitUntil(10_000) { shown("vpn.add.access") }
            rule.onNodeWithTag("vpn.add.access").performClick()
            rule.onNodeWithTag("vpn.access.privacy").assert(hasText("third party", substring = true))
            rule.onNodeWithTag("vpn.name").performTextInput(label)
            rule.onNodeWithTag("vpn.access.id").performScrollTo().assert(SemanticsMatcher.keyIsDefined(androidx.compose.ui.semantics.SemanticsProperties.Password)).performTextInput(settings.clientId)
            rule.onNodeWithTag("vpn.access.secret").performScrollTo().assert(SemanticsMatcher.keyIsDefined(androidx.compose.ui.semantics.SemanticsProperties.Password)).performTextInput(settings.clientSecret)
            rule.onNodeWithTag("vpn.access.secret").performTextReplacement("wrong-fixture-value")
            testEditor(access, "rejected the service token for $access")
            rule.onNodeWithTag("vpn.access.secret").performTextReplacement(settings.clientSecret)
            // An underscore is a valid name: it is asked for (the fixture has no such server), not refused as typed.
            testEditor("my_server.example.test", "Cloudflare could not be reached at my_server.example.test")
            testEditor(access, "Connected to $access through Cloudflare Access")
            rule.onNodeWithTag("vpn.save").performClick()
            rule.waitUntil(15_000) { vm.tunnels.value.any { it.name == label } }
            val tunnel = vm.tunnels.value.single { it.name == label }.also { tunnelId = it.id }
            assertEquals(TunnelKinds.CLOUDFLARE_ACCESS, tunnel.kind)
            assertEquals("", tunnel.config)
            runBlocking {
                val raw = AppDatabase.getDatabase(context).tunnelDao().get(tunnel.id)!!.config
                assertFalse(raw.contains(settings.clientSecret)); assertFalse(raw.contains(settings.clientId))
                assertEquals(settings, CloudflareAccessSettings.parse(repo.getTunnel(tunnel.id)!!.config))
            }
            // Open the real host form and choose this kind through the existing shared picker.
            rule.runOnUiThread { vm.navigateTo(Screen.Servers); vm.addServerSheetRequested = true }
            rule.waitUntil(15_000) { shown("addHost.importSshConfig") }
            rule.onNodeWithText(context.getString(R.string.advanced)).performScrollTo().performClick()
            rule.onNodeWithTag("host.tunnel.${tunnel.id}").performScrollTo().performClick()
            // Picking the tunnel is all there is to do: its one hostname is picked with it and shown, with no field to type it in.
            rule.waitUntil(10_000) { shown("host.access.uses") }
            rule.onNodeWithTag("host.access.uses").performScrollTo().assert(hasText("Connects to $access through Cloudflare Access."))
            rule.onNodeWithTag("host.tunnelHost").assertDoesNotExist()
            // Cancel is on every tab and discards the draft without asking.
            rule.onNodeWithText(context.getString(R.string.cancel)).performClick()
            rule.runOnUiThread { vm.navigateTo(Screen.VpnTunnels) }
            rule.waitUntil(15_000) { shown("vpn.addHost.${tunnel.id}") }
            // The tunnel card opens Add host with this tunnel picked and the address filled from it.
            rule.onNodeWithTag("vpn.addHost.${tunnel.id}").performScrollTo().performClick()
            // Opened filled in, it offers no SSH config import; the note under the port says the tunnel is picked.
            rule.waitUntil(15_000) { shown("host.port.accessNote") }
            rule.onNodeWithText(context.getString(R.string.advanced)).performScrollTo().performClick()
            rule.onNodeWithTag("host.access.uses").performScrollTo().assert(hasText(access, substring = true))
            rule.onNodeWithText(context.getString(R.string.cancel)).performClick()
            rule.runOnUiThread { vm.navigateTo(Screen.VpnTunnels) }
            rule.waitUntil(15_000) { shown("vpn.edit.${tunnel.id}") }
            val reached = addHost(access)
            command(reached, true)
            // The tunnel's one hostname is one server: a host that names none (127.0.0.1) is not sent to it.
            command(addHost(""), false)
            // The token goes to no hostname the tunnel does not list, not even one Cloudflare serves.
            command(addHost("reject.access.test"), false)
            rule.assertTunnelBadge(vm, reached, tunnel.id, label, shot = "access-badge-through-tunnel")
            // Access reaches only the SSH service its hostname publishes: anything else, such as a
            // port check or a web client, is refused rather than sent into that SSH service.
            val other = runCatching { TunnelManager.dial(tunnel.id, access, 443, 10_000, TunnelUse.OTHER) }
            assertTrue("$other", other.exceptionOrNull() is TunnelCannotCarry)
            // An idle connection stays open. The fake, as Cloudflare does, closes a WebSocket that
            // carries nothing for 100 s, and the tunnel pings every 54 s. sshd sends its key
            // exchange only after the client's version line, so that reply is new data after the wait.
            TunnelManager.dial(tunnel.id, access, 22, 10_000, TunnelUse.SSH).use { open ->
                open.setReadTimeout(10_000)
                fun line() = buildString {
                    while (true) { val b = open.input.read(); if (b < 0 || b == '\n'.code) break; append(b.toChar()) }
                }
                assertTrue("an SSH server answers through Access", line().startsWith("SSH-2.0-"))
                Thread.sleep(110_000)
                open.output.write("SSH-2.0-OmniTermE2e\r\n".toByteArray())
                open.output.flush()
                assertTrue("the connection idle for 110 s still answers", open.input.read(ByteArray(64)) > 0)
            }
            val wrong = addHost("wrong.access.test")
            command(wrong, false) // the direct host answers 2201, but an unknown Access name fails closed
            rule.onNodeWithTag("vpn.edit.${tunnel.id}").performScrollTo().performClick()
            rule.waitUntil(10_000) { shown("vpn.access.hostname") }
            rule.onNodeWithTag("vpn.access.id").assert(SemanticsMatcher.expectValue(androidx.compose.ui.semantics.SemanticsProperties.EditableText, androidx.compose.ui.text.AnnotatedString("")))
            rule.onNodeWithTag("vpn.access.secret").assert(SemanticsMatcher.expectValue(androidx.compose.ui.semantics.SemanticsProperties.EditableText, androidx.compose.ui.text.AnnotatedString("")))
            testEditor("reject.access.test", "rejected the service token")
            testEditor("login.access.test", "browser sign-in")
            testEditor("ordinary.access.test", "not as an SSH service")
            // A second application on the same token: one test names the one Cloudflare refuses.
            rule.onNodeWithTag("vpn.access.hostname.add").performScrollTo().performClick()
            rule.onNodeWithTag("vpn.access.hostname.1").performScrollTo().performTextReplacement("reject.access.test")
            testEditor(access, "Connected to $access through Cloudflare Access.\nCloudflare rejected the service token for reject.access.test.")
            val wifi = rule.currentWifiName()
            rule.onNodeWithTag("vpn.wifi.current").performScrollTo().performClick()
            rule.waitUntil(10_000) { shown("vpn.wifi.item.$wifi") }
            rule.onNodeWithTag("vpn.save").performClick()
            rule.waitUntil(15_000) { vm.tunnels.value.single { it.id == tunnel.id }.directWifi == wifi }
            command(wrong, true)
            // The new hostname moves no host: not the one that picked the first, nor the one that names none.
            assertEquals(listOf(access, ""), vm.servers.value.filter { it.id in hosts.take(2) }.sortedBy { it.id }.map { it.tunnelHost })
            assertEquals(listOf(access, "reject.access.test"), vm.accessHostnames.value?.get(tunnel.id))
            // Direct on that Wi-Fi: no badge.
            rule.assertNoTunnelBadge(vm, wrong, label, shot = "access-home-wifi-no-badge")
            action { callback -> vm.saveTunnel(tunnel.id, label, null, emptyList(), TunnelKinds.CLOUDFLARE_ACCESS, callback) }
            rule.waitUntil(15_000) { vm.tunnels.value.single { it.id == tunnel.id }.directWifi.isEmpty() }
            command(wrong, false)
        } finally {
            runCatching { rule.blockE2eScreenshots(vm, screenshotsBlocked) }
            rule.runOnUiThread { hosts.forEach { id -> vm.servers.value.find { it.id == id }?.let { vm.deleteServer(it) } } }
            rule.waitUntil(15_000) { vm.servers.value.none { it.id in hosts } }
            tunnelId?.let { id -> action { vm.deleteTunnel(id, it) } }
            TunnelManager.stopAll()
        }
    }
}
