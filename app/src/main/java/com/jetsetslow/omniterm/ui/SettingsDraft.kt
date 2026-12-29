package com.jetsetslow.omniterm.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.jetsetslow.omniterm.R
import com.jetsetslow.omniterm.ui.theme.OmniFonts
import com.jetsetslow.omniterm.ui.theme.OmniTheme

// What a screen of settings needs to change nothing until Save: the bar and the question on leaving.
// The screen holds its drafts and tells the ViewModel through settingsDirty when they differ.

/** The screens whose settings are drafts until Save: leaving one with unsaved changes asks first. */
internal val SCREENS_THAT_SAVE = setOf(Screen.Settings, Screen.Mcp)

/** Cancel and Save under a screen of settings: always there, and off while there is nothing to save. */
@Composable
internal fun SaveCancelBar(dirty: Boolean, canSave: Boolean, onCancel: () -> Unit, onSave: () -> Unit) {
    HorizontalDivider()
    Row(
        modifier = Modifier.fillMaxWidth().padding(12.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        OutlinedButton(
            onClick = onCancel,
            enabled = dirty,
            modifier = Modifier.weight(1f).testTag("settings.cancel"),
        ) { BarLabel(stringResource(R.string.cancel)) }
        Button(
            onClick = onSave,
            enabled = dirty && canSave,
            modifier = Modifier.weight(1f).testTag("settings.save"),
        ) { BarLabel(stringResource(R.string.save_changes_2)) }
    }
}

/** Shrinks to fit: a half row at large text broke the word. */
@Composable
private fun BarLabel(text: String) = FitNavLabel(
    text,
    color = LocalContentColor.current,
    fontFamily = OmniFonts.ui,
    fontWeight = FontWeight.Medium,
    maxSize = 14.sp,
)

/** The question the navigation guard raises when a screen is left with unsaved setting changes. */
@Composable
internal fun UnsavedChangesDialog(viewModel: AppViewModel, onDiscard: () -> Unit) {
    if (!viewModel.showSettingsDiscardDialog) return
    AlertDialog(
        onDismissRequest = { viewModel.cancelSettingsDiscard() },
        title = { Text(stringResource(R.string.discard_changes)) },
        text = { Text(stringResource(R.string.you_have_unsaved_settings_changes_leave), Modifier.verticalScrollWithIndicators(rememberScrollState())) },
        confirmButton = {
            TextButton(onClick = { onDiscard(); viewModel.discardSettingsAndLeave() }) {
                Text(stringResource(R.string.discard), color = OmniTheme.status.error)
            }
        },
        dismissButton = {
            TextButton(onClick = { viewModel.cancelSettingsDiscard() }) { Text(stringResource(R.string.keep_editing)) }
        },
    )
}
