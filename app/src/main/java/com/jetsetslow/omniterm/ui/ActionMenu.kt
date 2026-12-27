package com.jetsetslow.omniterm.ui

import androidx.compose.material.icons.filled.Delete
import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DividerDefaults
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.PlainTooltip
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TooltipAnchorPosition
import androidx.compose.material3.TooltipBox
import androidx.compose.material3.TooltipDefaults
import androidx.compose.material3.VerticalDivider
import androidx.compose.material3.rememberTooltipState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.collapse
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.expand
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.jetsetslow.omniterm.R
import com.jetsetslow.omniterm.ui.theme.OmniTheme

/**
 * One action in a card's or row's menu. [destructive] prints it in the error colour. [selected] marks an
 * entry that is one of several choices: the one in use has a tick and says so to a screen reader. An
 * [icon] lets a [ShortcutRow] show the action as a button; [active] tints it while what it turns on is on.
 * [color] is the action's colour as a word button in an [ActionButtonRow]. [description] is what a screen
 * reader says where the label alone is too short.
 */
internal data class MenuAction(
    val label: String,
    val testTag: String? = null,
    val enabled: Boolean = true,
    val destructive: Boolean = false,
    val selected: Boolean? = null,
    val icon: ImageVector? = null,
    val active: Boolean = false,
    val color: Color? = null,
    val description: String? = null,
    val onClick: () -> Unit,
)

/**
 * Actions that belong together in a menu, under [titleRes] when the menu has more than one kind. With an
 * [icon] a [ShortcutRow] shows the group as one button that opens these actions, e.g. the sort fields.
 */
internal data class MenuGroup(
    @param:StringRes val titleRes: Int?,
    val actions: List<MenuAction>,
    val icon: ImageVector? = null,
    val testTag: String? = null,
)

/** The ⋮ menu holding a card's secondary actions, so the row keeps its name and primary action only. */
@Composable
internal fun ActionMenuButton(actions: List<MenuAction>, testTag: String, description: String = stringResource(R.string.actions)) {
    GroupedActionMenuButton(listOf(MenuGroup(null, actions)), testTag, description)
}

/** [ActionMenuButton] for actions of more than one kind. */
@Composable
internal fun GroupedActionMenuButton(
    groups: List<MenuGroup>,
    testTag: String,
    description: String = stringResource(R.string.actions),
    size: Dp = SHORTCUT_SIZE,
) {
    var open by remember { mutableStateOf(false) }
    Box {
        MoreIconButton(testTag, description, size) { open = true }
        ActionMenu(open, groups) { open = false }
    }
}

/** What a [ShortcutRow] shows as buttons, in order, and what is left for its ⋮. */
internal data class ShortcutSplit(val shown: List<Shortcut>, val rest: List<MenuGroup>)

/** One button of a [ShortcutRow]: an action, or a group that opens as its own menu. */
internal sealed interface Shortcut {
    data class Single(val action: MenuAction) : Shortcut
    data class Menu(val group: MenuGroup) : Shortcut
}

/**
 * Fills [slots] button places with [groups] in the order given. Everything is shown when it all fits;
 * otherwise the last place is the ⋮ for the rest. An action without an icon can only be in the ⋮.
 */
internal fun splitShortcuts(groups: List<MenuGroup>, slots: Int): ShortcutSplit {
    val filled = groups.filter { it.actions.isNotEmpty() }
    val wanted = filled.sumOf { group -> if (group.icon != null) 1 else group.actions.count { it.icon != null } }
    val menuOnly = filled.any { group -> group.icon == null && group.actions.any { it.icon == null } }
    var free = if (menuOnly || wanted > slots) (slots - 1).coerceAtLeast(0) else slots
    val shown = mutableListOf<Shortcut>()
    val rest = filled.mapNotNull { group ->
        if (group.icon != null) {
            if (free == 0) return@mapNotNull group
            free--
            shown += Shortcut.Menu(group)
            return@mapNotNull null
        }
        val left = group.actions.filter { action ->
            val fits = action.icon != null && free > 0
            if (fits) {
                free--
                shown += Shortcut.Single(action)
            }
            !fits
        }
        if (left.isEmpty()) null else group.copy(actions = left)
    }
    return ShortcutSplit(shown, rest)
}

/**
 * A toolbar that shows as many of [groups]' actions as icon buttons as the width has room for, most used
 * first, and keeps only what does not fit in the ⋮. Holding a button names it. [last] is always a button,
 * after the others and behind a divider tagged [dividerTag]. Buttons are drawn [buttonSize] wide.
 */
@Composable
internal fun ShortcutRow(
    groups: List<MenuGroup>,
    moreTag: String,
    modifier: Modifier = Modifier,
    description: String = stringResource(R.string.actions),
    buttonSize: Dp = SHORTCUT_SIZE,
    last: MenuAction? = null,
    dividerTag: String = "",
) {
    BoxWithConstraints(modifier.fillMaxWidth()) {
        val room = if (last == null) maxWidth else maxWidth - buttonSize - DIVIDER_PADDING * 2 - DividerDefaults.Thickness
        val split = splitShortcuts(groups, (room / buttonSize).toInt())
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = if (split.rest.isEmpty()) Arrangement.Start else Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            split.shown.forEach { shortcut ->
                when (shortcut) {
                    is Shortcut.Single -> key(shortcut.action.testTag ?: shortcut.action.label) {
                        ShortcutButton(shortcut.action, buttonSize)
                    }
                    is Shortcut.Menu -> key(shortcut.group.titleRes) { ShortcutMenuButton(shortcut.group, buttonSize) }
                }
            }
            if (last != null) {
                VerticalDivider(
                    modifier = Modifier.padding(horizontal = DIVIDER_PADDING).height(20.dp).testTag(dividerTag),
                    color = LocalContentColor.current.copy(alpha = 0.3f),
                )
                ShortcutButton(last, buttonSize)
            }
            if (split.rest.isNotEmpty()) GroupedActionMenuButton(split.rest, moreTag, description, buttonSize)
        }
    }
}

/** How many of the buttons, [widths] wide with [gap] between them, fit in [room] beside a [more] button for the rest. */
internal fun fittingButtons(widths: List<Int>, gap: Int, more: Int, room: Int): Int {
    if (widths.sum() + gap * (widths.size - 1).coerceAtLeast(0) <= room) return widths.size
    var used = more
    // At least one is always shown: a card with only a ⋮ says nothing about what it can do.
    return widths.takeWhile { width -> used += width + gap; used <= room }.size.coerceAtLeast(1)
}

/**
 * A card's actions as word buttons on one line, most used first: as many as fit, and a ⋮ only for the
 * rest. The counterpart of [ShortcutRow] for cards, where a word says more than an icon.
 */
@Composable
internal fun ActionButtonRow(
    groups: List<MenuGroup>,
    moreTag: String,
    modifier: Modifier = Modifier,
    description: String = stringResource(R.string.actions),
    alignment: Alignment.Horizontal = Alignment.Start,
) {
    val actions = groups.flatMap { it.actions }
    val measurer = rememberTextMeasurer()
    val style = omniActionTextStyle(small = true)
    BoxWithConstraints(modifier.fillMaxWidth()) {
        val shown = with(LocalDensity.current) {
            val widths = actions.map { action ->
                val label = measurer.measure(action.label, style, maxLines = 1).size.width.toDp() + OMNI_SMALL_BUTTON_PADDING * 2
                // One pixel for rounding: a button short of it would cut its word.
                maxOf(label, ButtonDefaults.MinWidth).roundToPx() + 1
            }
            fittingButtons(widths, BUTTON_GAP.roundToPx(), SHORTCUT_SIZE.roundToPx(), constraints.maxWidth)
        }
        val inMenu = actions.drop(shown)
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(BUTTON_GAP, alignment),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            actions.take(shown).forEach { action ->
                key(action.testTag ?: action.label) {
                    OmniActionButton(
                        label = action.label,
                        onClick = action.onClick,
                        containerColor = action.color ?: if (action.destructive) OmniTheme.status.error else OmniTheme.status.info,
                        small = true,
                        enabled = action.enabled,
                        // Alone beside the ⋮ it may be wider than the room left, with very large text.
                        modifier = (if (shown == 1) Modifier.weight(1f, fill = false) else Modifier)
                            .then(action.testTag?.let { Modifier.testTag(it) } ?: Modifier),
                    )
                }
            }
            if (inMenu.isNotEmpty()) {
                val rest = groups.map { group -> group.copy(actions = group.actions.filter { left -> inMenu.any { it === left } }) }
                GroupedActionMenuButton(rest, moreTag, description)
            }
        }
    }
}

private val BUTTON_GAP = 6.dp

/**
 * [title] with a [ShortcutRow] beside it where [titleWidth] and every shortcut fit in one line, and
 * under it on a narrower screen, so neither takes room from the other.
 */
@Composable
internal fun TitledShortcuts(groups: List<MenuGroup>, moreTag: String, titleWidth: Dp, title: @Composable RowScope.() -> Unit) {
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val shortcuts = SHORTCUT_SIZE * splitShortcuts(groups, Int.MAX_VALUE).shown.size
        // The title grows with the text size, the buttons do not.
        if (maxWidth >= titleWidth * LocalDensity.current.fontScale + shortcuts) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Row(Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically, content = title)
                ShortcutRow(groups, moreTag, Modifier.width(shortcuts))
            }
        } else {
            Column {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, content = title)
                ShortcutRow(groups, moreTag)
            }
        }
    }
}

private val SHORTCUT_SIZE = 48.dp
private val DIVIDER_PADDING = 6.dp

@Composable
private fun ShortcutMenuButton(group: MenuGroup, size: Dp) {
    var open by remember { mutableStateOf(false) }
    Box {
        ShortcutButton(MenuAction(group.titleRes?.let { stringResource(it) }.orEmpty(), group.testTag, icon = group.icon) { open = true }, size)
        ActionMenu(open, listOf(group)) { open = false }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ShortcutButton(action: MenuAction, size: Dp) {
    TooltipBox(
        positionProvider = TooltipDefaults.rememberTooltipPositionProvider(TooltipAnchorPosition.Above),
        tooltip = { PlainTooltip { Text(action.label) } },
        state = rememberTooltipState(),
    ) {
        IconButton(
            onClick = action.onClick,
            enabled = action.enabled,
            modifier = Modifier.size(size).then(action.testTag?.let { Modifier.testTag(it) } ?: Modifier),
        ) {
            Icon(
                action.icon ?: Icons.Filled.MoreVert,
                contentDescription = action.description ?: action.label,
                tint = when {
                    !action.enabled -> LocalContentColor.current
                    action.destructive -> OmniTheme.status.error
                    action.active -> OmniTheme.status.info
                    else -> LocalContentColor.current
                },
            )
        }
    }
}

/** The red bin at the end of a row. [description] names what it deletes; the caller asks first. */
@Composable
internal fun DeleteIconButton(description: String, testTag: String, modifier: Modifier = Modifier, onClick: () -> Unit) {
    IconButton(onClick = onClick, modifier = modifier.size(SHORTCUT_SIZE).testTag(testTag)) {
        Icon(Icons.Filled.Delete, contentDescription = description, tint = OmniTheme.status.error, modifier = Modifier.size(18.dp))
    }
}

/** The ⋮ that opens an [ActionMenu]. [description] names what it acts on when rows repeat. */
@Composable
internal fun MoreIconButton(
    testTag: String,
    description: String = stringResource(R.string.actions),
    size: Dp = SHORTCUT_SIZE,
    onClick: () -> Unit,
) {
    IconButton(onClick = onClick, modifier = Modifier.size(size).testTag(testTag)) {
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
                text = { Text(action.label, color = if (action.destructive && action.enabled) OmniTheme.status.error else Color.Unspecified) },
                onClick = {
                    onDismiss()
                    action.onClick()
                },
                enabled = action.enabled,
                leadingIcon = action.icon?.let { icon -> { Icon(icon, contentDescription = null) } },
                trailingIcon = if (action.selected == true) {
                    { Icon(Icons.Filled.Check, contentDescription = null) }
                } else {
                    null
                },
                modifier = (action.testTag?.let { Modifier.testTag(it) } ?: Modifier)
                    .then(action.selected?.let { chosen -> Modifier.semantics { selected = chosen } } ?: Modifier)
                    .then(action.description?.let { said -> Modifier.semantics { contentDescription = said } } ?: Modifier),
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
