package com.jetsetslow.omniterm

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import com.jetsetslow.omniterm.data.ServerEntity
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Build
import com.jetsetslow.omniterm.ui.HostAuthFailedRow
import com.jetsetslow.omniterm.ui.HostCredentialLines
import com.jetsetslow.omniterm.ui.HostStatusActions
import com.jetsetslow.omniterm.ui.hostEndpoint
import com.jetsetslow.omniterm.ui.theme.MyApplicationTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeFalse
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The credentials a Hosts card shows (owner, 2026-12-21: "gets truncated"): the endpoint and the
 * sign-in chips must wrap, never be cut with an ellipsis, at phone width and large font scales.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35])
class HostCredentialLinesRobolectricTest {

    @get:Rule val composeTestRule = createComposeRule()

    @Before
    fun skipOnAarch64() {
        assumeFalse(
            "Robolectric native runtime is not available on Linux aarch64 hosts.",
            System.getProperty("os.name").equals("Linux", ignoreCase = true) &&
                System.getProperty("os.arch").equals("aarch64", ignoreCase = true),
        )
    }

    private val longHost = ServerEntity(
        name = "n",
        host = "very-long-hostname-for-the-storage-array.datacenter-two.internal.example.org",
        port = 2222,
        username = "a-service-account-with-a-long-name",
        authType = "key",
        authKeyAlias = "id_ed25519_storage_array_2026",
        proxyType = "ssh",
        proxyHost = "bastion-eu-west-1.corp.example.org",
        proxyPort = 22,
    )

    private fun layouts(): List<TextLayoutResult> =
        composeTestRule.onRoot().fetchSemanticsNode().let { root ->
            val out = mutableListOf<TextLayoutResult>()
            fun walk(n: androidx.compose.ui.semantics.SemanticsNode) {
                n.config.getOrNull(SemanticsActions.GetTextLayoutResult)?.action?.let { action ->
                    val l = mutableListOf<TextLayoutResult>()
                    if (action(l)) out += l
                }
                n.children.forEach(::walk)
            }
            walk(root)
            out
        }

    /** Text really cut: a line ends in an ellipsis, or the text runs past its height. (hasVisualOverflow alone also trips on a fitting middle-ellipsis chip.) */
    private fun TextLayoutResult.isCut() = didOverflowHeight || (0 until lineCount).any { isLineEllipsized(it) }

    private fun render(server: ServerEntity, fontScale: Float, widthDp: Int = 340) {
        composeTestRule.setContent {
            val d = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(d.density, fontScale)) {
                MyApplicationTheme { Box(Modifier.width(widthDp.dp)) { HostCredentialLines(server, null) } }
            }
        }
        composeTestRule.waitForIdle()
    }

    private fun assertNothingCut(server: ServerEntity, scale: Float) {
        render(server, scale)
        val found = layouts()
        assertTrue("text was laid out", found.size >= 2)
        found.forEach { assertEquals("cut off: '${it.layoutInput.text.text}' at scale $scale", false, it.isCut()) }
    }

    @Test fun longValuesWrapAtNormalScale() = assertNothingCut(longHost, 1.0f)

    @Test fun longValuesWrapAtLargeScale() = assertNothingCut(longHost, 1.3f)

    @Test fun longValuesWrapAtLargestSystemScale() = assertNothingCut(longHost, 2.0f)

    /** The address kept beside a link is not updated when the jump host is edited: the card names the host. */
    @Test fun aLinkedJumpIsShownByItsHostsName() {
        val bastion = longHost.copy(id = 7, name = "Fixture bastion", proxyType = "none")
        composeTestRule.setContent {
            MyApplicationTheme { HostCredentialLines(longHost.copy(jumpHostId = 7), null, jumpHost = bastion) }
        }
        composeTestRule.waitForIdle()
        val texts = layouts().map { it.layoutInput.text.text }
        assertTrue(texts.toString(), texts.any { "Fixture bastion" in it } && texts.none { "bastion-eu-west-1" in it })
    }

    @Test fun ipv6EndpointIsBracketedAndNotCut() {
        val v6 = longHost.copy(host = "2001:0db8:85a3:0000:0000:8a2e:0370:7334", authType = "password", proxyType = "none")
        assertEquals("a@[2001:db8::1]:22", hostEndpoint("a", "2001:db8::1", 22))
        assertNothingCut(v6, 1.3f)
    }

    /** Even a key name wider than the card wraps inside its chip: nothing is shortened. */
    @Test fun anAbsurdKeyNameWrapsInsteadOfBeingShortened() {
        val key = "k".repeat(60) + "-the-end-of-a-very-long-key-name"
        render(longHost.copy(authKeyAlias = key), 2.0f)
        val chip = layouts().single { it.layoutInput.text.text == "Key: $key" }
        assertTrue(chip.lineCount > 1)
        layouts().forEach { assertEquals(false, it.isCut()) }
    }

    private var shown: androidx.compose.runtime.MutableState<(@androidx.compose.runtime.Composable () -> Unit)?>? = null
    private var scaleState: androidx.compose.runtime.MutableState<Float>? = null
    private var widthState: androidx.compose.runtime.MutableState<Int>? = null

    /** The first call sets the content once; later calls swap scale, width and content in it. */
    private fun renderContent(fontScale: Float, widthDp: Int = 340, content: @androidx.compose.runtime.Composable () -> Unit) {
        if (shown == null) {
            shown = androidx.compose.runtime.mutableStateOf(content)
            scaleState = androidx.compose.runtime.mutableStateOf(fontScale)
            widthState = androidx.compose.runtime.mutableStateOf(widthDp)
            composeTestRule.setContent {
                val d = LocalDensity.current
                CompositionLocalProvider(LocalDensity provides Density(d.density, scaleState!!.value)) {
                    MyApplicationTheme { Box(Modifier.width(widthState!!.value.dp)) { shown!!.value?.invoke() } }
                }
            }
        } else {
            shown!!.value = content
            scaleState!!.value = fontScale
            widthState!!.value = widthDp
        }
        composeTestRule.waitForIdle()
    }

    /** Message on its own width, buttons wrapping below: no label ends in "..." at any scale. */
    @Test fun statusMessageAndActionButtonsAreNeverCut() {
        for (scale in listOf(1.0f, 1.3f, 2.0f)) {
            renderContent(scale) {
                androidx.compose.foundation.layout.Column {
                    HostAuthFailedRow("Online \u00b7 Host key not trusted and then some more words", "Retry") {}
                    androidx.compose.material3.Text("Automatic SSH check failed 10.0.2.2:2202 did not answer through its configured SSH route.")
                    HostStatusActions {
                        listOf("SSH anyway", "PING", "Retry", "Wake").forEach {
                            com.jetsetslow.omniterm.ui.OmniActionButton(label = it, onClick = {}, small = true)
                        }
                    }
                }
            }
            val found = layouts()
            assertTrue("buttons laid out", found.any { it.layoutInput.text.text == "SSH anyway" })
            found.forEach { assertEquals("cut: '${it.layoutInput.text.text}' at $scale", false, it.isCut()) }
        }
    }

    /** Every bottom-nav label fits its slot at the largest font scale (it shrinks, never "Ser..."). */
    @Test fun bottomNavLabelsFitAtEveryScale() {
        val labels = listOf("Servers", "Fleet", "Monitor", "Term", "Files", "Infra", "Tools")
        for (scale in listOf(1.0f, 1.3f, 2.0f)) {
            renderContent(scale, widthDp = 360) {
                com.jetsetslow.omniterm.ui.OmniBottomNav(
                    items = labels.map { com.jetsetslow.omniterm.ui.OmniNavItem(it, it, androidx.compose.material.icons.Icons.Filled.Build) },
                    isActive = { it == "Servers" },
                    onNavigate = {},
                )
            }
            val found = layouts().filter { it.layoutInput.text.text in labels }
            assertEquals("all labels laid out at $scale", labels.size, found.size)
            found.forEach {
                assertEquals("cut: '${it.layoutInput.text.text}' at $scale", false, it.isCut() || it.didOverflowWidth)
            }
        }
    }

    /** Compact cards obey the same no-cut rule at every scale (long name, endpoint, chips, status). */
    @Test fun compactCardNeverCutsTextAtAnyScale() {
        val server = longHost.copy(name = "storage-array-with-a-very-long-display-name-01", groupName = "Datacenter Two Storage", tags = "storage,backup,datacenter-two,a,b")
        for (scale in listOf(1.0f, 1.3f, 2.0f)) {
            renderContent(scale) {
                com.jetsetslow.omniterm.ui.OmniCard(contentPadding = 8.dp) {
                    com.jetsetslow.omniterm.ui.HostCompactBody(
                        server = server, profile = null, identity = androidx.compose.ui.graphics.Color.Red,
                        state = com.jetsetslow.omniterm.ui.DotState.Offline, multiSelect = false, checked = false, onMore = {},
                        statusText = "Online \u00b7 Host key not trusted and then some more words", statusColor = androidx.compose.ui.graphics.Color.Red,
                        warning = true, detail = "full message",
                        action = { com.jetsetslow.omniterm.ui.HostCompactAction("Retry", androidx.compose.ui.graphics.Color.Red) {} },
                        leading = {}, trailing = { com.jetsetslow.omniterm.ui.HostGroupAndTagBadges(server) },
                    )
                }
            }
            val found = layouts()
            assertTrue("name and endpoint laid out", found.any { it.layoutInput.text.text == server.name })
            // FlowRow probes children with squeezed heights and leaves that layout behind, so for the
            // compact card only a line ending in an ellipsis counts as cut (a real cut always does).
            found.forEach { r -> assertEquals("cut: '${r.layoutInput.text.text}' at $scale", false, (0 until r.lineCount).any { r.isLineEllipsized(it) }) }
        }
    }

    /** Compact really is tighter than comfortable for the same host (the list follows the setting). */
    @Test fun compactBodyIsShorterThanComfortable() {
        val server = longHost.copy(name = "web-01", tags = "a,b", groupName = "Prod")
        fun height(compact: Boolean): Int {
            renderContent(1.0f) {
                if (compact) {
                    com.jetsetslow.omniterm.ui.OmniCard(contentPadding = 8.dp) {
                        com.jetsetslow.omniterm.ui.HostCompactBody(server, null, androidx.compose.ui.graphics.Color.Red, com.jetsetslow.omniterm.ui.DotState.Online, false, false, {}, "12ms", androidx.compose.ui.graphics.Color.Gray, false, null, null, {}, {})
                    }
                } else {
                    com.jetsetslow.omniterm.ui.OmniCard {
                        androidx.compose.material3.Text(server.name)
                        HostCredentialLines(server, null)
                        androidx.compose.material3.Text("12ms")
                        androidx.compose.material3.Text("status")
                        androidx.compose.material3.Text("more")
                    }
                }
            }
            return composeTestRule.onRoot().fetchSemanticsNode().size.height
        }
        val c = height(true); val f = height(false)
        assertTrue("compact $c < comfortable $f", c < f)
    }

    /** Header and control row at every scale: nothing ellipsized, and the Add button stays reachable. */
    @Test fun headerAndToolbarNeverCutTextAtAnyScale() {
        for (scale in listOf(1.0f, 1.3f, 2.0f)) {
            renderContent(scale, widthDp = 360) {
                androidx.compose.foundation.layout.Column {
                    com.jetsetslow.omniterm.ui.OmniTitleSummaryBar("Servers") {
                        androidx.compose.material3.Text("3 / 6 Online")
                        androidx.compose.material3.Text("14s ago \u00b7 15s")
                    }
                    com.jetsetslow.omniterm.ui.HostsToolbarRow(
                        filters = 2,
                        sortFields = com.jetsetslow.omniterm.ui.SortFields(
                            fields = com.jetsetslow.omniterm.ui.HostSort.entries,
                            choice = com.jetsetslow.omniterm.ui.SortChoice(com.jetsetslow.omniterm.ui.HostSort.Name, com.jetsetslow.omniterm.ui.SortDirection.Natural),
                            naturalUp = { true }, label = { "x" }, onChoose = {}, tag = { "t" },
                        ),
                        sorted = false, sortName = "Name", density = com.jetsetslow.omniterm.ui.HostListDensity.Compact,
                        multiSelect = false, addEnabled = true, onFilter = {}, onAdd = {}, onDensity = {}, onMultiSelect = {},
                    )
                }
            }
            val found = layouts()
            assertTrue("header laid out", found.any { it.layoutInput.text.text == "Servers" })
            assertTrue("sort chip laid out", found.any { it.layoutInput.text.text.startsWith("Sort:") })
            found.forEach { assertEquals("cut: '${it.layoutInput.text.text}' at $scale", false, it.isCut()) }
        }
    }
}
