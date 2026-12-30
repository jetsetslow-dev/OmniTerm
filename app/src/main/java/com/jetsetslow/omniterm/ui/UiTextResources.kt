package com.jetsetslow.omniterm.ui

import android.content.Context

/** The text outside a composable: for a toast, a notification or the ViewModel. */
fun UiText.resolve(context: Context): String = when (this) {
    is UiText.Res -> context.getString(id, *args.map { it.resolved(context) }.toTypedArray())
    is UiText.Plural -> context.resources.getQuantityString(id, count, count, *args.map { it.resolved(context) }.toTypedArray())
    is UiText.Raw -> text
}

private fun Any.resolved(context: Context): Any = if (this is UiText) resolve(context) else this
