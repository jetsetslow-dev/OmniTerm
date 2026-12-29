package com.jetsetslow.omniterm.data

import java.net.IDN
import java.text.Normalizer
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals

/** [plainAsciiHostName], the iOS code, against the JDK's IDN. */
class HostNameAsciiTest {

    private fun plain(name: String) = plainAsciiHostName(name) { Normalizer.normalize(it, Normalizer.Form.NFKC) }

    private fun assertLikeIdn(name: String) =
        assertEquals(runCatching { IDN.toASCII(name) }.getOrNull(), plain(name), "for <$name>")

    @Test
    fun writtenNamesMatchIdn() {
        assertEquals("xn--bcher-kva.de", plain("bücher.de"))
        listOf(
            "plain", "PLAIN", "Mixed.Case", "A-B.C-D", "xn--already-ascii.test", "trailing.dot.", "bücher.de.",
            "Bücher.DE", "ÜBER", "naïve", "café.example", "cafe\u0301.example", "a.bücher.c", "例え.jp", "例え\u3002jp",
            "العربية", "straße.de", "ΣΊΣΥΦΟΣ.gr", "σίσυφος.gr", "ａｂｃ.de", "ﬁsch.de",
            "xn--bü.de", "a..ü", "ü" + "a".repeat(80), "a".repeat(63) + ".ü", "a".repeat(64) + ".ü",
        ).forEach(::assertLikeIdn)
        // IDN stops at the letters of Unicode 3.2 and refuses these; the name is registered all the same.
        assertEquals("xn--e28h.ws", plain("\ud83d\ude00.ws"))
    }

    @Test
    fun randomNamesMatchIdn() {
        val letters = "abzABZ019-.äöüßÄÖÜéèñçøåæžšđłąęабвгдеЖЯαβγδωΩ日本語中文例え한국어"
        val random = Random(3492)
        repeat(50_000) {
            val name = String(CharArray(random.nextInt(1, 20)) { letters[random.nextInt(letters.length)] })
            if (name != ".") assertLikeIdn(name)
        }
    }
}
