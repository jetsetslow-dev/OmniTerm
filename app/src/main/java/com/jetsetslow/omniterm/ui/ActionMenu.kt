package com.jetsetslow.omniterm.ui

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.jetsetslow.omniterm.R
import com.jetsetslow.omniterm.ui.theme.OmniTheme

/** One action in a card's or row's menu. [destructive] prints it in the error colour. */
internal data class MenuAction(
    val label: String,
    val testTag: String? = null,
    val enabled: Boolean = true,
    val destructive: Boolean = false,
    val onClick: () -> Unit,
)

/** Actions that belong together in a menu, under [titleRes] when the menu has more than one kind. */
internal data class MenuGroup(@param:StringRes val titleRes: Int?, val actions: List<MenuAction>)

/** The ⋮ menu holding a card's secondary actions, so the row keeps its name and primary action only. */
@Composable
internal fun ActionMenuButton(actions: List<MenuAction>, testTag: String) {
    var open by remember { mutableStateOf(false) }
    Box {
        MoreIconButton(testTag) { open = true }
        ActionMenu(open, listOf(MenuGroup(null, actions))) { open = false }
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
                    modifier = action.testTag?.let { Modifier.testTag(it) } ?: Modifier,
                )
            }
        }
    }
}
