package com.jetsetslow.omniterm.data.telnet

/**
 * A growing row of bytes, as the JVM's ByteArrayOutputStream, which shared code does not have: the
 * telnet codec's output and the replies to send back.
 */
class TelnetBuffer {
    private var bytes = ByteArray(64)
    private var count = 0

    fun write(value: Int) {
        makeRoom(1)
        bytes[count++] = value.toByte()
    }

    fun write(values: ByteArray) {
        makeRoom(values.size)
        values.copyInto(bytes, count)
        count += values.size
    }

    fun reset() {
        count = 0
    }

    fun size(): Int = count

    fun toByteArray(): ByteArray = bytes.copyOf(count)

    private fun makeRoom(more: Int) {
        if (count + more > bytes.size) bytes = bytes.copyOf(maxOf(bytes.size * 2, count + more))
    }
}
