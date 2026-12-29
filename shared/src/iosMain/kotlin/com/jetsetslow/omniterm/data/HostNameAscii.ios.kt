package com.jetsetslow.omniterm.data

import platform.Foundation.NSString
import platform.Foundation.precomposedStringWithCompatibilityMapping

internal actual fun asciiHostName(name: String): String? = plainAsciiHostName(name) { text ->
    @Suppress("CAST_NEVER_SUCCEEDS") // A Kotlin string is an NSString at run time.
    (text as NSString).precomposedStringWithCompatibilityMapping
}
