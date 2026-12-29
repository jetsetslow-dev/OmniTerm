package com.jetsetslow.omniterm.data

import kotlin.io.encoding.Base64

/** Seals and opens bytes with a key only this device has. */
interface SecretCipher {
    /** Null when the key cannot be used now, e.g. before the first unlock after a restart. */
    fun seal(plain: ByteArray): ByteArray?

    /** Null when the key cannot be used now, or did not seal these bytes. */
    fun unseal(sealed: ByteArray): ByteArray?
}

/**
 * Saved passwords and keys as text for the database: `enc:v1:` and the sealed bytes in Base64, the
 * same form as Android's SecretStore. A sealed value opens only on the device that wrote it; a
 * backup carries the plain secrets under the backup's own password.
 */
class SecretText(private val cipher: SecretCipher) : SavedSecrets {
    override fun isEncrypted(value: String?): Boolean = value?.startsWith(PREFIX) == true

    /** Throws rather than hand back the plain text when it cannot be sealed. */
    override fun encrypt(value: String?): String? {
        if (value.isNullOrEmpty() || isEncrypted(value)) return value
        val sealed = checkNotNull(cipher.seal(value.encodeToByteArray())) { "The key for saved secrets cannot be used right now" }
        return PREFIX + Base64.encode(sealed)
    }

    /** Null when the value is not sealed or cannot be opened; it is never returned as it stands. */
    override fun decrypt(value: String?): String? {
        if (value.isNullOrEmpty()) return value
        if (!isEncrypted(value)) return null
        val sealed = try {
            Base64.decode(value.removePrefix(PREFIX))
        } catch (_: IllegalArgumentException) {
            return null
        }
        return cipher.unseal(sealed)?.decodeToString()
    }

    private companion object {
        const val PREFIX = "enc:v1:"
    }
}
