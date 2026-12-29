package com.jetsetslow.omniterm.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.jetsetslow.omniterm.R
import com.jetsetslow.omniterm.data.AlertForwarding
import com.jetsetslow.omniterm.data.AlertForwardingDelivery
import com.jetsetslow.omniterm.data.EndpointChecks
import com.jetsetslow.omniterm.ui.theme.OmniTheme
import java.text.DateFormat
import java.util.Date

/** The Alerts screen's forwarding line: where alerts go besides this phone, and how the last one went. */
@Composable
internal fun AlertForwardingRow(viewModel: AppViewModel) {
    val draft = viewModel.alertForwardingEditorDrafts.current
    val config = viewModel.alertForwarding
    Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Column(modifier = Modifier.weight(1f)) {
            Text(stringResource(R.string.alert_forwarding), fontWeight = FontWeight.Bold, fontSize = 13.sp)
            Text(
                if (config.enabled) {
                    stringResource(R.string.alert_forwarding_to, forwardKindName(config.kind), forwardAddress(config))
                } else {
                    stringResource(R.string.alert_forwarding_off)
                },
                fontSize = 11.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            viewModel.alertForwardStatus?.takeIf { config.enabled }?.let { (at, outcome) ->
                val time = DateFormat.getTimeInstance(DateFormat.SHORT).format(Date(at))
                Text(
                    if (outcome.ok) {
                        stringResource(R.string.alert_forwarding_last_ok, time)
                    } else {
                        stringResource(R.string.alert_forwarding_last_failed, time, outcome.detail)
                    },
                    fontSize = 11.sp,
                    color = if (outcome.ok) MaterialTheme.colorScheme.onSurfaceVariant else OmniTheme.status.error,
                )
            }
        }
        TextButton(onClick = viewModel::openAlertForwardingEditor, modifier = Modifier.testTag("alertForward.open")) {
            Text(stringResource(if (config.enabled) R.string.alert_forwarding_change else R.string.alert_forwarding_set_up))
        }
    }
    if (draft != null) {
        AlertForwardingDialog(viewModel, draft, onDismiss = { viewModel.closeAlertForwardingEditor(draft) })
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun AlertForwardingDialog(viewModel: AppViewModel, draft: AlertForwardingDraft, onDismiss: () -> Unit) {
    val config = draft.config
    val error = AlertForwardingDelivery.configError(config)

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.alert_forwarding)) },
        text = {
            Column(
                modifier = Modifier.verticalScrollWithIndicators(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    AlertForwarding.KINDS.forEach { option ->
                        FilterChip(
                            selected = draft.kind == option,
                            onClick = { draft.kind = option; draft.clearTestResult() },
                            label = { Text(forwardKindName(option)) },
                        )
                    }
                }
                if (draft.kind != AlertForwarding.KIND_OFF) {
                    Text(stringResource(R.string.alert_forwarding_what), fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    OutlinedTextField(
                        value = draft.url,
                        onValueChange = { draft.url = it; draft.clearTestResult() },
                        label = {
                            Text(
                                stringResource(
                                    when (draft.kind) {
                                        AlertForwarding.KIND_NTFY -> R.string.alert_forwarding_ntfy_server
                                        AlertForwarding.KIND_GOTIFY -> R.string.alert_forwarding_gotify_server
                                        else -> R.string.alert_forwarding_webhook_url
                                    },
                                ),
                            )
                        },
                        placeholder = {
                            Text(
                                when (draft.kind) {
                                    AlertForwarding.KIND_NTFY -> AlertForwarding.DEFAULT_NTFY_SERVER
                                    AlertForwarding.KIND_GOTIFY -> "https://gotify.example.com"
                                    else -> "https://example.com/hooks/omniterm"
                                },
                            )
                        },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                        modifier = Modifier.fillMaxWidth().testTag("alertForward.url"),
                    )
                    if (draft.kind == AlertForwarding.KIND_NTFY) {
                        OutlinedTextField(
                            value = draft.topic,
                            onValueChange = { draft.topic = it; draft.clearTestResult() },
                            label = { Text(stringResource(R.string.alert_forwarding_topic)) },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth().testTag("alertForward.topic"),
                        )
                        Text(stringResource(R.string.alert_forwarding_ntfy_topic_note), fontSize = 11.sp, color = OmniTheme.status.warn)
                    }
                    OmniPasswordField(
                        value = draft.token,
                        onValueChange = { draft.token = it; draft.clearTestResult() },
                        label = stringResource(
                            when (draft.kind) {
                                AlertForwarding.KIND_NTFY -> R.string.alert_forwarding_ntfy_token
                                AlertForwarding.KIND_GOTIFY -> R.string.alert_forwarding_gotify_token
                                else -> R.string.alert_forwarding_webhook_token
                            },
                        ),
                        modifier = Modifier.fillMaxWidth().testTag("alertForward.token"),
                    )
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(stringResource(R.string.alert_forwarding_resolved), modifier = Modifier.weight(1f), fontSize = 13.sp)
                        Switch(checked = draft.includeResolved, onCheckedChange = { draft.includeResolved = it; draft.clearTestResult() })
                    }
                    if (AlertForwarding.isCleartext(config)) {
                        Text(stringResource(R.string.alert_forwarding_cleartext), fontSize = 11.sp, color = OmniTheme.status.warn)
                    }
                    error?.let { Text(it, fontSize = 11.sp, color = OmniTheme.status.error) }
                    TextButton(
                        enabled = error == null && !draft.testing,
                        onClick = {
                            val tested = draft.config
                            draft.testing = true
                            viewModel.testAlertForwarding(tested) { outcome ->
                                draft.finishTest(tested, outcome)
                            }
                        },
                        modifier = Modifier.testTag("alertForward.test"),
                    ) {
                        if (draft.testing) {
                            CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                            Spacer(Modifier.width(6.dp))
                        }
                        Text(stringResource(R.string.alert_forwarding_test))
                    }
                    draft.visibleTestResult?.let { outcome ->
                        Text(
                            if (outcome.ok) {
                                stringResource(R.string.alert_forwarding_test_ok, outcome.detail)
                            } else {
                                stringResource(R.string.alert_forwarding_test_failed, outcome.detail)
                            },
                            fontSize = 11.sp,
                            color = if (outcome.ok) OmniTheme.status.ok else OmniTheme.status.error,
                            modifier = Modifier.testTag("alertForward.testResult"),
                        )
                    }
                }
            }
        },
        confirmButton = {
            Button(
                enabled = error == null,
                onClick = {
                    viewModel.saveAlertForwarding(config)
                    onDismiss()
                },
            ) { Text(stringResource(R.string.save)) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
    )
}

class AlertForwardingDraft(initial: AlertForwarding.Config) {
    val key = KEY
    var kind by mutableStateOf(initial.kind)
    var url by mutableStateOf(initial.url)
    var topic by mutableStateOf(initial.topic)
    var token by mutableStateOf(initial.token)
    var includeResolved by mutableStateOf(initial.includeResolved)
    var testResult by mutableStateOf<AlertForwarding.Outcome?>(null)
        private set
    var testing by mutableStateOf(false)
    private var testedConfig by mutableStateOf<AlertForwarding.Config?>(null)

    val config: AlertForwarding.Config
        get() = AlertForwarding.Config(kind, url, topic, token, includeResolved)
    val visibleTestResult: AlertForwarding.Outcome?
        get() = testResult.takeIf { testedConfig == config }

    fun clearTestResult() {
        testResult = null
        testedConfig = null
    }

    fun finishTest(config: AlertForwarding.Config, outcome: AlertForwarding.Outcome) {
        testing = false
        testedConfig = config
        testResult = outcome
    }

    companion object {
        const val KEY = "alert-forwarding"
    }
}

private fun forwardKindName(kind: String) = when (kind) {
    AlertForwarding.KIND_NTFY -> "ntfy"
    AlertForwarding.KIND_GOTIFY -> "Gotify"
    AlertForwarding.KIND_WEBHOOK -> "Webhook"
    else -> "Off"
}

/** Where alerts go, short: the server's host, and the topic for ntfy. */
private fun forwardAddress(config: AlertForwarding.Config): String {
    val url = config.url.ifBlank { AlertForwarding.DEFAULT_NTFY_SERVER }
    val host = EndpointChecks.schemeHostPort(url).second ?: url
    return if (config.kind == AlertForwarding.KIND_NTFY) "$host/${config.topic}" else host
}
