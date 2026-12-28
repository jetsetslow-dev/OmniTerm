package com.jetsetslow.omniterm.data

/**
 * A standard DNS query for [target]'s records of [type], recursion desired, with query [id].
 * Callers pick a random id, so a reply to someone else's query cannot be taken for theirs.
 */
fun serializeDnsQuery(target: String, type: Int, id: Int): ByteArray {
    val out = ArrayList<Byte>(32)
    fun writeShort(value: Int) {
        out.add((value shr 8 and 0xFF).toByte())
        out.add((value and 0xFF).toByte())
    }
    writeShort(id)
    writeShort(0x0100)
    writeShort(1)
    writeShort(0)
    writeShort(0)
    writeShort(0)
    for (part in target.trim().trimEnd('.').split(".")) {
        require(part.length <= 63) { "DNS label too long" }
        out.add(part.length.toByte())
        var i = 0
        while (i < part.length) {
            val c = part[i].code
            when {
                c <= 0x7F -> {
                    out.add(c.toByte())
                    i++
                }
                c in 0xD800..0xDBFF && i + 1 < part.length && part[i + 1].code in 0xDC00..0xDFFF -> {
                    out.add('?'.code.toByte())
                    i += 2
                }
                else -> {
                    out.add('?'.code.toByte())
                    i++
                }
            }
        }
    }
    out.add(0)
    writeShort(type)
    writeShort(1)
    return out.toByteArray()
}
