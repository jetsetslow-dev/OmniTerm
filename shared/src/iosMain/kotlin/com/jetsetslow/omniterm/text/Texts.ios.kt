package com.jetsetslow.omniterm.text

import androidx.compose.runtime.Composable
import androidx.compose.runtime.ReadOnlyComposable

/** A text without values is taken as it stands, like Android's: a `%%` in it stays. */
internal fun textOf(id: Int, vararg formatArgs: Any): String =
    BundledTexts.strings[id].let { if (formatArgs.isEmpty()) it else fillIn(it, *formatArgs) }

/** The texts are English: one, or any other number. */
internal fun countedTextOf(id: Int, count: Int, vararg formatArgs: Any): String =
    BundledTexts.plurals[id].let { (one, other) -> if (count == 1) one else other }
        .let { if (formatArgs.isEmpty()) it else fillIn(it, *formatArgs) }

@Composable
@ReadOnlyComposable
actual fun stringResource(id: Int, vararg formatArgs: Any): String = textOf(id, *formatArgs)

@Composable
@ReadOnlyComposable
actual fun pluralStringResource(id: Int, count: Int, vararg formatArgs: Any): String =
    countedTextOf(id, count, *formatArgs)

/** The app's texts, for shared code. */
object CarriedTexts : Texts {
    override fun getString(id: Int, vararg formatArgs: Any): String = textOf(id, *formatArgs)
    override fun getQuantityString(id: Int, quantity: Int, vararg formatArgs: Any): String = countedTextOf(id, quantity, *formatArgs)
}

@Composable
@ReadOnlyComposable
actual fun currentTexts(): Texts = CarriedTexts
