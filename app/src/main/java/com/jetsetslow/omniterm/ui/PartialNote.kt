package com.jetsetslow.omniterm.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.jetsetslow.omniterm.ui.theme.OmniTheme
import kotlin.math.ceil

/**
 * What a check could not read, beside the rows it could: [text] is the host's own reason. It is a
 * note, not the page, so past three lines (more at large text, which fits fewer words on each) it
 * opens with a tap instead of pushing the rows away.
 */
@Composable
internal fun PartialNote(text: String, tag: String, modifier: Modifier = Modifier) {
    var open by rememberSaveable(text) { mutableStateOf(false) }
    var cut by remember(text) { mutableStateOf(false) }
    val lines = ceil(3 * LocalDensity.current.fontScale.coerceAtLeast(1f)).toInt()
    val tap = if (cut || open) {
        Modifier.clickable(role = Role.Button) { open = !open }.heightIn(min = 48.dp).wrapContentHeight()
    } else {
        Modifier
    }
    Text(
        text,
        fontSize = OmniTextSize.Meta,
        color = OmniTheme.status.warn,
        maxLines = if (open) Int.MAX_VALUE else lines,
        overflow = TextOverflow.Ellipsis,
        onTextLayout = { if (!open) cut = it.hasVisualOverflow },
        modifier = modifier.testTag(tag).then(tap).padding(vertical = 4.dp),
    )
}
