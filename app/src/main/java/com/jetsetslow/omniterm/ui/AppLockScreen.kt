package com.jetsetslow.omniterm.ui

import androidx.annotation.StringRes
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.jetsetslow.omniterm.R
import com.jetsetslow.omniterm.data.BiometricCryptoGate
import com.jetsetslow.omniterm.data.DeviceCredentialGate
import com.jetsetslow.omniterm.ui.theme.OmniBlackPane
import com.jetsetslow.omniterm.ui.theme.OmniFonts
import com.jetsetslow.omniterm.ui.theme.OmniTheme
import kotlinx.coroutines.launch

/** Shows the system biometric prompt as the dialog opens, when biometrics unlock the app. */
@Composable
internal fun BiometricPromptOnShow(
    viewModel: AppViewModel,
    key: Any = Unit,
    @StringRes title: Int,
    @StringRes subtitle: Int,
    onAuthenticated: () -> Unit,
    onUnavailable: () -> Unit = {},
    onError: () -> Unit = {},
) {
    val context = LocalContext.current
    SafeLaunchedEffect(key) {
        if (viewModel.useBiometrics) {
            context.getActivity()?.let { activity ->
                BiometricCryptoGate.authenticate(
                    activity = activity,
                    title = activity.getString(title),
                    subtitle = activity.getString(subtitle),
                    onAuthenticated = onAuthenticated,
                    onUnavailable = onUnavailable,
                    onError = onError,
                )
            }
        }
    }
}

/**
 * One digit-only PIN entry field with an optional error, for the PIN setup, change and reset
 * dialogs. [onValueChange] receives the filtered value (digits only, at most 8).
 */
@Composable
internal fun PinEntryField(
    value: String,
    onValueChange: (String) -> Unit,
    @StringRes label: Int,
    modifier: Modifier = Modifier,
    testTagValue: String? = null,
    isError: Boolean = false,
    errorText: String? = null,
) {
    OutlinedTextField(
        value = value,
        onValueChange = { onValueChange(it.filter(Char::isDigit).take(8)) },
        label = { Text(stringResource(label)) },
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword),
        visualTransformation = PasswordVisualTransformation(),
        isError = isError,
        supportingText = if (isError && errorText != null) {
            { Text(errorText) }
        } else {
            null
        },
        singleLine = true,
        modifier = if (testTagValue != null) modifier.testTag(testTagValue) else modifier,
    )
}

/** The app PIN field of a confirmation dialog, with why the last PIN was refused beneath it. */
@Composable
internal fun AppPinField(pin: String, onPinChange: (String) -> Unit, error: String?) {
    OmniSecretField(
        value = pin,
        onValueChange = onPinChange,
        label = { Text(stringResource(R.string.pin)) },
        keyboardType = KeyboardType.NumberPassword,
        modifier = Modifier.fillMaxWidth(),
    )
    error?.let { Text(it, color = OmniTheme.status.error, fontSize = 12.sp, modifier = Modifier.padding(top = 4.dp)) }
}

/**
 * App Lock's own check: its biometrics when they are on, or its PIN, with the PIN's attempt limits.
 * [text] says what the check is for.
 */
@Composable
internal fun AppLockAuthDialog(
    viewModel: AppViewModel,
    key: Any,
    @StringRes title: Int,
    text: String,
    @StringRes biometricTitle: Int,
    @StringRes biometricSubtitle: Int,
    onCancel: () -> Unit,
    onAuthenticated: () -> Unit,
) {
    var pin by remember(key) { mutableStateOf("") }
    var error by remember(key) { mutableStateOf<String?>(null) }
    val scope = rememberSafeCoroutineScope("AppUi")
    val unavailableText = stringResource(R.string.device_credential_unavailable)
    val failedText = stringResource(R.string.authentication_failed)
    BiometricPromptOnShow(
        viewModel, key, biometricTitle, biometricSubtitle, onAuthenticated,
        onUnavailable = { error = unavailableText },
        onError = { error = failedText },
    )
    AlertDialog(
        onDismissRequest = onCancel,
        title = { Text(stringResource(title)) },
        text = {
            // Capped and scrolling like the neighbouring dialogs: a long question at font
            // scale 2 would otherwise push the PIN field and buttons off a small screen.
            Column(Modifier.heightIn(max = 360.dp).verticalScrollWithIndicators(rememberScrollState())) {
                Text(text, fontSize = 14.sp)
                Spacer(Modifier.height(8.dp))
                AppPinField(pin, onPinChange = { pin = it; error = null }, error = error)
            }
        },
        confirmButton = {
            // The PBKDF2 verify runs off the main thread (see the ViewModel): while it runs the
            // confirm is disabled, so a double-tap cannot queue a second counted attempt.
            TextButton(
                onClick = {
                    scope.launch {
                        val err = viewModel.verifyPinForSensitiveAction(pin)
                        if (err == null) onAuthenticated() else error = err
                    }
                },
                enabled = !viewModel.pinVerificationBusy,
            ) { Text(stringResource(R.string.confirm)) }
        },
        dismissButton = { TextButton(onClick = onCancel) { Text(stringResource(R.string.cancel)) } },
    )
}

@Composable
fun PinLockGateway(viewModel: AppViewModel) {
    val context = LocalContext.current

    // Single biometric trigger reused by auto-prompt and the "Use biometrics" button.
    val triggerBiometric: () -> Unit = {
        context.getActivity()?.let { activity ->
            BiometricCryptoGate.authenticate(
                activity = activity,
                title = activity.getString(R.string.unlock_omniterm),
                subtitle = activity.getString(R.string.authenticate_to_continue),
                onAuthenticated = { viewModel.launchBiometricSuccessUnlock() },
                onUnavailable = {
                    viewModel.lockScreenError = activity.getString(R.string.device_credential_unavailable)
                },
                onError = {
                    viewModel.lockScreenError = activity.getString(R.string.authentication_failed)
                },
            )
        }
    }

    // When biometrics is the chosen method, present the system prompt automatically on entry AND on
    // every later resume. Entry alone is not enough: leaving the app while the lock screen is up
    // makes the framework cancel its prompt, but this composable is never disposed (the Activity
    // only stops), so an entry-keyed effect would not re-fire and the user came back to a bare PIN
    // screen. Re-prompting is safe against loops — BiometricCryptoGate is single-flight and a
    // user-cancelled prompt leaves the Activity resumed, so no ON_RESUME follows it.
    // An unreadable stored PIN (its Keystore key is gone) keeps App Lock on: no PIN entry can ever
    // match, so the only way forward is the phone's own screen lock, then a fresh PIN.
    var showPinReset by remember { mutableStateOf(false) }
    val triggerPinReset: () -> Unit = {
        context.getActivity()?.let { activity ->
            DeviceCredentialGate.authenticate(
                activity,
                activity.getString(R.string.reset_pin_with_screen_lock),
                activity.getString(R.string.authenticate_to_reset_pin),
                onAuthenticated = { showPinReset = true },
                onUnavailable = {
                    viewModel.lockScreenError = activity.getString(R.string.device_credential_unavailable)
                },
                onError = { message ->
                    viewModel.lockScreenError = message?.takeIf { it.isNotBlank() }
                        ?: activity.getString(R.string.authentication_failed)
                },
            )
        }
    }

    val lifecycleOwner = androidx.lifecycle.compose.LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner, viewModel.useBiometrics) {
        val observer = androidx.lifecycle.LifecycleEventObserver { _, event ->
            if (event == androidx.lifecycle.Lifecycle.Event.ON_RESUME && viewModel.useBiometrics) {
                triggerBiometric()
            }
        }
        // Registering below RESUMED replays up to the current state, so this also covers first entry.
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black)
            .imePadding(),
        contentAlignment = Alignment.Center
    ) {
        // Scrolls: with the phone sideways the keyboard leaves less than the title, PIN field and
        // Unlock need, and a fixed column squeezed Unlock, its last child, to no height at all.
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            modifier = Modifier
                .verticalScrollWithIndicators(rememberScrollState())
                .padding(24.dp)
        ) {
            Text(stringResource(R.string.omniterm),
                fontSize = 42.sp,
                fontWeight = FontWeight.Bold,
                fontFamily = OmniFonts.mono,
                color = Color.White,
                modifier = Modifier.padding(bottom = 8.dp)
            )
            Text(
                text = viewModel.lockScreenError
                    ?: if (viewModel.pinStorageUnreadable) {
                        stringResource(R.string.pin_storage_unreadable)
                    } else {
                        stringResource(R.string.enter_pin_to_unlock)
                    },
                color = if (viewModel.lockScreenError != null || viewModel.pinStorageUnreadable) {
                    OmniBlackPane.status.error
                } else {
                    OmniBlackPane.muted
                },
                fontSize = 16.sp,
                // A polite live region: a wrong-PIN error or a lockout appearing here is announced
                // by TalkBack instead of only changing colour on a screen whose focus is the PIN
                // field. Assertive would interrupt whatever the user is hearing; polite queues.
                modifier = Modifier
                    .padding(bottom = 28.dp)
                    .semantics { liveRegion = LiveRegionMode.Polite }
            )

            if (viewModel.pinStorageUnreadable) {
                if (remember { DeviceCredentialGate.isAvailable(context) }) {
                    Button(
                        onClick = triggerPinReset,
                        modifier = Modifier.fillMaxWidth(0.75f),
                    ) { Text(stringResource(R.string.reset_pin_with_screen_lock)) }
                } else {
                    Text(
                        stringResource(R.string.pin_reset_no_screen_lock),
                        color = OmniBlackPane.muted,
                        fontSize = 14.sp,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.fillMaxWidth(0.75f),
                    )
                }
            } else {
                // System keyboard PIN entry (no custom keypad).
                OmniSecretField(
                    value = viewModel.currentPinInput,
                    onValueChange = { input ->
                        viewModel.lockScreenError = null
                        viewModel.currentPinInput = input
                    },
                    filter = { input -> input.filter { it.isDigit() }.take(8) },
                    label = { Text(stringResource(R.string.pin)) },
                    keyboardType = KeyboardType.NumberPassword,
                    imeAction = androidx.compose.ui.text.input.ImeAction.Done,
                    onImeAction = { viewModel.submitPinCode() },
                    colors = omniTextFieldColors(),
                    modifier = Modifier.fillMaxWidth(0.75f),
                )

                Spacer(modifier = Modifier.height(20.dp))
                Button(
                    onClick = { viewModel.submitPinCode() },
                    enabled = viewModel.currentPinInput.isNotEmpty() && !viewModel.pinVerificationBusy,
                    colors = ButtonDefaults.buttonColors(
                        disabledContainerColor = OmniBlackPane.disabledButton,
                        disabledContentColor = OmniBlackPane.muted,
                    ),
                    modifier = Modifier.fillMaxWidth(0.75f),
                ) { Text(stringResource(R.string.unlock)) }

                if (viewModel.useBiometrics) {
                    Spacer(modifier = Modifier.height(12.dp))
                    BiometricUnlockButton(onClick = triggerBiometric)
                }
            }
        }
    }

    if (showPinReset) {
        var newPin by remember { mutableStateOf("") }
        var confirmPin by remember { mutableStateOf("") }
        val newPinValid = newPin.length in 4..8
        val pinMismatch = confirmPin.isNotEmpty() && confirmPin != newPin
        AlertDialog(
            onDismissRequest = { showPinReset = false },
            title = { Text(stringResource(R.string.reset_pin_with_screen_lock)) },
            text = {
                OverflowDialogBody(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    PinEntryField(
                        value = newPin,
                        onValueChange = { newPin = it },
                        label = R.string.pin_4_8_digits,
                        modifier = Modifier.fillMaxWidth(),
                        testTagValue = "lock.reset.newPin",
                        isError = newPin.isNotEmpty() && !newPinValid,
                        errorText = stringResource(R.string.pin_setup_error),
                    )
                    PinEntryField(
                        value = confirmPin,
                        onValueChange = { confirmPin = it },
                        label = R.string.pin_setup_confirm_label,
                        modifier = Modifier.fillMaxWidth(),
                        testTagValue = "lock.reset.confirmPin",
                        isError = pinMismatch,
                        errorText = stringResource(R.string.pin_mismatch_error),
                    )
                }
            },
            confirmButton = {
                Button(
                    enabled = newPinValid && confirmPin == newPin,
                    onClick = {
                        viewModel.launchReplaceUnreadablePin(newPin) { replaced ->
                            if (replaced) showPinReset = false
                        }
                    },
                ) { Text(stringResource(R.string.save_pin)) }
            },
            dismissButton = {
                TextButton(onClick = { showPinReset = false }) { Text(stringResource(R.string.cancel)) }
            },
        )
    }
}

/** High-contrast in-app biometric affordance; the subsequent prompt and its glyph are OS-owned. */
@Composable
fun BiometricUnlockButton(onClick: () -> Unit) {
    OutlinedButton(
        onClick = onClick,
        modifier = Modifier.heightIn(min = 48.dp),
        border = androidx.compose.foundation.BorderStroke(1.dp, OmniBlackPane.status.info),
        colors = ButtonDefaults.outlinedButtonColors(contentColor = Color.White),
    ) {
        Icon(
            Icons.Filled.Fingerprint,
            contentDescription = stringResource(R.string.use_fingerprint_to_unlock),
            tint = OmniBlackPane.status.info,
            modifier = Modifier.size(28.dp),
        )
        Spacer(modifier = Modifier.width(10.dp))
        Text(stringResource(R.string.use_biometrics), color = Color.White, fontWeight = FontWeight.SemiBold)
    }
}
