package com.jetsetslow.omniterm.data

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

internal object SecretStore : SavedSecrets {
    private const val ANDROID_KEYSTORE = "AndroidKeyStore"
    private const val KEY_ALIAS = "omniterm_local_secret_key"
    private const val TRANSFORMATION = "AES/GCM/NoPadding"
    private const val PREFIX = "enc:v1:"
    private const val GCM_TAG_BITS = 128
    private const val IV_BYTES = 12

    override fun isEncrypted(value: String?): Boolean = value?.startsWith(PREFIX) == true

    override fun encrypt(value: String?): String? {
        if (value == null || value.isEmpty() || isEncrypted(value)) return value
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, getOrCreateKey())
        val iv = cipher.iv
        require(iv.size == IV_BYTES)
        val ciphertext = cipher.doFinal(value.toByteArray(Charsets.UTF_8))
        val payload = ByteArray(iv.size + ciphertext.size)
        System.arraycopy(iv, 0, payload, 0, iv.size)
        System.arraycopy(ciphertext, 0, payload, iv.size, ciphertext.size)
        return PREFIX + Base64.encodeToString(payload, Base64.NO_WRAP)
    }

    override fun decrypt(value: String?): String? {
        if (value == null || value.isEmpty()) return value
        if (!isEncrypted(value)) return null
        val payload = runCatching { Base64.decode(value.removePrefix(PREFIX), Base64.NO_WRAP) }.getOrNull()
            ?: return logDecryptFailure(IllegalArgumentException("bad base64"))
        if (payload.size <= IV_BYTES) return logDecryptFailure(IllegalArgumentException("short payload"))
        val iv = payload.copyOfRange(0, IV_BYTES)
        val ciphertext = payload.copyOfRange(IV_BYTES, payload.size)
        fun attempt(key: SecretKey): String {
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(GCM_TAG_BITS, iv))
            return String(cipher.doFinal(ciphertext), Charsets.UTF_8)
        }
        // The key is cached across calls; if a cached copy will not decrypt (the Keystore key was
        // rotated or invalidated under it), drop it, refetch once and retry before giving up.
        return runCatching { attempt(getOrCreateKey()) }
            .recoverCatching {
                cachedKey = null
                attempt(getOrCreateKey())
            }
            .fold({ it }, { logDecryptFailure(it) })
    }

    private fun logDecryptFailure(cause: Throwable): String? {
        // A value tagged with our PREFIX failed to decrypt — corrupted ciphertext or a rotated/
        // lost Keystore key. Log the cause (never the secret) so silent empty values are
        // diagnosable; callers keep their existing null fallback contract.
        android.util.Log.w("SecretStore", "Failed to decrypt stored secret: ${cause.javaClass.simpleName}")
        return null
    }

    /** The Keystore key, cached: loading the KeyStore on every decrypt is needless IPC. */
    @Volatile
    private var cachedKey: SecretKey? = null

    private fun getOrCreateKey(): SecretKey {
        cachedKey?.let { return it }
        return synchronized(this) {
            cachedKey ?: loadOrCreateKey().also { cachedKey = it }
        }
    }

    private fun loadOrCreateKey(): SecretKey {
        val keyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
        (keyStore.getKey(KEY_ALIAS, null) as? SecretKey)?.let { return it }

        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE)
        val spec = KeyGenParameterSpec.Builder(
            KEY_ALIAS,
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
        )
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setRandomizedEncryptionRequired(true)
            .build()
        generator.init(spec)
        return generator.generateKey()
    }
}
