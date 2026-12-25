package com.jetsetslow.omniterm.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.FilterChip
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.jetsetslow.omniterm.data.CredentialProfileEntity
import com.jetsetslow.omniterm.data.ServerEntity
import com.jetsetslow.omniterm.data.tunnel.TunnelRules
import com.jetsetslow.omniterm.data.tunnel.TunnelUse
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.jetsetslow.omniterm.CrashGuard
import com.jetsetslow.omniterm.R
import com.jetsetslow.omniterm.ui.theme.OmniTheme
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/*
 * Form pieces shared by the dialogs for things that are not hosts but are reached from the phone:
 * SNMP devices and Proxmox servers.
 */

/**
 * The add or edit dialog: [title], the scrolling [fields], then [error] in red (tagged
 * `<tagPrefix>.error`), Save (`<tagPrefix>.save`, off while [saving]) and Cancel. With unsaved changes
 * ([hasChanges]) a tap outside or Back asks first (see [EditorDialog]).
 */
@Composable
internal fun DeviceFormDialog(
    title: String,
    tagPrefix: String,
    error: String?,
    saving: Boolean,
    hasChanges: () -> Boolean,
    onSave: () -> Unit,
    onDismiss: () -> Unit,
    fields: @Composable ColumnScope.() -> Unit,
) {
    EditorDialog(
        title = title,
        hasChanges = hasChanges,
        saving = saving,
        onClose = onDismiss,
        actions = {
            EditorActionBar(
                onCancel = onDismiss,
                onSave = onSave,
                saveLabel = stringResource(R.string.save),
                saving = saving,
                savingLabel = stringResource(R.string.saving),
                saveTag = "$tagPrefix.save",
            )
        },
        content = {
            Column(Modifier.verticalScrollWithIndicators(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                fields()
                error?.let { Text(it, color = OmniTheme.status.error, fontSize = 12.sp, modifier = Modifier.testTag("$tagPrefix.error")) }
            }
        },
    )
}

/**
 * One device form's Test work, held by its draft: the running flag and the result live here, not in
 * the screen's `remember`, so a rotation keeps a finished result and a running Test (its scope is
 * this holder's, not the composition's). Memory only, like the draft: never saved state or the
 * database, since a result can name an address.
 */
@Stable
class DeviceFormTestState {
    val runningState = mutableStateOf(false)
    val resultState = mutableStateOf<Pair<Boolean, String>?>(null)
    private var resultFor: Any? = null
    private var enteredNow: Any? = null
    private var job: Job? = null
    private var scope: CoroutineScope? = null
    private var generation = 0

    /** The form now shows [entered]: a result for other values no longer describes it. */
    fun enteredChanged(entered: Any) {
        enteredNow = entered
        if (resultFor != null && resultFor != entered) {
            resultFor = null
            resultState.value = null
        }
    }

    /** Whether the result is the one from testing [entered] as it stands. */
    fun showsFor(entered: Any): Boolean = resultFor == entered

    /** Runs [onTest] for [entered]: null means it answered ([connected] is shown), else why it failed. */
    fun start(entered: Any, connected: String, onTest: suspend () -> String?) {
        val run = ++generation
        resultFor = entered
        enteredNow = entered
        resultState.value = null
        runningState.value = true
        val launched = scope().launch {
            try {
                val outcome = try {
                    onTest()?.let { false to it } ?: (true to connected)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    false to (e.message ?: e.javaClass.simpleName)
                }
                if (resultFor == entered && enteredNow == entered) {
                    resultState.value = outcome
                }
            } finally {
                if (generation == run) runningState.value = false
            }
        }
        job = launched
    }

    /** The form closed: its Test stops and its result is forgotten. */
    fun cancelAndForget() {
        generation++
        job?.cancel()
        job = null
        runningState.value = false
        resultState.value = null
        resultFor = null
    }

    private fun scope(): CoroutineScope =
        scope ?: CrashGuard.scope("DeviceFormFields", Dispatchers.Main, tellUser = true).also { scope = it }
}

/**
 * A device form's Test, tagged `<tagPrefix>.test`, and what it found under it
 * (`<tagPrefix>.test.result`): [onTest] probes the draft as typed and returns null when it
 * answered, or why it failed, and never saves the draft. Save never depends on it. [entered] is
 * what is tested: once it changes, the result no longer describes the form and is dropped, also
 * when a test of the earlier values answers late.
 */
@Composable
internal fun DeviceFormTest(tagPrefix: String, entered: Any, state: DeviceFormTestState, onTest: suspend () -> String?) {
    val running by state.runningState
    val result by state.resultState
    SideEffect { state.enteredChanged(entered) }
    val connected = stringResource(R.string.connected)
    OutlinedButton(
        onClick = { state.start(entered, connected, onTest) },
        enabled = !running,
        modifier = Modifier.testTag("$tagPrefix.test"),
    ) {
        Text(stringResource(if (running) R.string.editor_testing else R.string.editor_test))
    }
    result?.takeIf { state.showsFor(entered) }?.let { (passed, text) ->
        Text(
            text,
            fontSize = 12.sp,
            color = if (passed) OmniTheme.status.ok else OmniTheme.status.error,
            modifier = Modifier.testTag("$tagPrefix.test.result"),
        )
    }
}

/**
 * Name, address and port, tagged `<tagPrefix>.field.name`, `.host` and `.port`. The address is
 * trimmed as it is typed and the port keeps up to five digits.
 *
 * When [savedServers] is non-empty, a saved-host picker (`<tagPrefix>.field.savedHost`) fills the
 * name and address only — never the port (device ports such as SNMP 161 / Proxmox 8006 differ
 * from a saved host's SSH port) and never any username or secret.
 */
@Composable
internal fun NameAddressPortFields(
    name: String,
    onName: (String) -> Unit,
    host: String,
    onHost: (String) -> Unit,
    port: String,
    onPort: (String) -> Unit,
    addressLabel: String,
    portLabel: String,
    tagPrefix: String,
    profiles: List<CredentialProfileEntity>,
    savedServers: List<ServerEntity> = emptyList(),
) {
    var pickedSavedHostId by remember { mutableStateOf<Int?>(null) }
    if (savedServers.isNotEmpty()) {
        HostPickerField(
            label = stringResource(R.string.use_a_saved_host),
            servers = savedServers,
            profiles = profiles,
            selectedIds = pickedSavedHostId?.let { setOf(it) } ?: emptySet(),
            singleSelect = true,
            onToggle = { id ->
                savedServers.find { it.id == id }?.let { srv ->
                    pickedSavedHostId = id
                    onName(srv.name)
                    onHost(srv.host)
                }
            },
            modifier = Modifier.fillMaxWidth().testTag("$tagPrefix.field.savedHost"),
        )
    }
    OutlinedTextField(name, { pickedSavedHostId = null; onName(it) }, label = { Text(stringResource(R.string.snmp_name)) }, singleLine = true, modifier = Modifier.fillMaxWidth().testTag("$tagPrefix.field.name"))
    OutlinedTextField(host, { pickedSavedHostId = null; onHost(it.trim()) }, label = { Text(addressLabel) }, singleLine = true, modifier = Modifier.fillMaxWidth().testTag("$tagPrefix.field.host"))
    OutlinedTextField(
        port, { onPort(it.filter(Char::isDigit).take(5)) }, label = { Text(portLabel) }, singleLine = true,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number), modifier = Modifier.fillMaxWidth().testTag("$tagPrefix.field.port"),
    )
}

/**
 * "Reach it through": Direct or one of the saved VPN tunnels. Shown only when there are tunnels, or
 * when it is set to one that no longer exists, so that can be changed;
 * [note] explains what a tunnel means for this kind of thing, under the chips while one is picked.
 * With [tunnelsEnabled] false the tunnel chips are shown greyed out: a saved tunnel stays shown
 * and is kept until Direct is picked. Direct is always available.
 */
@Composable
internal fun TunnelChoice(
    viewModel: AppViewModel,
    tunnelId: Int?,
    onChange: (Int?) -> Unit,
    note: String,
    tagPrefix: String,
    use: TunnelUse? = null,
    tunnelsEnabled: Boolean = true,
) {
    val tunnels by viewModel.tunnels.collectAsStateWithLifecycle()
    if (tunnels.isEmpty() && tunnelId == null) return
    // A tunnel that cannot carry [use] (Cloudflare Access carries SSH only, TunnelRules) is not
    // offered; a previously saved selection is shown disabled with the note instead of vanishing
    // silently. No [use]: every tunnel is offered.
    fun carries(kind: String) = use == null || TunnelRules.carries(kind, use)
    val visible = tunnels.filter { carries(it.kind) }
    val selectedExcluded = tunnels.firstOrNull { it.id == tunnelId && !carries(it.kind) }
    if (visible.isEmpty() && tunnelId == null) return
    Text(stringResource(R.string.snmp_tunnel), fontSize = 12.sp)
    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        FilterChip(tunnelId == null, { onChange(null) }, label = { Text(stringResource(R.string.snmp_direct)) }, modifier = Modifier.testTag("$tagPrefix.tunnel.none"))
        visible.forEach { t ->
            FilterChip(tunnelId == t.id, { onChange(t.id) }, label = { Text(t.name) }, enabled = tunnelsEnabled, modifier = Modifier.testTag("$tagPrefix.tunnel.${t.id}"))
        }
        if (selectedExcluded != null) {
            FilterChip(
                selected = true,
                onClick = {},
                enabled = false,
                label = { Text(selectedExcluded.name) },
                modifier = Modifier.testTag("$tagPrefix.tunnel.${selectedExcluded.id}"),
            )
        }
    }
    if (tunnelId != null) Text(note, fontSize = 11.sp, color = OmniTheme.status.warn)
}
