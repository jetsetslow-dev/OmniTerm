package com.jetsetslow.omniterm.text

import androidx.compose.ui.platform.LocalResources
import android.content.res.Resources
import androidx.compose.runtime.Composable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.ui.res.pluralStringResource as androidPlural
import androidx.compose.ui.res.stringResource as androidString

@Composable
@ReadOnlyComposable
actual fun stringResource(id: Int, vararg formatArgs: Any): String =
    if (formatArgs.isEmpty()) androidString(id) else androidString(id, *formatArgs)

@Composable
@ReadOnlyComposable
actual fun pluralStringResource(id: Int, count: Int, vararg formatArgs: Any): String =
    if (formatArgs.isEmpty()) androidPlural(id, count) else androidPlural(id, count, *formatArgs)

/** These resources' texts, for shared code. */
class ResourceTexts(private val resources: Resources) : Texts {
    override fun getString(id: Int, vararg formatArgs: Any): String =
        if (formatArgs.isEmpty()) resources.getString(id) else resources.getString(id, *formatArgs)

    override fun getQuantityString(id: Int, quantity: Int, vararg formatArgs: Any): String =
        if (formatArgs.isEmpty()) resources.getQuantityString(id, quantity) else resources.getQuantityString(id, quantity, *formatArgs)
}

@Composable
@ReadOnlyComposable
actual fun currentTexts(): Texts = ResourceTexts(LocalResources.current)
