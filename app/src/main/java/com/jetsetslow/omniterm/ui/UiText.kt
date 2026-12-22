package com.jetsetslow.omniterm.ui

import android.content.Context
import androidx.annotation.PluralsRes
import androidx.annotation.StringRes
import androidx.compose.runtime.Composable
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource

/**
 * A user-visible text held unresolved until it is shown: a string resource with its format
 * arguments, a plural resource with its count, or a value that is already data (a host name, a
 * time) and never a sentence.
 *
 * Arguments may themselves be [UiText], so one sentence can embed another ("SSH port: Required")
 * while every part stays translated by the resource that owns it.
 */
sealed interface UiText {
    data class Res(@StringRes val id: Int, val args: List<Any> = emptyList()) : UiText

    /** [count] picks the plural form and is the resource's %1$d; [args] are %2$s onward. */
    data class Plural(@PluralsRes val id: Int, val count: Int, val args: List<Any> = emptyList()) : UiText

    data class Raw(val text: String) : UiText
}

@Composable
fun UiText.resolve(): String = when (this) {
    is UiText.Res -> stringResource(id, *args.map { it.resolved() }.toTypedArray())
    is UiText.Plural -> pluralStringResource(id, count, count, *args.map { it.resolved() }.toTypedArray())
    is UiText.Raw -> text
}

@Composable
private fun Any.resolved(): Any = if (this is UiText) resolve() else this

fun UiText.resolve(context: Context): String = when (this) {
    is UiText.Res -> context.getString(id, *args.map { it.resolved(context) }.toTypedArray())
    is UiText.Plural -> context.resources.getQuantityString(id, count, count, *args.map { it.resolved(context) }.toTypedArray())
    is UiText.Raw -> text
}

private fun Any.resolved(context: Context): Any = if (this is UiText) resolve(context) else this
