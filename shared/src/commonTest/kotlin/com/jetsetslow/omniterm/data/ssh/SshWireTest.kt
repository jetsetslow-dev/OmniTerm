package com.jetsetslow.omniterm.data.ssh

import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertFails
import kotlin.test.assertEquals

class SshWireTest {
    @Test
    fun base64DecodeMatchesBouncyCastleOnNamedCases() {
        // BouncyCastle accepts these; kotlin.io Base64.Default does not.
        assertContentEquals("foo".encodeToByteArray(), SshWire.decodeBase64("Z m 9 v"))
        assertContentEquals("foo".encodeToByteArray(), SshWire.decodeBase64("Zm9v\n"))
        assertContentEquals("foo".encodeToByteArray(), SshWire.decodeBase64("Zm9v\r\n"))
        assertContentEquals(byteArrayOf(101), SshWire.decodeBase64("ZZ=="))
        assertContentEquals(byteArrayOf(65), SshWire.decodeBase64("QR=="))

        // Both accept.
        assertContentEquals(byteArrayOf(), SshWire.decodeBase64(""))
        assertContentEquals("f".encodeToByteArray(), SshWire.decodeBase64("Zg=="))
        assertContentEquals("fo".encodeToByteArray(), SshWire.decodeBase64("Zm8="))
        assertContentEquals("foo".encodeToByteArray(), SshWire.decodeBase64("Zm9v"))

        // Both reject.
        assertFails { SshWire.decodeBase64("Zg=") }
        assertFails { SshWire.decodeBase64("Zg") }
        assertFails { SshWire.decodeBase64("Zm8") }
        assertFails { SshWire.decodeBase64("Zm9v=") }
        assertFails { SshWire.decodeBase64("Zm9v==") }
        assertFails { SshWire.decodeBase64("Zm9v===") }
        assertFails { SshWire.decodeBase64("QUJD!") }
        assertFails { SshWire.decodeBase64("QUJD~") }
        assertFails { SshWire.decodeBase64("QUJ@") }
    }

    @Test
    fun fingerprintAndPublicLineRoundTrip() {
        val blob = SshWriter().string("ssh-ed25519").bytes(ByteArray(32) { it.toByte() }).toByteArray()
        val line = SshWire.publicLine(blob, "test")
        assertEquals("ssh-ed25519", SshWire.algorithm(blob))
        assertEquals(blob.toList(), SshWire.publicBlob(line)?.toList())
        assertEquals("SHA256:", SshWire.fingerprint(blob).take(7))
    }

    @Test
    fun mpintTakesTwosComplementBytes() {
        val written = SshWriter().mpint(byteArrayOf(0x00, 0x80.toByte())).toByteArray()
        val reader = SshReader(written)
        val bytes = reader.bytes()
        assertContentEquals(byteArrayOf(0x00, 0x80.toByte()), bytes)
    }
}
