package com.jetsetslow.omniterm.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.jetsetslow.omniterm.data.QuickScriptEntity
import com.jetsetslow.omniterm.text.TextIds as R
import com.jetsetslow.omniterm.text.stringResource

data class ScriptEditorDraft(
    val emoji: String,
    val name: String,
    val command: String,
    val category: String,
    val availableForQuick: Boolean,
    val availableForFleet: Boolean,
    val targetOs: String,
    val targetSystem: String,
    val notes: String,
)

@Composable
fun SharedScriptEditorDialog(
    existing: QuickScriptEntity?,
    title: String,
    initialCommand: String = "",
    initialCategory: String = "General",
    defaultAvailableForQuick: Boolean = true,
    defaultAvailableForFleet: Boolean = false,
    defaultTargetOs: String = "Any",
    knownCategories: List<String> = emptyList(),
    onDismiss: () -> Unit,
    onSave: (ScriptEditorDraft) -> Unit,
) {
    // Every field is saveable: rotation recreates the activity with this dialog still open
    // (its visibility is saveable at the call sites), and the draft must come back with it.
    var nameInput by rememberSaveable { mutableStateOf(existing?.name ?: "") }
    var emojiInput by rememberSaveable { mutableStateOf(existing?.emoji ?: "CMD") }
    var cmdInput by rememberSaveable { mutableStateOf(existing?.command ?: initialCommand) }
    var categoryInput by rememberSaveable {
        mutableStateOf(existing?.category?.ifBlank { "General" } ?: initialCategory.ifBlank { "General" })
    }
    var availableForQuick by rememberSaveable { mutableStateOf(existing?.availableForQuick ?: defaultAvailableForQuick) }
    var availableForFleet by rememberSaveable { mutableStateOf(existing?.availableForFleet ?: defaultAvailableForFleet) }
    var targetOs by rememberSaveable { mutableStateOf(existing?.targetOs?.ifBlank { "Any" } ?: defaultTargetOs.ifBlank { "Any" }) }
    var targetSystem by rememberSaveable { mutableStateOf(existing?.targetSystem?.ifBlank { "Any" } ?: "Any") }
    var notesInput by rememberSaveable { mutableStateOf(existing?.notes ?: "") }
    var categoryMenuExpanded by remember { mutableStateOf(false) }
    var osMenuExpanded by remember { mutableStateOf(false) }
    var systemMenuExpanded by remember { mutableStateOf(false) }

    val isDirty = remember(nameInput, emojiInput, cmdInput, categoryInput, availableForQuick, availableForFleet, targetOs, targetSystem, notesInput) {
        val ogName = existing?.name ?: ""
        val ogEmoji = existing?.emoji ?: "CMD"
        val ogCmd = existing?.command ?: initialCommand
        val ogCat = existing?.category?.ifBlank { "General" } ?: initialCategory.ifBlank { "General" }
        val ogQuick = existing?.availableForQuick ?: defaultAvailableForQuick
        val ogFleet = existing?.availableForFleet ?: defaultAvailableForFleet
        val ogOs = existing?.targetOs?.ifBlank { "Any" } ?: defaultTargetOs.ifBlank { "Any" }
        val ogSys = existing?.targetSystem?.ifBlank { "Any" } ?: "Any"
        val ogNotes = existing?.notes ?: ""

        nameInput != ogName || emojiInput != ogEmoji || cmdInput != ogCmd || categoryInput != ogCat ||
        availableForQuick != ogQuick || availableForFleet != ogFleet || targetOs != ogOs ||
        targetSystem != ogSys || notesInput != ogNotes
    }

    val confirm = rememberConfirm()
    ConfirmHost(confirm)

    fun attemptDismiss() {
        if (isDirty) {
            confirm.ask(confirm.str(R.string.discard_changes), confirm.str(R.string.you_have_unsaved_edits_to_this), confirmLabel = confirm.str(R.string.discard)) {
                onDismiss()
            }
        } else {
            onDismiss()
        }
    }

    AlertDialog(
        onDismissRequest = { attemptDismiss() },
        title = { Text(title) },
        text = {
            OverflowDialogBody(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedTextField(
                    value = emojiInput,
                    onValueChange = { emojiInput = it.take(6).uppercase() },
                    label = { Text(stringResource(R.string.shortcut_label)) },
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = nameInput,
                    onValueChange = { nameInput = it },
                    label = { Text(stringResource(R.string.script_name)) },
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = cmdInput,
                    onValueChange = { cmdInput = it },
                    label = { Text(stringResource(R.string.command)) },
                    supportingText = { Text(stringResource(R.string.script_params_hint)) },
                    modifier = Modifier.fillMaxWidth(),
                    minLines = 2,
                )
                Box(modifier = Modifier.fillMaxWidth()) {
                    OutlinedTextField(
                        value = categoryInput,
                        onValueChange = { categoryInput = it },
                        label = { Text(stringResource(R.string.category_group)) },
                        modifier = Modifier.fillMaxWidth(),
                        trailingIcon = {
                            IconButton(onClick = { categoryMenuExpanded = true }) {
                                Icon(Icons.Filled.ArrowDropDown, stringResource(R.string.pick_existing_category_cd))
                            }
                        },
                    )
                    OverflowDropdownMenu(expanded = categoryMenuExpanded, onDismissRequest = { categoryMenuExpanded = false }) {
                        knownCategories.forEach { cat ->
                            DropdownMenuItem(text = { Text(cat) }, onClick = { categoryInput = cat; categoryMenuExpanded = false })
                        }
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(16.dp), verticalAlignment = Alignment.CenterVertically) {
                    CheckboxRow(availableForQuick, { availableForQuick = it }, stringResource(R.string.quick), tag = "script.availableForQuick")
                    CheckboxRow(availableForFleet, { availableForFleet = it }, stringResource(R.string.fleet), tag = "script.availableForFleet")
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Box(modifier = Modifier.weight(1f)) {
                        OutlinedTextField(
                            value = targetOs,
                            onValueChange = { targetOs = it },
                            label = { Text(stringResource(R.string.quick_os)) },
                            enabled = availableForQuick || availableForFleet,
                            modifier = Modifier.fillMaxWidth(),
                            trailingIcon = {
                                IconButton(onClick = { osMenuExpanded = true }, enabled = availableForQuick || availableForFleet) {
                                    Icon(Icons.Filled.ArrowDropDown, stringResource(R.string.pick_os_cd))
                                }
                            },
                        )
                        OverflowDropdownMenu(expanded = osMenuExpanded, onDismissRequest = { osMenuExpanded = false }) {
                            quickScriptOsOptions.forEach { os ->
                                DropdownMenuItem(text = { Text(os) }, onClick = { targetOs = os; osMenuExpanded = false })
                            }
                        }
                    }
                    Box(modifier = Modifier.weight(1f)) {
                        OutlinedTextField(
                            value = targetSystem,
                            onValueChange = { targetSystem = it },
                            label = { Text(stringResource(R.string.quick_system)) },
                            enabled = availableForQuick || availableForFleet,
                            modifier = Modifier.fillMaxWidth(),
                            trailingIcon = {
                                IconButton(onClick = { systemMenuExpanded = true }, enabled = availableForQuick || availableForFleet) {
                                    Icon(Icons.Filled.ArrowDropDown, stringResource(R.string.pick_system_cd))
                                }
                            },
                        )
                        OverflowDropdownMenu(expanded = systemMenuExpanded, onDismissRequest = { systemMenuExpanded = false }) {
                            quickScriptSystemOptions.forEach { system ->
                                DropdownMenuItem(text = { Text(system) }, onClick = { targetSystem = system; systemMenuExpanded = false })
                            }
                        }
                    }
                }
                Text(
                    stringResource(R.string.script_target_hint),
                    fontSize = 11.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                OutlinedTextField(
                    value = notesInput,
                    onValueChange = { notesInput = it },
                    label = { Text(stringResource(R.string.notes_optional)) },
                    placeholder = { Text(stringResource(R.string.what_this_script_does_caveats_etc)) },
                    modifier = Modifier.fillMaxWidth(),
                    minLines = 2,
                )
            }
        },
        confirmButton = {
            Button(
                enabled = nameInput.isNotBlank() && cmdInput.isNotBlank() && (availableForQuick || availableForFleet),
                onClick = {
                    onSave(
                        ScriptEditorDraft(
                            emoji = emojiInput.ifBlank { "CMD" },
                            name = nameInput.trim(),
                            command = cmdInput.trim(),
                            category = categoryInput.ifBlank { "General" }.trim(),
                            availableForQuick = availableForQuick,
                            availableForFleet = availableForFleet,
                            targetOs = targetOs.ifBlank { "Any" },
                            targetSystem = targetSystem.ifBlank { "Any" },
                            notes = notesInput.trim(),
                        )
                    )
                },
            ) {
                Text(if (existing != null) stringResource(R.string.save_changes_2) else stringResource(R.string.save))
            }
        },
        dismissButton = {
            TextButton(onClick = { attemptDismiss() }) { Text(stringResource(R.string.cancel)) }
        },
    )
}
