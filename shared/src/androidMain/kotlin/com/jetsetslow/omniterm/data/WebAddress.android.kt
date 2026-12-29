package com.jetsetslow.omniterm.data

import java.net.URI
import java.net.URISyntaxException

internal actual fun uriParts(text: String): UriParts? {
    val uri = try {
        URI(text)
    } catch (_: URISyntaxException) {
        return null
    }
    return UriParts(uri.scheme, uri.host, uri.port, uri.authority)
}
