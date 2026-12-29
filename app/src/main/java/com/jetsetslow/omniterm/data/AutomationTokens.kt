package com.jetsetslow.omniterm.data

import android.util.Base64
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Locale

/** Makes the tokens of [Automation]'s grants, and the hash that is kept of them. */
object AutomationTokens {
    private const val TOKEN_BYTES = 16

    /** A new token: [Automation.TOKEN_PREFIX] and 128 random bits, URL-safe so it survives being typed into another app. */
    fun newToken(random: SecureRandom = SecureRandom()): String {
        val bytes = ByteArray(TOKEN_BYTES).also(random::nextBytes)
        return Automation.TOKEN_PREFIX + Base64.encodeToString(bytes, Base64.URL_SAFE or Base64.NO_PADDING or Base64.NO_WRAP)
    }

    /** What is stored for [token]: its SHA-256, lower-case hex. */
    fun hash(token: String): String =
        MessageDigest.getInstance("SHA-256").digest(token.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(Locale.ROOT, it) }
}
