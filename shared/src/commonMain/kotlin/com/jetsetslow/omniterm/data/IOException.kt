package com.jetsetslow.omniterm.data

/** A connection, file or device that failed: java.io.IOException itself on Android, so every catch of that one takes it. */
expect open class IOException : Exception {
    constructor()
    constructor(message: String?)
    constructor(message: String?, cause: Throwable?)
}
