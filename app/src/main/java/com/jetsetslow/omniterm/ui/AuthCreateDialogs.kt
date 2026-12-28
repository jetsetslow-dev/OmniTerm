package com.jetsetslow.omniterm.ui

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.jetsetslow.omniterm.R
import com.jetsetslow.omniterm.ui.theme.OmniTheme
import com.jetsetslow.omniterm.data.ssh.SkKeyType

/** A freshly generated key pair shown once, so the user can copy/install it before it is gone. */
data class GeneratedKey(
    val alias: String,
    val privateKey: String,
    val publicKey: String,
    val onSecurityKey: Boolean,
)

/**
 * Create a credential profile, shared by Tools → Auth & keys and the Add host form.
 * [onCreated] receives the new profile's id (and the result message) on success.
 */
@Composable
internal fun CreateCredentialProfileDialog(
    viewModel: AppViewModel,
    onDismiss: () -> Unit,
    onCreated: (newProfileId: Int, message: String) -> Unit = { _, _ -> },
    onFeedback: (ok: Boolean, message: String) -> Unit = { _, _ -> },
) {
    // Non-secrets survive rotation/process death; the password stays plain remember by design.
    var pName by rememberSaveable { mutableStateOf("") }
    var pUser by rememberSaveable { mutableStateOf("") }
    var pPass by remember { mutableStateOf("") }
    var pSudo by remember { mutableStateOf("") }
    var saving by remember { mutableStateOf(false) }
    var saveError by remember { mutableStateOf<String?>(null) }
    AlertDialog(
        onDismissRequest = { if (!saving) onDismiss() },
        title = { Text(stringResource(R.string.create_credential_profile)) },
        text = {
            Column(modifier = Modifier.verticalScrollWithIndicators(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedTextField(value = pName, onValueChange = { pName = it }, enabled = !saving, label = { Text(stringResource(R.string.profile_name)) }, modifier = Modifier.fillMaxWidth())
                OutlinedTextField(value = pUser, onValueChange = { pUser = it }, enabled = !saving, label = { Text(stringResource(R.string.username)) }, modifier = Modifier.fillMaxWidth())
                OmniPasswordField(value = pPass, onValueChange = { if (!saving) pPass = it }, label = stringResource(R.string.password), modifier = Modifier.fillMaxWidth())
                ProfileSudoPasswordField(pSudo, { if (!saving) pSudo = it })
                saveError?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            }
        },
        confirmButton = {
            Button(
                enabled = !saving && pName.isNotBlank() && pUser.isNotBlank() && pPass.isNotBlank(),
                onClick = {
                    saving = true
                    saveError = null
                    var newId: Int? = null
                    viewModel.addCredentialProfile(pName, pUser, "password", pPass, null, onResult = { ok, msg ->
                        saving = false
                        onFeedback(ok, msg)
                        if (ok) {
                            newId?.let { onCreated(it, msg) }
                            onDismiss()
                        } else {
                            saveError = msg
                        }
                    }, onSavedId = { newId = it }, sudoPassword = pSudo)
                },
            ) {
                if (saving) {
                    CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                    Spacer(Modifier.width(8.dp))
                }
                Text(stringResource(if (saving) R.string.saving else R.string.save_profile))
            }
        },
        dismissButton = { TextButton(enabled = !saving, onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
    )
}

/**
 * Generate a new key pair (RSA on this phone, or on a security key), shared by
 * Tools → Auth & keys and the Add host form. [onFinished] fires for every outcome
 * (for caller feedback banners); [onGenerated] only when a key was made, which
 * [GeneratedKeyDialog] then shows.
 */
@Composable
internal fun GenerateKeyDialog(
    viewModel: AppViewModel,
    onDismiss: () -> Unit,
    onGenerated: (alias: String) -> Unit = {},
    onFinished: (ok: Boolean, message: String) -> Unit = { _, _ -> },
) {
    var alias by rememberSaveable { mutableStateOf("") }
    // null: RSA on this phone; otherwise a key made on a security key.
    var securityKeyType by rememberSaveable { mutableStateOf<SkKeyType?>(null) }
    var requirePin by rememberSaveable { mutableStateOf(false) }

    AlertDialog(
        // Generation runs for seconds; a dismissal here would clear the caller's routing
        // flags under the finishing callback.
        onDismissRequest = { if (!viewModel.sshKeygenRunning) onDismiss() },
        title = { Text(stringResource(R.string.generate_cryptographic_keypair)) },
        text = {
            Column(
                verticalArrangement = Arrangement.spacedBy(10.dp),
                modifier = Modifier.verticalScrollWithIndicators(rememberScrollState()),
            ) {
                OutlinedTextField(value = alias, onValueChange = { alias = it }, label = { Text(stringResource(R.string.key_alias_name)) }, modifier = Modifier.fillMaxWidth())
                Text(stringResource(R.string.key_kind), fontWeight = FontWeight.Bold, fontSize = 14.sp)
                listOf(
                    null to R.string.key_kind_rsa,
                    SkKeyType.Ed25519 to R.string.key_kind_ed25519_sk,
                    SkKeyType.EcdsaP256 to R.string.key_kind_ecdsa_sk,
                ).forEach { (kind, label) ->
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier
                            .fillMaxWidth()
                            .selectable(selected = securityKeyType == kind, role = Role.RadioButton) { securityKeyType = kind }
                            .testTag("authKeys.kind.${kind?.name ?: "Rsa"}"),
                    ) {
                        RadioButton(
                            selected = securityKeyType == kind,
                            onClick = null,
                            modifier = Modifier.clearAndSetSemantics {},
                        )
                        Text(stringResource(label), fontSize = 13.sp)
                    }
                }
                if (securityKeyType == null) {
                    Text(stringResource(R.string.omniterm_will_generate_a_real_rsa), fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                } else {
                    Text(stringResource(R.string.security_key_explainer), fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("authKeys.requirePin")
                            .toggleable(value = requirePin, role = Role.Checkbox) { requirePin = it },
                    ) {
                        Checkbox(
                            checked = requirePin,
                            onCheckedChange = null,
                            modifier = Modifier.clearAndSetSemantics {},
                        )
                        Text(stringResource(R.string.security_key_require_pin), fontSize = 13.sp)
                    }
                }
            }
        },
        confirmButton = {
            // Keygen (especially RSA) runs for seconds. Keep the dialog open with a spinner in
            // the button rather than dismissing immediately, which looked like nothing happened.
            Button(
                enabled = alias.isNotBlank() && !viewModel.sshKeygenRunning,
                onClick = {
                    val onSecurityKey = securityKeyType
                    val done = { ok: Boolean, msg: String, priv: String?, pub: String? ->
                        onFinished(ok, msg)
                        if (ok && priv != null && pub != null) {
                            viewModel.showGeneratedKey(GeneratedKey(alias, priv, pub, onSecurityKey != null))
                            onGenerated(alias)
                        }
                        onDismiss()
                    }
                    if (onSecurityKey == null) {
                        viewModel.generateSshKey(alias, "RSA", done)
                    } else {
                        viewModel.generateSecurityKey(alias, onSecurityKey, requirePin, done)
                    }
                },
            ) {
                if (viewModel.sshKeygenRunning) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(16.dp),
                        strokeWidth = 2.dp,
                        color = MaterialTheme.colorScheme.onPrimary,
                    )
                    Spacer(Modifier.width(8.dp))
                    Text(stringResource(R.string.generating))
                } else {
                    Text(stringResource(R.string.generate_keys))
                }
            }
        },
        dismissButton = {
            TextButton(
                enabled = !viewModel.sshKeygenRunning,
                onClick = onDismiss,
            ) { Text(stringResource(R.string.cancel)) }
        },
    )
}

/** Shows a just-generated key once, with copy/install actions, over whichever screen made it. */
@Composable
internal fun GeneratedKeyDialog(viewModel: AppViewModel) {
    val generated = viewModel.generatedKey ?: return
    val onDismiss = viewModel::forgetGeneratedKey
    val context = LocalContext.current
    val clipboardScope = rememberSafeCoroutineScope("GeneratedKeyDialog")
    val copyToClipboard = rememberClipboardCopy()
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.generated_key, generated.alias)) },
        text = {
            Column(modifier = Modifier.verticalScrollWithIndicators(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (generated.onSecurityKey) {
                    Text(stringResource(R.string.security_key_file), fontWeight = FontWeight.Bold)
                    Text(stringResource(R.string.security_key_file_explainer), fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                } else {
                    Text(stringResource(R.string.warning_private_key_is_shown_only), color = OmniTheme.status.error, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                    Text(stringResource(R.string.private_key), fontWeight = FontWeight.Bold)
                }
                OutlinedTextField(value = generated.privateKey, onValueChange = {}, readOnly = true, modifier = Modifier.fillMaxWidth().height(150.dp), textStyle = TextStyle(fontFamily = FontFamily.Monospace, fontSize = 10.sp))
                Button(onClick = { copySensitiveClipboard(context, clipboardScope, "OmniTerm private key", generated.privateKey) }) {
                    Text(stringResource(if (generated.onSecurityKey) R.string.copy_key_file else R.string.copy_private_key))
                }

                Text(stringResource(R.string.public_key), fontWeight = FontWeight.Bold)
                CopyableKeyText(generated.publicKey, R.string.copy_public_key, "authKeys.generated.copyPublic", copyToClipboard)

                Text(stringResource(R.string.install_on_your_server), fontWeight = FontWeight.Bold)
                Text(
                    stringResource(R.string.the_server_only_accepts_this_key),
                    fontSize = 12.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                val installCmd = "mkdir -p ~/.ssh && chmod 700 ~/.ssh && " +
                    "echo '${generated.publicKey.trim()}' >> ~/.ssh/authorized_keys && chmod 600 ~/.ssh/authorized_keys"
                CopyableKeyText(installCmd, R.string.copy_install_command, "authKeys.generated.copyInstall", copyToClipboard)
                Text(stringResource(R.string.from_a_computer_with_ssh_installed),
                    fontSize = 11.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        },
        confirmButton = {
            Button(onClick = onDismiss, modifier = Modifier.testTag("authKeys.generated.done")) { Text(stringResource(R.string.done)) }
        },
        dismissButton = {
            TextButton(
                onClick = {
                    onDismiss()
                    viewModel.openKeyInstall(keyAlias = generated.alias)
                },
                modifier = Modifier.testTag("authKeys.generated.install"),
            ) { Text(stringResource(R.string.key_install_on_hosts)) }
        },
    )
}

/** Text to read here and copy with the button inside its field. */
@Composable
private fun CopyableKeyText(text: String, @StringRes copyLabel: Int, tag: String, onCopy: (String) -> Unit) {
    OutlinedTextField(
        value = text,
        onValueChange = {},
        readOnly = true,
        modifier = Modifier.fillMaxWidth().height(100.dp),
        textStyle = TextStyle(fontFamily = FontFamily.Monospace, fontSize = 10.sp),
        trailingIcon = {
            IconButton(onClick = { onCopy(text) }, modifier = Modifier.testTag(tag)) {
                Icon(Icons.Filled.ContentCopy, contentDescription = stringResource(copyLabel))
            }
        },
    )
}
