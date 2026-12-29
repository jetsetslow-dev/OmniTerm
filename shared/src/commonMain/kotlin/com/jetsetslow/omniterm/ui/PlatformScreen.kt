package com.jetsetslow.omniterm.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.window.DialogProperties

/** [text] as the system's clipboard takes it. */
internal expect fun textClipEntry(text: String): ClipEntry

/** Shows a short message over whatever is open, a dialog included, for a moment: Android's toast. */
@Composable
expect fun rememberNotice(): (String) -> Unit

/** The room the app's window has. */
@Composable
@ReadOnlyComposable
expect fun windowSize(): DpSize

/** Whether the on-screen keyboard is open. */
@Composable
internal expect fun keyboardIsOpen(): Boolean

/** A dialog that makes room for the system bars and the keyboard itself. */
internal expect val ownInsetsDialog: DialogProperties
