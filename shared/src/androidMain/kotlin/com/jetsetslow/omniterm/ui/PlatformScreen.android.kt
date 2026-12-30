package com.jetsetslow.omniterm.ui

import android.content.ClipData
import android.widget.Toast
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.isImeVisible
import androidx.compose.runtime.Composable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties

internal actual fun textClipEntry(text: String): ClipEntry = ClipEntry(ClipData.newPlainText("OmniTerm", text))

@Composable
actual fun rememberNotice(): (String) -> Unit {
    val context = LocalContext.current
    return remember(context) { { text -> Toast.makeText(context, text, Toast.LENGTH_SHORT).show() } }
}

@Composable
@ReadOnlyComposable
actual fun windowSize(): DpSize = LocalConfiguration.current.run { DpSize(screenWidthDp.dp, screenHeightDp.dp) }

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal actual fun keyboardIsOpen(): Boolean = WindowInsets.isImeVisible

internal actual val ownInsetsDialog = DialogProperties(decorFitsSystemWindows = false)
