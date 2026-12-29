package com.jetsetslow.omniterm.data.ssh

import kotlin.io.encoding.Base64

/** Reads SSH's wire encoding (RFC 4251 §5): bytes, uint32, uint64 and length-prefixed strings. */
class SshReader(private val data: ByteArray, private var at: Int = 0) {
    val remaining: Int get() = data.size - at

    fun byte(): Int {
        need(1)
        return data[at++].toInt() and 0xff
    }

    fun uint32(): Long {
        need(4)
        var value = 0L
        repeat(4) { value = (value shl 8) or (data[at++].toLong() and 0xff) }
        return value
    }

    /** A uint64; the largest values (OpenSSH's "forever") come back negative. */
    fun uint64(): Long {
        need(8)
        var value = 0L
        repeat(8) { value = (value shl 8) or (data[at++].toLong() and 0xff) }
        return value
    }

    fun bytes(): ByteArray {
        val length = uint32()
        if (length > remaining) throw IllegalArgumentException(TRUNCATED)
        return raw(length.toInt())
    }

    fun string(): String = bytes().decodeToString()

    fun raw(count: Int): ByteArray {
        need(count)
        return data.copyOfRange(at, at + count).also { at += count }
    }

    private fun need(count: Int) {
        if (count < 0 || count > remaining) throw IllegalArgumentException(TRUNCATED)
    }

    private companion object {
        const val TRUNCATED = "The key data ends too early."
    }
}

/** Writes SSH's wire encoding; the counterpart of [SshReader]. */
class SshWriter {
    private var buf = ByteArray(256)
    private var size = 0

    private fun ensure(extra: Int) {
        val need = size + extra
        if (need <= buf.size) return
        var n = buf.size * 2
        while (n < need) n *= 2
        buf = buf.copyOf(n)
    }

    fun byte(value: Int) = apply { ensure(1); buf[size++] = (value and 0xff).toByte() }

    fun uint32(value: Long) = apply {
        ensure(4)
        for (shift in 24 downTo 0 step 8) buf[size++] = ((value shr shift).toInt() and 0xff).toByte()
    }

    fun bytes(value: ByteArray) = apply {
        uint32(value.size.toLong())
        raw(value)
    }

    fun string(value: String) = bytes(value.encodeToByteArray())

    fun mpint(value: ByteArray) = bytes(value)

    fun raw(value: ByteArray) = apply {
        ensure(value.size)
        value.copyInto(buf, size)
        size += value.size
    }

    fun toByteArray(): ByteArray = buf.copyOf(size)
}

object SshWire {
    fun sha256(data: ByteArray): ByteArray = com.jetsetslow.omniterm.data.ssh.sha256(data)

    /** OpenSSH's fingerprint of a public key blob: `SHA256:` and unpadded base64. */
    fun fingerprint(blob: ByteArray): String =
        "SHA256:" + Base64.encode(sha256(blob)).trimEnd('=')

    /** The algorithm name every key, certificate and signature blob starts with. */
    fun algorithm(blob: ByteArray): String = SshReader(blob).string()

    /** A public key line (`type base64 comment`) as its blob, or null when [line] is not one. */
    fun publicBlob(line: String): ByteArray? {
        val parts = line.trim().split(Regex("\\s+"))
        val blob = parts.getOrNull(1)?.let { runCatching { decodeBase64(it) }.getOrNull() } ?: return null
        return blob.takeIf { runCatching { algorithm(it) == parts[0] }.getOrDefault(false) }
    }

    fun publicLine(blob: ByteArray, comment: String): String =
        (algorithm(blob) + " " + Base64.encode(blob) + " " + comment).trim()

    /** Base64 as key files carry it: broken over lines, and with leftover bits in the last letter. */
    internal fun decodeBase64(text: String): ByteArray =
        Base64.decode(withoutLeftoverBits(text.filterNot { it in " \n\r\t" }))

    /** Kotlin's decoder refuses bits past the last whole byte; pasted keys that hold them stay readable. */
    private fun withoutLeftoverBits(text: String): String {
        val end = text.trimEnd('=')
        val unused = when (text.length - end.length) {
            1 -> 0b11
            2 -> 0b1111
            else -> return text
        }
        val value = end.lastOrNull()?.let(LETTERS::indexOf) ?: -1
        if (value < 0) return text
        return end.dropLast(1) + LETTERS[value and unused.inv()] + text.substring(end.length)
    }

    private const val LETTERS = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/"
}
