package com.jetsetslow.omniterm

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.unit.dp
import com.github.takahirom.roborazzi.RobolectricDeviceQualifiers
import com.github.takahirom.roborazzi.captureRoboImage
import com.jetsetslow.omniterm.ui.theme.MyApplicationTheme
import com.jetsetslow.omniterm.ui.theme.OmniShapes
import com.jetsetslow.omniterm.ui.theme.OmniSpace
import com.jetsetslow.omniterm.ui.theme.OmniTheme
import com.jetsetslow.omniterm.ui.theme.OmniThemeKind
import org.junit.Assume.assumeFalse
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The Console tokens drawn once per app theme: surfaces, the type scale on the bundled fonts, the
 * accent, status colours and a bar on its track. The pictures are compared in Roborazzi's verify
 * mode (PR Check and the local gate), so a token change shows as a changed picture. Record new ones
 * deliberately with `-Proborazzi.test.record=true` and look at each before committing it.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = RobolectricDeviceQualifiers.Pixel8, sdk = [35])
class ThemeTokensScreenshotTest {

    @get:Rule val composeTestRule = createComposeRule()

    private fun capture(kind: OmniThemeKind) {
        assumeFalse("Robolectric native runtime is not available on Linux aarch64 hosts.", isLinuxAarch64())
        composeTestRule.setContent {
            MyApplicationTheme(
                darkTheme = kind.isDark,
                highContrast = kind == OmniThemeKind.HighContrastLight || kind == OmniThemeKind.HighContrastDark,
                amoled = kind == OmniThemeKind.Amoled,
            ) { TokenSheet() }
        }
        composeTestRule.onRoot().captureRoboImage(filePath = "src/test/screenshots/theme-tokens-${kind.name.lowercase()}.png")
    }

    @Test fun light() = capture(OmniThemeKind.Light)
    @Test fun dark() = capture(OmniThemeKind.Dark)
    @Test fun amoled() = capture(OmniThemeKind.Amoled)
    @Test fun highContrastLight() = capture(OmniThemeKind.HighContrastLight)
    @Test fun highContrastDark() = capture(OmniThemeKind.HighContrastDark)

    private fun isLinuxAarch64(): Boolean =
        System.getProperty("os.name").equals("Linux", ignoreCase = true) &&
            System.getProperty("os.arch").equals("aarch64", ignoreCase = true)
}

@Composable
private fun TokenSheet() {
    val scheme = MaterialTheme.colorScheme
    val status = OmniTheme.status
    val type = OmniTheme.type
    Column(
        Modifier.background(scheme.background).padding(OmniSpace.gutter).width(360.dp),
        verticalArrangement = Arrangement.spacedBy(OmniSpace.m),
    ) {
        Text("Servers", style = type.screenTitle, color = scheme.onSurface)
        Row(horizontalArrangement = Arrangement.spacedBy(OmniSpace.s)) {
            listOf(scheme.background, scheme.surfaceContainer, scheme.surfaceContainerHigh, scheme.surfaceContainerHighest)
                .forEach { Box(Modifier.size(40.dp).background(it).border(1.dp, scheme.outlineVariant)) }
        }
        Column(
            Modifier.fillMaxWidth().background(scheme.surfaceContainer).padding(OmniSpace.m),
            verticalArrangement = Arrangement.spacedBy(OmniSpace.xs),
        ) {
            Text("web-01", style = type.rowName, color = scheme.onSurface)
            Text("10.0.0.21 · 12 ms", style = type.data, color = scheme.onSurfaceVariant)
            Text("Updated 3 s ago", style = type.label, color = status.muted)
            Box(Modifier.fillMaxWidth().height(4.dp).background(status.track, OmniShapes.badge)) {
                Box(Modifier.fillMaxWidth(0.4f).height(4.dp).background(status.bar, OmniShapes.badge))
            }
        }
        Text("Section heading", style = type.section, color = scheme.onSurface)
        Text("Body text reads at fourteen on twenty.", style = type.body, color = scheme.onSurface)
        Row(horizontalArrangement = Arrangement.spacedBy(OmniSpace.s)) {
            Chip("Online", status.ok)
            Chip("Warning", status.warn)
            Chip("Offline", status.error)
        }
        Row(horizontalArrangement = Arrangement.spacedBy(OmniSpace.s)) {
            Box(Modifier.background(scheme.primary, OmniShapes.control).padding(horizontal = OmniSpace.l, vertical = OmniSpace.s)) {
                Text("Connect", style = type.label, color = scheme.onPrimary)
            }
            Box(Modifier.background(scheme.primaryContainer, OmniShapes.control).padding(horizontal = OmniSpace.l, vertical = OmniSpace.s)) {
                Text("Selected", style = type.label, color = scheme.onPrimaryContainer)
            }
        }
        Text("42%", style = type.bigValue, color = scheme.onSurface)
    }
}

@Composable
private fun Chip(label: String, color: Color) {
    Row(
        Modifier.border(1.dp, MaterialTheme.colorScheme.outline, OmniShapes.badge).padding(horizontal = OmniSpace.s, vertical = OmniSpace.xs),
        horizontalArrangement = Arrangement.spacedBy(OmniSpace.xs),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(8.dp).background(color, OmniShapes.badge))
        Text(label, style = OmniTheme.type.caption, color = color)
    }
}
