package com.jetsetslow.omniterm

import com.jetsetslow.omniterm.data.SecretCipher
import com.jetsetslow.omniterm.data.SecretText
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Saved secrets keep their stored form, and nothing falls back to plain text. */
class SecretTextTest {
    /** Turns the bytes around behind a mark, so a value it did not seal is refused like a real cipher does. */
    private class Reversing(var usable: Boolean = true) : SecretCipher {
        override fun seal(plain: ByteArray) = if (usable) byteArrayOf(MARK) + plain.reversedArray() else null
        override fun unseal(sealed: ByteArray) =
            if (usable && sealed.firstOrNull() == MARK) sealed.drop(1).reversed().toByteArray() else null
    }

    private val cipher = Reversing()
    private val secrets = SecretText(cipher)

    @Test fun aSecretComesBackAndItsStoredFormIsMarked() {
        val stored = secrets.encrypt("pä ss\n1")!!
        assertTrue(stored.startsWith("enc:v1:"))
        assertTrue(secrets.isEncrypted(stored))
        assertFalse("ss" in stored.removePrefix("enc:v1:"))
        assertEquals("pä ss\n1", secrets.decrypt(stored))
    }

    @Test fun nothingAndAlreadySealedValuesStayAsTheyAre() {
        assertNull(secrets.encrypt(null))
        assertEquals("", secrets.encrypt(""))
        assertNull(secrets.decrypt(null))
        assertEquals("", secrets.decrypt(""))
        val stored = secrets.encrypt("x")
        assertEquals(stored, secrets.encrypt(stored))
    }

    @Test fun aValueThatCannotBeOpenedIsNullNotItsText() {
        assertNull(secrets.decrypt("plain"))
        assertNull(secrets.decrypt("enc:v1:not base64!"))
        assertNull(secrets.decrypt("enc:v1:"))
        assertNull(secrets.decrypt("enc:v1:AAAA"))
    }

    @Test fun withoutAUsableKeyNothingIsStoredInPlainText() {
        val stored = secrets.encrypt("x")
        cipher.usable = false
        assertFailsWith<IllegalStateException> { secrets.encrypt("y") }
        assertNull(secrets.decrypt(stored))
    }

    private companion object {
        const val MARK: Byte = 7
    }
}
