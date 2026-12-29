package com.jetsetslow.omniterm.ui

import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Error
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.DialogProperties
import com.jetsetslow.omniterm.R
import com.jetsetslow.omniterm.ui.theme.OmniMotion
import com.jetsetslow.omniterm.ui.theme.OmniTheme

/**
 * An editor's Test of its draft as it stands: what it runs, whether it is running, and what the last
 * run found ([result], [passed]). The tags keep each editor's own names for its tests.
 */
@Immutable
class EditorTest(
    val onTest: () -> Unit,
    val running: Boolean = false,
    val enabled: Boolean = true,
    val result: String? = null,
    val passed: Boolean = false,
    val tag: String = "editor.test",
    val resultTag: String = "editor.test.result",
)

/**
 * The buttons every editor shows, the same on each of its pages and tabs: Cancel, Test when the
 * editor can test its draft, and Save. [onNext], for a new host, steps to the next tab. The last
 * test's result is above the buttons, so it is seen from any page. The host editor had Save only on
 * its last tab and Test only on Credentials; the tunnel editors had Test inside the part that scrolls.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun EditorActionBar(
    onCancel: () -> Unit,
    onSave: () -> Unit,
    saveLabel: String,
    modifier: Modifier = Modifier,
    saving: Boolean = false,
    saveEnabled: Boolean = true,
    savingLabel: String = saveLabel,
    saveTag: String = "editor.save",
    test: EditorTest? = null,
    onNext: (() -> Unit)? = null,
) {
    Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        test?.result?.let {
            Text(
                it,
                fontSize = 12.sp,
                color = if (test.passed) OmniTheme.status.ok else OmniTheme.status.error,
                modifier = Modifier.fillMaxWidth().testTag(test.resultTag),
            )
        }
        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            TextButton(onClick = onCancel, enabled = !saving, modifier = Modifier.testTag("editor.cancel")) {
                Text(stringResource(R.string.cancel))
            }
            if (test != null) {
                OutlinedButton(
                    onClick = test.onTest,
                    enabled = test.enabled && !test.running && !saving,
                    modifier = Modifier.testTag(test.tag),
                ) {
                    if (test.running) {
                        CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                        Spacer(Modifier.width(8.dp))
                        Text(stringResource(R.string.editor_testing))
                    } else {
                        Text(stringResource(R.string.editor_test))
                    }
                }
            }
            if (onNext != null) {
                TextButton(onClick = onNext, enabled = !saving, modifier = Modifier.testTag("editor.next")) {
                    Text(stringResource(R.string.next))
                }
            }
            Button(onClick = onSave, enabled = saveEnabled && !saving, modifier = Modifier.testTag(saveTag)) {
                if (saving) {
                    CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                    Spacer(Modifier.width(8.dp))
                    Text(savingLabel)
                } else {
                    Text(saveLabel)
                }
            }
        }
    }
}

/**
 * An editor in a dialog: [content] scrolls, [actions] (an [EditorActionBar]) stay below it. A tap
 * outside or Back closes it at once only when nothing changed; with unsaved changes ([hasChanges],
 * from [rememberEditorChanges]) it asks first, where it used to drop them. Nothing closes it while
 * [saving]. Cancel stays a plain cancel.
 */
@Composable
fun EditorDialog(
    title: String?,
    hasChanges: () -> Boolean,
    saving: Boolean,
    onClose: () -> Unit,
    actions: @Composable () -> Unit,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    val confirm = rememberConfirm()
    AlertDialog(
        onDismissRequest = {
            when {
                saving -> Unit
                hasChanges() -> confirm.ask(
                    confirm.str(R.string.discard_changes),
                    confirm.str(R.string.editor_unsaved_changes),
                    confirmLabel = confirm.str(R.string.discard),
                ) { onClose() }
                else -> onClose()
            }
        },
        // The dialog makes room for the keyboard itself: left to the window, a tall editor kept its
        // height and the keyboard covered the actions.
        modifier = modifier.safeDrawingPadding(),
        title = if (title == null) null else { { Text(title) } },
        text = content,
        confirmButton = actions,
        properties = DialogProperties(decorFitsSystemWindows = false),
    )
    ConfirmHost(confirm)
}

/**
 * Tells, when asked, whether an editor's [fields] differ from what they held once [ready] became true:
 * when it opened, or for an edit whose saved values load later, once they had loaded. It reads the
 * fields when asked, so a Back pressed before the screen redrew still sees the last keystroke.
 */
@Composable
fun rememberEditorChanges(ready: Boolean = true, fields: () -> List<Any?>): () -> Boolean {
    val baseline = remember(ready) { if (ready) fields() else null }
    val latest by rememberUpdatedState(fields)
    return { baseline != null && baseline != latest() }
}

/** The tabs of an editor, for [EditorTabRow] and [EditorPager]: a tap slides to the next one, as on every screen. */
@Composable
fun rememberEditorPages(selected: Int, pageCount: Int, onSelect: (Int) -> Unit): SubtabPages =
    rememberSubtabPages(selected, pageCount, swiped = false, onSelect = onSelect)

/**
 * An editor's tabs. A tab in [flagged] is one the user left with a problem on it, marked so the
 * problem is found from any tab. [tags] name each tab for tests.
 */
@Composable
fun EditorTabRow(
    pages: SubtabPages,
    labels: List<String>,
    flagged: Set<Int>,
    tags: List<String>,
    modifier: Modifier = Modifier,
) {
    SubtabRow(pages, modifier, scrollableWhenOverflow = true) {
        labels.forEachIndexed { index, label ->
            val marked = index in flagged
            Tab(selected = pages.selected == index, onClick = { pages.onSelect(index) }, modifier = Modifier.testTag(tags[index])) {
                MarkedLabel(
                    marker = if (marked) {
                        {
                            Icon(
                                Icons.Filled.Error,
                                contentDescription = stringResource(R.string.editor_tab_problem),
                                tint = OmniTheme.status.error,
                                modifier = Modifier.size(12.dp),
                            )
                        }
                    } else null,
                    modifier = Modifier.padding(8.dp),
                ) {
                    Text(label, fontSize = 12.sp, color = if (marked) OmniTheme.status.error else Color.Unspecified)
                }
            }
        }
    }
}

/**
 * The page of an editor's tab shown, in a form that scrolls as a whole. It is as tall as what it
 * holds and grows or shrinks to the next page's height instead of jumping there.
 */
@Composable
fun EditorPager(pages: SubtabPages, spacing: Dp, page: @Composable ColumnScope.(index: Int) -> Unit) {
    SubtabPager(pages, Modifier.fillMaxWidth().animateContentSize(OmniMotion.settleAfterTap())) { index ->
        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(spacing)) { page(index) }
    }
}

/**
 * [label] with [marker] raised just past its end, like a footnote sign. The label is measured with
 * all the room there is: a marker beside it took the room "Connection" needs in a phone's tab, and
 * the word broke in two; on the label's corner it covered the last letter. Label and marker are
 * reported together; when that is wider than the room, the layout centres them over it, so the
 * marker uses the padding around the label.
 */
@Composable
private fun MarkedLabel(marker: (@Composable () -> Unit)?, modifier: Modifier = Modifier, label: @Composable () -> Unit) {
    Layout(content = { label(); marker?.invoke() }, modifier = modifier) { measurables, constraints ->
        val text = measurables[0].measure(constraints)
        val mark = measurables.getOrNull(1)?.measure(Constraints())
        val gap = 1.dp.roundToPx()
        layout(text.width + (mark?.let { gap + it.width } ?: 0), text.height) {
            text.place(0, 0)
            mark?.place(text.width + gap, -mark.height / 3)
        }
    }
}
