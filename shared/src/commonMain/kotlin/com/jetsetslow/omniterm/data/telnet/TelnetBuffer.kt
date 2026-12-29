package com.jetsetslow.omniterm.data.telnet

/**
 * A growable byte buffer: bytes are appended with [write], and [toByteArray] reads them all
 * out. The telnet codec's collected output and the replies to send back are this, instead of the
 * JVM's ByteArrayOutputStream.
 */
class TelnetBuffer {
    private val bytes = ArrayList<Byte>()

    fun write(value: Int) {
        bytes.add(value.toByte())
    }

    fun write(values: ByteArray) {
        for (b in values) bytes.add(b)
    }

    fun reset() {
        bytes.clear()
    }

    fun size(): Int = bytes.size

    fun toByteArray(): ByteArray = bytes.toByteArray()
}
