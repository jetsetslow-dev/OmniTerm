package com.jetsetslow.omniterm.text

import androidx.compose.runtime.Composable
import androidx.compose.runtime.ReadOnlyComposable

/**
 * One of the app's texts by its [TextIds] id, filled in like Android's function of this name. The texts are
 * in one place for both apps, Android's `strings.xml`: Android reads them as its own resources, iOS
 * from [BundledTexts], which the build makes from that file.
 */
@Composable
@ReadOnlyComposable
expect fun stringResource(id: Int, vararg formatArgs: Any): String

/** The form of a counted text that fits [count]. */
@Composable
@ReadOnlyComposable
expect fun pluralStringResource(id: Int, count: Int, vararg formatArgs: Any): String

/** The texts for code outside a composable, a click handler say, with the names Android's `Resources` has for them. */
interface Texts {
    fun getString(id: Int, vararg formatArgs: Any): String
    fun getQuantityString(id: Int, quantity: Int, vararg formatArgs: Any): String
}

/** [Texts] as the screen has them now: read afresh on each composition, so a change of language is followed. */
@Composable
@ReadOnlyComposable
expect fun currentTexts(): Texts

private val placeholder = Regex("%(?:(\\d+)\\$)?([sd%])")

/**
 * [text] with its `%s`, `%d`, `%1$s` and `%%` filled in as Android's `getString` does it. The build
 * refuses a text with any other placeholder.
 */
fun fillIn(text: String, vararg args: Any): String {
    var next = 0
    return placeholder.replace(text) { match ->
        val (position, kind) = match.destructured
        if (kind == "%") "%" else args[if (position.isEmpty()) next++ else position.toInt() - 1].toString()
    }
}
