package com.jetsetslow.omniterm.data

/** Passwords, keys and tokens as the database holds them: encrypted, with a key that stays on this device. */
interface SavedSecrets {
    /** Whether [value] is a stored, encrypted secret. */
    fun isEncrypted(value: String?): Boolean

    /** [value] as it is stored. Null, empty and already encrypted values stay as they are. */
    fun encrypt(value: String?): String?

    /** The secret behind a stored [value]; null when that is not encrypted or cannot be opened. */
    fun decrypt(value: String?): String?
}
