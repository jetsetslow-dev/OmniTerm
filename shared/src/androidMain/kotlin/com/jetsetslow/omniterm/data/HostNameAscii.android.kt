package com.jetsetslow.omniterm.data

import java.net.IDN

internal actual fun asciiHostName(name: String): String? = runCatching { IDN.toASCII(name) }.getOrNull()
