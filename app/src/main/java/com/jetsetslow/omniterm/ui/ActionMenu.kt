package com.jetsetslow.omniterm.ui

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.collapse
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.expand
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.jetsetslow.omniterm.R
import com.jetsetslow.omniterm.ui.theme.OmniTheme

/**
 * One action in a card's or row's menu. [destructive] prints it in the error colour. [selected] marks an
 * entry that is one of several choices: the one in use has a tick and says so to a screen reader.
 */
internal data class MenuAction(
    val label: String,
    val testTag: String? = null,
    val enabled: Boolean = true,
    val destructive: Boolean = false,
    val selected: Boolean? = null,
    val onClick: () -> Unit,
)

/** Actions that belong together in a menu, under [titleRes] when the menu has more than one kind. */
internal data class MenuGroup(@param:StringRes val titleRes: Int?, val actions: List<MenuAction>)

/** The ⋮ menu holding a card's secondary actions, so the row keeps its name and primary action only. */
@Composable
internal fun ActionMenuButton(actions: List<MenuAction>, testTag: String, description: String = stringResource(R.string.actions)) {
    GroupedActionMenuButton(listOf(MenuGroup(null, actions)), testTag, description)
}

/** [ActionMenuButton] for actions of more than one kind. */
@Composable
internal fun GroupedActionMenuButton(groups: List<MenuGroup>, testTag: String, description: String = stringResource(R.string.actions)) {
    var open by remember { mutableStateOf(false) }
    Box {
        MoreIconButton(testTag, description) { open = true }
        ActionMenu(open, groups) { open = false }
    }
}

/** The ⋮ that opens an [ActionMenu]. [description] names what it acts on when rows repeat. */
@Composable
internal fun MoreIconButton(testTag: String, description: String = stringResource(R.string.actions), onClick: () -> Unit) {
    IconButton(onClick = onClick, modifier = Modifier.testTag(testTag)) {
        Icon(Icons.Filled.MoreVert, contentDescription = description)
    }
}

/** [groups] as one menu, each under its heading; [details] is shown above them. Empty groups are left out. */
@Composable
internal fun ActionMenu(
    expanded: Boolean,
    groups: List<MenuGroup>,
    details: (@Composable () -> Unit)? = null,
    onDismiss: () -> Unit,
) {
    OverflowDropdownMenu(expanded = expanded, onDismissRequest = onDismiss) {
        if (details != null) {
            Column(Modifier.widthIn(max = 280.dp).padding(horizontal = 12.dp, vertical = 8.dp)) { details() }
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
        }
        ActionMenuItems(groups, onDismiss)
    }
}

/** The entries of an [ActionMenu]; also used by itself where the list is a sheet and not a menu. */
@Composable
internal fun ActionMenuItems(groups: List<MenuGroup>, onDismiss: () -> Unit) {
    groups.filter { it.actions.isNotEmpty() }.forEach { group ->
        if (group.titleRes != null) {
            Text(
                stringResource(group.titleRes),
                fontSize = 12.sp,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(start = 12.dp, end = 12.dp, top = 10.dp).semantics { heading() },
            )
        }
        group.actions.forEach { action ->
            DropdownMenuItem(
                text = { Text(action.label, color = if (action.destructive && action.enabled) OmniTheme.status.error else androidx.compose.ui.graphics.Color.Unspecified) },
                onClick = {
                    onDismiss()
                    action.onClick()
                },
                enabled = action.enabled,
                trailingIcon = if (action.selected == true) {
                    { Icon(Icons.Filled.Check, contentDescription = null) }
                } else {
                    null
                },
                modifier = (action.testTag?.let { Modifier.testTag(it) } ?: Modifier)
                    .then(action.selected?.let { chosen -> Modifier.semantics { selected = chosen } } ?: Modifier),
            )
        }
    }
}

/** Tells a screen reader that a row opens and closes what is under it, and which it is now. */
internal fun Modifier.opensAndCloses(open: Boolean, onToggle: () -> Unit): Modifier = semantics {
    if (open) collapse { onToggle(); true } else expand { onToggle(); true }
}

/**
 * One setting with a few choices: its name (and what it does), and the choice in use on a button that
 * lists the others. The button takes at most half the row, so a long choice cannot squeeze the name out.
 * Where that would split a word (a narrow screen, large text), the button goes under the name instead.
 */
@Composable
internal fun ChoiceRow(
    label: String,
    current: String,
    groups: List<MenuGroup>,
    testTag: String,
    modifier: Modifier = Modifier,
    detail: String? = null,
) {
    Layout(
        modifier = modifier.fillMaxWidth(),
        content = {
            Column(Modifier.padding(end = 12.dp)) {
                Text(label)
                if (detail != null) {
                    Text(detail, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            var open by remember { mutableStateOf(false) }
            Box {
                TextButton(
                    onClick = { open = true },
                    modifier = Modifier.heightIn(min = 48.dp).testTag(testTag).semantics { contentDescription = "$label: $current" },
                ) {
                    Text(current, modifier = Modifier.weight(1f, fill = false))
                    Icon(Icons.Filled.ArrowDropDown, contentDescription = null)
                }
                ActionMenu(open, groups) { open = false }
            }
        },
    ) { (name, choice), constraints ->
        val width = constraints.maxWidth
        // The narrowest a text can get without splitting a word is its minimum intrinsic width.
        val choiceWidth = minOf(choice.maxIntrinsicWidth(Constraints.Infinity), width / 2)
        val sideBySide = choice.minIntrinsicWidth(Constraints.Infinity) <= choiceWidth &&
            name.minIntrinsicWidth(Constraints.Infinity) <= width - choiceWidth
        val button = choice.measure(Constraints(maxWidth = if (sideBySide) choiceWidth else width))
        val text = name.measure(Constraints(maxWidth = if (sideBySide) width - button.width else width))
        if (sideBySide) {
            val height = maxOf(text.height, button.height)
            layout(width, height) {
                text.placeRelative(0, (height - text.height) / 2)
                button.placeRelative(width - button.width, (height - button.height) / 2)
            }
        } else {
            layout(width, text.height + button.height) {
                text.placeRelative(0, 0)
                button.placeRelative(width - button.width, text.height)
            }
        }
    }
}
