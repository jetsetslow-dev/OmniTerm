package com.jetsetslow.omniterm.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.dp
import com.jetsetslow.omniterm.text.TextIds as R
import com.jetsetslow.omniterm.text.Texts
import com.jetsetslow.omniterm.text.currentTexts
import com.jetsetslow.omniterm.text.stringResource
import com.jetsetslow.omniterm.ui.theme.OmniTheme

/** A queued destructive-action confirmation. */
data class ConfirmRequest(
    val title: String,
    val message: String,
    val confirmLabel: String,
    val destructive: Boolean,
    val onConfirm: () -> Unit,
    val onCancel: () -> Unit = {},
    /** A checkbox under the message, unticked by default; [onConfirmOption] receives its state. */
    val optionLabel: String? = null,
    val onConfirmOption: (Boolean) -> Unit = {},
)

/** Holds the pending confirmation for a screen; `ask` queues one, `ConfirmHost` renders it. */
class ConfirmController {
    var pending by mutableStateOf<ConfirmRequest?>(null)
        private set

    /** The checkbox of a request made with [askWithOption]. */
    var optionChecked by mutableStateOf(false)

    /**
     * The screen's current texts, refreshed by [rememberConfirm] on every composition so a
     * locale or configuration change is followed. `ask` is called from click handlers, where
     * `stringResource` is not available, so its text is resolved through [str].
     */
    var texts: Texts? = null

    /** A string resource for an `ask` call; formatted like [Texts.getString]. */
    fun str(id: Int, vararg args: Any): String =
        checkNotNull(texts) { "ConfirmController.str needs a controller from rememberConfirm()" }
            .getString(id, *args)

    /** A plural string resource for an `ask` call; formatted like [Texts.getQuantityString]. */
    fun plural(id: Int, count: Int, vararg args: Any): String =
        checkNotNull(texts) { "ConfirmController.plural needs a controller from rememberConfirm()" }
            .getQuantityString(id, count, *args)

    fun ask(
        title: String,
        message: String,
        confirmLabel: String = "Confirm",
        destructive: Boolean = true,
        onCancel: () -> Unit = {},
        onConfirm: () -> Unit,
    ) {
        pending = ConfirmRequest(title, message, confirmLabel, destructive, onConfirm, onCancel)
    }

    /** Like [ask], with an unticked checkbox labelled [optionLabel] whose state goes to [onConfirm]. */
    fun askWithOption(
        title: String,
        message: String,
        optionLabel: String,
        confirmLabel: String = "Confirm",
        destructive: Boolean = true,
        onConfirm: (Boolean) -> Unit,
    ) {
        optionChecked = false
        pending = ConfirmRequest(
            title, message, confirmLabel, destructive,
            onConfirm = {}, optionLabel = optionLabel, onConfirmOption = onConfirm,
        )
    }

    fun dismiss() {
        val request = pending ?: return
        pending = null
        request.onCancel()
    }

    fun confirm() {
        val request = pending ?: return
        pending = null
        if (request.optionLabel != null) request.onConfirmOption(optionChecked) else request.onConfirm()
    }
}

@Composable
fun rememberConfirm(): ConfirmController {
    val texts = currentTexts()
    return remember { ConfirmController() }.also { it.texts = texts }
}

/** Renders the queued confirmation dialog (if any). Place once per screen. */
@Composable
fun ConfirmHost(controller: ConfirmController) {
    val req = controller.pending ?: return
    AlertDialog(
        onDismissRequest = { controller.dismiss() },
        title = { Text(req.title) },
        text = {
            val option = req.optionLabel
            // A long message (a host's dependent rows, say) scrolls under a cap instead of
            // pushing the buttons off a small screen.
            Column(Modifier.heightIn(max = 360.dp).verticalScrollWithIndicators(rememberScrollState())) {
                Text(req.message)
                if (option != null) {
                    Spacer(Modifier.height(8.dp))
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(8.dp))
                            .toggleable(
                                value = controller.optionChecked,
                                role = Role.Checkbox,
                                onValueChange = { controller.optionChecked = it },
                            ),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Checkbox(checked = controller.optionChecked, onCheckedChange = null, modifier = Modifier.clearAndSetSemantics {})
                        Spacer(Modifier.width(8.dp))
                        Text(option)
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = {
                controller.confirm()
            }, modifier = Modifier.testTag("confirm.ok")) {
                Text(req.confirmLabel, color = if (req.destructive) OmniTheme.status.error else MaterialTheme.colorScheme.primary)
            }
        },
        dismissButton = { TextButton(onClick = { controller.dismiss() }, modifier = Modifier.testTag("confirm.cancel")) { Text(stringResource(R.string.cancel)) } },
    )
}

/** Asks before discarding unsaved edits to [subject] ("this schedule", say), then runs [onDiscard]. */
fun ConfirmController.askDiscardUnsavedEdits(subject: String, onDiscard: () -> Unit) {
    ask(
        str(R.string.discard_changes),
        str(R.string.you_have_unsaved_edits_to_discard, subject),
        confirmLabel = str(R.string.discard),
    ) { onDiscard() }
}
