package com.jetsetslow.omniterm.ui

/**
 * Best-effort reverse resolution of a LAN IPv4 address to a host name.
 *
 * The host scan used to call [InetAddress.getCanonicalHostName] and nothing else, which is why names
 * were missing for most devices: that is a plain reverse-DNS (PTR) lookup, and the overwhelming
 * majority of consumer routers serve no PTR records for their DHCP clients. Devices on a home or
 * office LAN publish their names over mDNS (Apple, avahi/Linux, printers, most IoT) or NetBIOS
 * (Windows, Samba, NAS appliances) instead, so those are queried as fallbacks.
 *
 * The wire encoding/decoding lives here as pure functions over byte arrays so it can be unit-tested
 * without a network; [LanHostnameResolver] does the socket I/O.
 */
object LanHostnameWire {

    const val TYPE_PTR = 12
    const val TYPE_NBSTAT = 0x21
    const val CLASS_IN = 1

    /**
     * A DNS PTR query for `d.c.b.a.in-addr.arpa`. Used for mDNS (multicast 224.0.0.251:5353), where
     * the top bit of QCLASS asks responders to reply unicast so a plain [DatagramSocket] hears it.
     * Returns null when [ip] is not a dotted-quad IPv4 literal.
     */
    fun buildReversePtrQuery(ip: String, transactionId: Int, unicastResponse: Boolean = true): ByteArray? {
        val octets = ip.split('.')
        if (octets.size != 4) return null
        val values = octets.map { it.toIntOrNull() ?: return null }
        if (values.any { it !in 0..255 }) return null

        val labels = listOf(values[3], values[2], values[1], values[0])
            .map { it.toString() } + listOf("in-addr", "arpa")

        val out = BytePacket()
        out.writeShort(transactionId)
        out.writeShort(0) // standard query, no recursion desired (mDNS ignores RD anyway)
        out.writeShort(1) // QDCOUNT
        out.writeShort(0) // ANCOUNT
        out.writeShort(0) // NSCOUNT
        out.writeShort(0) // ARCOUNT
        for (label in labels) {
            val bytes = label.asciiBytes()
            out.writeByte(bytes.size)
            out.writeBytes(bytes)
        }
        out.writeByte(0) // root label
        out.writeShort(TYPE_PTR)
        out.writeShort(if (unicastResponse) CLASS_IN or 0x8000 else CLASS_IN)
        return out.toByteArray()
    }

    /**
     * Pull the first PTR target out of a DNS response. Handles name compression, and tolerates
     * responses that echo no question (mDNS responders are allowed to omit it) by trusting the
     * header counts rather than assuming a fixed offset.
     */
    fun parsePtrAnswer(packet: ByteArray, length: Int): String? {
        if (length < 12) return null
        val cursor = Cursor(packet, length)
        cursor.pos = 4
        val questions = cursor.readShort() ?: return null
        val answers = cursor.readShort() ?: return null
        cursor.pos = 12
        repeat(questions) {
            cursor.skipName() ?: return null
            cursor.skip(4) ?: return null // QTYPE + QCLASS
        }
        repeat(answers) {
            cursor.skipName() ?: return null
            val type = cursor.readShort() ?: return null
            cursor.skip(6) ?: return null // CLASS + TTL
            val rdLength = cursor.readShort() ?: return null
            val rdStart = cursor.pos
            if (type == TYPE_PTR) {
                val name = cursor.readName()
                if (!name.isNullOrBlank()) return name
            }
            cursor.pos = rdStart + rdLength
            if (cursor.pos > length) return null
        }
        return null
    }

    /**
     * A NetBIOS node-status request ("what names does this node hold?"), sent unicast to UDP 137.
     * The queried name is the wildcard `*`, first-level-encoded as NetBIOS requires: each of the 16
     * name bytes becomes two nibble-derived ASCII characters.
     */
    fun buildNetbiosNodeStatusQuery(transactionId: Int): ByteArray {
        val out = BytePacket()
        out.writeShort(transactionId)
        out.writeShort(0) // flags: standard query, broadcast off
        out.writeShort(1) // QDCOUNT
        out.writeShort(0) // ANCOUNT
        out.writeShort(0) // NSCOUNT
        out.writeShort(0) // ARCOUNT

        val name = ByteArray(16).also { it[0] = '*'.code.toByte() } // "*" then 15 NULs
        out.writeByte(32) // encoded length
        for (b in name) {
            val value = b.toInt() and 0xFF
            out.writeByte('A'.code + (value shr 4))
            out.writeByte('A'.code + (value and 0x0F))
        }
        out.writeByte(0) // root label
        out.writeShort(TYPE_NBSTAT)
        out.writeShort(CLASS_IN)
        return out.toByteArray()
    }

    /**
     * Extract the machine name from a NetBIOS node-status response: the first UNIQUE (non-group)
     * entry of type 0x00 in the name table. Group entries are workgroup/domain names, not the host.
     */
    fun parseNetbiosNodeStatus(packet: ByteArray, length: Int): String? {
        if (length < 12) return null
        val cursor = Cursor(packet, length)
        cursor.pos = 6
        val answers = cursor.readShort() ?: return null
        if (answers < 1) return null
        cursor.pos = 12
        cursor.skipName() ?: return null // question is echoed back
        cursor.skip(4) ?: return null // QTYPE + QCLASS
        cursor.skipName() ?: return null // answer name
        val type = cursor.readShort() ?: return null
        if (type != TYPE_NBSTAT) return null
        cursor.skip(6) ?: return null // CLASS + TTL
        cursor.skip(2) ?: return null // RDLENGTH
        val nameCount = cursor.readByte() ?: return null

        repeat(nameCount) {
            val raw = cursor.readBytes(15) ?: return null
            val suffix = cursor.readByte() ?: return null
            val flags = cursor.readShort() ?: return null
            val isGroup = flags and 0x8000 != 0
            if (suffix == 0x00 && !isGroup) {
                val name = raw.asciiString().trim().trimEnd('\u0000')
                if (name.isNotBlank()) return name
            }
        }
        return null
    }

    /**
     * Reject the non-answers a resolver hands back — the IP literal itself (what the JDK returns when
     * a reverse lookup fails), the `in-addr.arpa` question echoed as its own answer, and empty
     * strings — and drop the FQDN's trailing root dot so the UI never shows `nas.local.`.
     */
    fun normalizeHostname(candidate: String?, ip: String): String {
        val name = candidate?.trim()?.trimEnd('.')?.trim() ?: return ""
        if (name.isEmpty()) return ""
        if (name.equals(ip, ignoreCase = true)) return ""
        if (name.endsWith("in-addr.arpa", ignoreCase = true)) return ""
        return name
    }

    /** Bounds-checked reader over a DNS-style message; every accessor returns null past the end. */
    private class Cursor(val buf: ByteArray, val limit: Int) {
        var pos = 0

        fun readByte(): Int? = if (pos < limit) buf[pos++].toInt() and 0xFF else null

        fun readShort(): Int? {
            val hi = readByte() ?: return null
            val lo = readByte() ?: return null
            return (hi shl 8) or lo
        }

        fun readBytes(count: Int): ByteArray? {
            if (pos + count > limit) return null
            return buf.copyOfRange(pos, pos + count).also { pos += count }
        }

        fun skip(count: Int): Unit? {
            if (pos + count > limit) return null
            pos += count
            return Unit
        }

        /** Advance past a name, following no pointers (a pointer is always the final 2 bytes). */
        fun skipName(): Unit? {
            while (true) {
                val len = readByte() ?: return null
                when {
                    len == 0 -> return Unit
                    len and 0xC0 == 0xC0 -> { readByte() ?: return null; return Unit }
                    else -> skip(len) ?: return null
                }
            }
        }

        /**
         * Read a possibly-compressed domain name. [budget] caps pointer hops so a self-referential
         * or cyclic pointer chain in a malformed/hostile response cannot spin forever.
         */
        fun readName(budget: Int = 16): String? {
            val parts = mutableListOf<String>()
            var hops = 0
            var cursor = pos
            var followed = false
            while (true) {
                if (cursor >= limit) return null
                val len = buf[cursor].toInt() and 0xFF
                when {
                    len == 0 -> {
                        if (!followed) pos = cursor + 1
                        return parts.joinToString(".").ifBlank { null }
                    }
                    len and 0xC0 == 0xC0 -> {
                        if (cursor + 1 >= limit) return null
                        if (++hops > budget) return null
                        val target = ((len and 0x3F) shl 8) or (buf[cursor + 1].toInt() and 0xFF)
                        if (!followed) pos = cursor + 2
                        followed = true
                        if (target >= limit) return null
                        cursor = target
                    }
                    else -> {
                        if (cursor + 1 + len > limit) return null
                        parts.add(buf.asciiString(cursor + 1, len))
                        cursor += 1 + len
                    }
                }
            }
        }
    }
}

private class BytePacket {
    private val out = mutableListOf<Byte>()
    fun writeByte(value: Int) { out.add(value.toByte()) }
    fun writeShort(value: Int) {
        writeByte((value ushr 8) and 0xFF)
        writeByte(value and 0xFF)
    }
    fun writeBytes(bytes: ByteArray) {
        for (b in bytes) out.add(b)
    }
    fun toByteArray(): ByteArray = out.toByteArray()
}

private fun String.asciiBytes(): ByteArray = ByteArray(length) { i ->
    val c = this[i].code
    (if (c <= 0x7F) c else '?'.code).toByte()
}

private fun ByteArray.asciiString(offset: Int = 0, length: Int = size - offset): String = buildString(length) {
    for (i in offset until offset + length) {
        val v = this@asciiString[i].toInt() and 0xFF
        append(if (v <= 0x7F) v.toChar() else '\uFFFD')
    }
}
