package com.jetsetslow.omniterm.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Sort
import androidx.compose.material.icons.filled.ArrowDownward
import androidx.compose.material.icons.filled.ArrowUpward
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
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
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import com.jetsetslow.omniterm.R
import com.jetsetslow.omniterm.ui.theme.OmniTheme

/**
 * Which way a sorted list runs: the way its sort reads first ([Natural]: Name A to Z, Status online
 * first, CPU highest first and so on, each order's default), or the other way ([Reversed]).
 */
enum class SortDirection(val settingValue: String) {
    Natural("natural"),
    Reversed("reversed");

    /** The other way round. */
    fun flipped(): SortDirection = if (this == Natural) Reversed else Natural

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

/** A list's sort: the [field] it sorts by and which way ([direction]). */
internal data class SortChoice<F>(val field: F, val direction: SortDirection = SortDirection.Natural) {
    /**
     * The sort after a tap on [picked] (owner, 2026-12-08: one entry per field, with an arrow): the
     * field already in use turns round; another field starts its own way ([SortDirection.Natural]).
     */
    fun pick(picked: F): SortChoice<F> = if (picked == field) copy(direction = direction.flipped()) else SortChoice(picked)

    /** Whether the list now runs upwards (A to Z, lowest or oldest first), when [field]'s own way is upwards when [naturalUp]. */
    fun runsUp(naturalUp: Boolean): Boolean = naturalUp == (direction == SortDirection.Natural)
}

/** The arrow beside the field a list is sorted by: up for A to Z, lowest or oldest first; down for the other way. */
@Composable
internal fun SortArrow(up: Boolean, modifier: Modifier = Modifier) {
    Icon(
        if (up) Icons.Filled.ArrowUpward else Icons.Filled.ArrowDownward,
        contentDescription = stringResource(if (up) R.string.sort_ascending else R.string.sort_descending),
        tint = OmniTheme.status.info,
        modifier = modifier.size(18.dp),
    )
}

/**
 * One list's sort fields, the one in use marked with its [SortArrow]. Every sort in the app is
 * built from these: [SortMenu] for a menu behind the sort button (Hosts, Files, shares), and
 * [SortChips] for one shown as chips (Monitor › Processes). A tap goes through [SortChoice.pick].
 */
internal class SortFields<F>(
    val fields: List<F>,
    val choice: SortChoice<F>,
    /** Whether [F]'s own way ([SortDirection.Natural]) runs upwards, for its arrow. */
    val naturalUp: (F) -> Boolean,
    val label: @Composable (F) -> String,
    val onChoose: (SortChoice<F>) -> Unit,
    /** Each field's test tag; the one in use also carries its direction (`.up` or `.down`). */
    val tag: (F) -> String,
) {
    fun arrowUp(field: F): Boolean? = if (field == choice.field) choice.runsUp(naturalUp(field)) else null

    fun tagOf(field: F): String = tag(field) + when (arrowUp(field)) {
        true -> ".up"
        false -> ".down"
        null -> ""
    }
}

/**
 * The sort button and its menu: [fields] one entry each. [changed] tints the button while the list
 * is not in its default order. [button] draws the button (an [IconButton] unless a toolbar has its own size).
 */
@Composable
internal fun <F> SortMenu(
    fields: SortFields<F>,
    contentDescription: String,
    changed: Boolean,
    modifier: Modifier = Modifier,
    fontSize: TextUnit = TextUnit.Unspecified,
    button: @Composable (onClick: () -> Unit, icon: @Composable () -> Unit) -> Unit = { onClick, icon -> IconButton(onClick = onClick) { icon() } },
    /** More menu entries under a divider (the Hosts card density); [close] shuts the menu. */
    extra: (@Composable (close: () -> Unit) -> Unit)? = null,
) {
    var open by remember { mutableStateOf(false) }
    Box(modifier) {
        button({ open = true }) {
            Icon(
                Icons.AutoMirrored.Filled.Sort,
                contentDescription = contentDescription,
                tint = if (changed) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        OverflowDropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            for (field in fields.fields) {
                val up = fields.arrowUp(field)
                DropdownMenuItem(
                    text = { Text(fields.label(field), fontSize = fontSize, fontWeight = if (up != null) FontWeight.Bold else null) },
                    trailingIcon = up?.let { { SortArrow(it) } },
                    onClick = {
                        open = false
                        fields.onChoose(fields.choice.pick(field))
                    },
                    modifier = Modifier.testTag(fields.tagOf(field)).semantics { selected = up != null },
                )
            }
            extra?.let {
                androidx.compose.material3.HorizontalDivider()
                it { open = false }
            }
        }
    }
}

/** [fields] as a row of chips, the one in use selected and marked with its [SortArrow]. */
@Composable
internal fun <F> SortChips(fields: SortFields<F>, fontSize: TextUnit = TextUnit.Unspecified) {
    for (field in fields.fields) {
        val up = fields.arrowUp(field)
        FilterChip(
            selected = up != null,
            onClick = { fields.onChoose(fields.choice.pick(field)) },
            label = { Text(fields.label(field), fontSize = fontSize) },
            trailingIcon = up?.let { { SortArrow(it) } },
            modifier = Modifier.testTag(fields.tagOf(field)),
        )
    }
}
