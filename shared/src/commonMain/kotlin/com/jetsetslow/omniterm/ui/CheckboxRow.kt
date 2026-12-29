package com.jetsetslow.omniterm.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.Checkbox
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.jetsetslow.omniterm.text.TextIds as R
import com.jetsetslow.omniterm.text.stringResource

/**
 * A checkbox and its words as one control: a tap on either toggles it, and a screen reader reads one
 * checkbox named by [label] (#167 made Term's control-mode choice so; every labelled checkbox now
 * is). [detail] is a quieter line under the label; [trailing] sits after the words, such as an
 * [InfoHint], and is not part of the toggle.
 */
@Composable
fun CheckboxRow(
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    label: String,
    modifier: Modifier = Modifier,
    detail: String? = null,
    enabled: Boolean = true,
    tag: String? = null,
    fontSize: TextUnit = TextUnit.Unspecified,
    labelColor: androidx.compose.ui.graphics.Color = androidx.compose.ui.graphics.Color.Unspecified,
    trailing: @Composable RowScope.() -> Unit = {},
) {
    Row(verticalAlignment = Alignment.CenterVertically, modifier = modifier) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .weight(1f, fill = false)
                .then(if (tag != null) Modifier.testTag(tag) else Modifier)
                .toggleable(value = checked, enabled = enabled, role = Role.Checkbox, onValueChange = onCheckedChange)
                .padding(end = 4.dp),
        ) {
            // Decorative only: the row above carries the checkbox semantics and state.
            Checkbox(
                checked = checked,
                onCheckedChange = null,
                enabled = enabled,
                modifier = Modifier.padding(12.dp).clearAndSetSemantics {},
            )
            Column {
                Text(
                    label,
                    fontSize = fontSize,
                    color = if (enabled) labelColor else MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (detail != null) Text(detail, fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        trailing()
    }
}

/**
 * The per-host tmux control-mode choice, shared by the host editor and a session's terminal
 * options: [value] is the host's own stored choice, null meaning it follows Settings' [default].
 */
@Composable
fun HostTmuxControlModeRow(
    value: Boolean?,
    default: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
    tag: String? = null,
) {
    CheckboxRow(
        checked = value ?: default,
        onCheckedChange = onCheckedChange,
        label = stringResource(R.string.start_new_sessions_in_control_mode),
        detail = if (value == null) stringResource(R.string.follows_default_settings) else null,
        modifier = modifier,
        tag = tag,
        trailing = {
            InfoHint(
                title = stringResource(R.string.control_mode_info_title),
                text = stringResource(R.string.control_mode_explanation),
            )
        },
    )
}
