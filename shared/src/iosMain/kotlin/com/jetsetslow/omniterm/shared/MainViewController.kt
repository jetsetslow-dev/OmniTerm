package com.jetsetslow.omniterm.shared

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.ComposeUIViewController
import com.jetsetslow.omniterm.ui.theme.OmniMaterialTheme
import com.jetsetslow.omniterm.ui.theme.OmniFonts
import com.jetsetslow.omniterm.ui.theme.omniThemeKind
import platform.UIKit.UIViewController

/**
 * The iOS app's root view controller, a Compose screen. It says the app is in development: the
 * Android screens move here as they become shared code, and nothing pretends to work before then.
 */
@Suppress("FunctionName") // Swift calls it as MainViewControllerKt.MainViewController().
fun MainViewController(): UIViewController = ComposeUIViewController {
    OmniMaterialTheme(omniThemeKind(isSystemInDarkTheme(), highContrast = false, amoled = false), OmniFonts.type) {
        InDevelopmentScreen()
    }
}

@Composable
internal fun InDevelopmentScreen() {
    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        Column(Modifier.safeDrawingPadding().padding(24.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text("OmniTerm", style = MaterialTheme.typography.headlineMedium)
            Text(
                "The iOS app is in development. Hosts, terminals and monitoring arrive here as they become shared with the Android app.",
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                style = MaterialTheme.typography.bodyLarge,
            )
        }
    }
}
