package com.jetsetslow.omniterm.ui

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.TextUnit
import com.jetsetslow.omniterm.ui.theme.OmniTheme

/**
 * Which way a sorted list runs: the way its sort reads first ([Natural]: Name A to Z, Status online
 * first, CPU highest first and so on, each order's default), or the other way ([Reversed]).
 */
enum class SortDirection(val settingValue: String) {
    Natural("natural"),
    Reversed("reversed");

    companion object {
        fun fromSetting(value: String?): SortDirection = entries.firstOrNull { it.settingValue == value } ?: Natural
    }
}

/**
 * [this] ordered by [reading], in [direction]: [Natural] runs lowest first unless [highestFirst].
 * Items without a reading come last either way, so turning the order round never brings the hosts
 * nothing is known about to the top. Stable: ties keep the order the list came in.
 */
internal fun <T> List<T>.sortedByReading(direction: SortDirection, highestFirst: Boolean, reading: (T) -> Double?): List<T> {
    val descending = highestFirst != (direction == SortDirection.Reversed)
    val read = filter { reading(it)?.takeIf { value -> !value.isNaN() } != null }
    val unread = filter { reading(it)?.takeIf { value -> !value.isNaN() } == null }
    val ordered = if (descending) read.sortedByDescending { reading(it)!! } else read.sortedBy { reading(it)!! }
    return ordered + unread
}

/**
 * A sort menu's entries: one per [choices], each named by [label] (which says the direction, as
 * "CPU use (lowest first)"), the [selected] one ticked. Hosts' and Files' sort menus are built from
 * it, so every list offers its orders both ways in the same place.
 */
@Composable
internal fun <T> SortMenuItems(
    choices: List<T>,
    selected: T,
    label: @Composable (T) -> String,
    onPick: (T) -> Unit,
    fontSize: TextUnit = TextUnit.Unspecified,
    tag: ((T) -> String)? = null,
) {
    for (choice in choices) {
        DropdownMenuItem(
            text = { Text(label(choice), fontSize = fontSize) },
            leadingIcon = {
                if (choice == selected) Icon(Icons.Filled.Check, contentDescription = null, tint = OmniTheme.status.info)
            },
            onClick = { onPick(choice) },
            modifier = tag?.let { Modifier.testTag(it(choice)) } ?: Modifier,
        )
    }
}
