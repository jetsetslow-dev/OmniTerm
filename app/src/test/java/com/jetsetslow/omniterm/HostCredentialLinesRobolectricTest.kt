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
import com.jetsetslow.omniterm.ui.HostCredentialLines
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
}
