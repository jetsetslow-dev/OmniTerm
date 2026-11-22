package com.jetsetslow.omniterm.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.jetsetslow.omniterm.R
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
    title: String,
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
        modifier = modifier,
        title = { Text(title) },
        text = content,
        confirmButton = actions,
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
