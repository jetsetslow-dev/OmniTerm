package com.jetsetslow.omniterm.ui

import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.ime
import androidx.compose.runtime.Composable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.window.DialogProperties

@OptIn(ExperimentalComposeUiApi::class)
internal actual fun textClipEntry(text: String): ClipEntry = ClipEntry.withPlainText(text)

@Composable
actual fun rememberNotice(): (String) -> Unit = ::showNotice

@Composable
@ReadOnlyComposable
actual fun windowSize(): DpSize {
    val size = LocalWindowInfo.current.containerSize
    return with(LocalDensity.current) { DpSize(size.width.toDp(), size.height.toDp()) }
}

@Composable
internal actual fun keyboardIsOpen(): Boolean = WindowInsets.ime.getBottom(LocalDensity.current) > 0

internal actual val ownInsetsDialog = DialogProperties(usePlatformInsets = false)
