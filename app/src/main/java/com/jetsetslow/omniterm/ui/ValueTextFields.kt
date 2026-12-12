package com.jetsetslow.omniterm.ui

import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.InputTransformation
import androidx.compose.foundation.text.input.KeyboardActionHandler
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.TextObfuscationMode
import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import androidx.compose.material3.OutlinedSecureTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.TextFieldColors
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType

/*
 * Compose 1.13 deprecates the text fields that take a `value` and `onValueChange` with a
 * `VisualTransformation` (password masking among them), and foundation's value-based
 * `BasicTextField`: the current fields keep their text in a `TextFieldState`. Most of the app keeps
 * a field's text as a plain String in its own state or the view model, so these fields keep that
 * contract on top of a `TextFieldState`.
 */

/**
 * A [TextFieldState] that follows a caller's plain [String]: what the user types goes to
 * `onValueChange`, a value the caller sets itself (cleared after a wrong PIN, a loaded profile)
 * replaces the text, and a value the caller keeps differently from what was typed (trimmed, or
 * refused while it saves) is what shows, as with a value-based field.
 */
@Stable
internal class ValueFieldState(val state: TextFieldState, private val report: (String) -> Unit) {
    /** Hands the caller the text as it is now, before an action reads it (the keyboard's Done or Search). */
    fun flush() = report(state.text.toString())
}

@Composable
internal fun rememberValueFieldState(value: String, onValueChange: (String) -> Unit): ValueFieldState {
    val state = remember { TextFieldState(value) }
    val currentValue by rememberUpdatedState(value)
    val currentOnChange by rememberUpdatedState(onValueChange)
    // The last text handed to the caller, so its own echo of it is not taken for an outside change.
    val sent = remember { arrayOf(value) }
    val field = remember(state) {
        ValueFieldState(state) { typed ->
            if (typed != currentValue) {
                sent[0] = typed
                currentOnChange(typed)
            }
        }
    }
    SafeLaunchedEffect(state) {
        snapshotFlow { state.text.toString() }.collect { typed ->
            if (typed == currentValue) return@collect
            sent[0] = typed
            currentOnChange(typed)
            // Once the caller has recomposed, show what it kept, unless the user has typed on.
            withFrameNanos {}
            withFrameNanos {}
            val kept = currentValue
            if (kept != typed && state.text.toString() == typed) state.setTextAndPlaceCursorAtEnd(kept)
        }
    }
    SafeLaunchedEffect(value) {
        if (value != sent[0] && state.text.toString() != value) state.setTextAndPlaceCursorAtEnd(value)
        sent[0] = value
    }
    return field
}

/** Keeps only what [filter] keeps of each edit, as a caller's `onValueChange` filter did. */
@Composable
internal fun rememberFilter(filter: ((String) -> String)?): InputTransformation? {
    val current by rememberUpdatedState(filter)
    val transformation = remember {
        InputTransformation {
            val typed = asCharSequence().toString()
            val kept = current?.invoke(typed) ?: typed
            if (kept != typed) replace(0, length, kept)
        }
    }
    return if (filter == null) null else transformation
}

/**
 * The app's field for a password, PIN, token or other secret: Material's outlined secure field,
 * hidden as before (no last letter shown while typing) unless [visible], over a plain String.
 * [filter] keeps only what it returns of each edit; [onImeAction] runs on the keyboard's
 * [imeAction] with the caller already holding the text as typed.
 */
@Composable
fun OmniSecretField(
    value: String,
    onValueChange: (String) -> Unit,
    modifier: Modifier = Modifier,
    label: (@Composable () -> Unit)? = null,
    enabled: Boolean = true,
    visible: Boolean = false,
    keyboardType: KeyboardType = KeyboardType.Password,
    imeAction: ImeAction = ImeAction.Default,
    onImeAction: (() -> Unit)? = null,
    filter: ((String) -> String)? = null,
    trailingIcon: (@Composable () -> Unit)? = null,
    colors: TextFieldColors = OutlinedTextFieldDefaults.colors(),
    isError: Boolean = false,
    supportingText: (@Composable () -> Unit)? = null,
) {
    val field = rememberValueFieldState(value, onValueChange)
    val currentAction by rememberUpdatedState(onImeAction)
    OutlinedSecureTextField(
        state = field.state,
        modifier = modifier,
        enabled = enabled,
        isError = isError,
        supportingText = supportingText,
        label = label?.let { content -> { content() } },
        trailingIcon = trailingIcon,
        inputTransformation = rememberFilter(filter),
        textObfuscationMode = if (visible) TextObfuscationMode.Visible else TextObfuscationMode.Hidden,
        keyboardOptions = KeyboardOptions(keyboardType = keyboardType, imeAction = imeAction, autoCorrectEnabled = false),
        onKeyboardAction = if (onImeAction == null) null else KeyboardActionHandler {
            field.flush()
            currentAction?.invoke()
        },
        colors = colors,
    )
}

/**
 * Foundation's single-line [BasicTextField] over a plain String, for the app's bare fields (the
 * find bars, the editor's line number). [onImeAction] runs on the keyboard's action with the
 * caller already holding the text as typed.
 */
@Composable
internal fun ValueBasicTextField(
    value: String,
    onValueChange: (String) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    textStyle: TextStyle = TextStyle.Default,
    cursorBrush: Brush,
    keyboardOptions: KeyboardOptions = KeyboardOptions.Default,
    onImeAction: (() -> Unit)? = null,
    filter: ((String) -> String)? = null,
) {
    val field = rememberValueFieldState(value, onValueChange)
    val currentAction by rememberUpdatedState(onImeAction)
    BasicTextField(
        state = field.state,
        modifier = modifier,
        enabled = enabled,
        inputTransformation = rememberFilter(filter),
        textStyle = textStyle,
        keyboardOptions = keyboardOptions,
        onKeyboardAction = if (onImeAction == null) null else KeyboardActionHandler {
            field.flush()
            currentAction?.invoke()
        },
        lineLimits = TextFieldLineLimits.SingleLine,
        cursorBrush = cursorBrush,
    )
}
