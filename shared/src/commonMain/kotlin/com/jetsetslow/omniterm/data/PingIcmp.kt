package com.jetsetslow.omniterm.data

data class IcmpEcho(val identifier: Int, val sequence: Int)

sealed interface IcmpMessage {
    data class EchoReply(val echo: IcmpEcho, val ttl: Int? = null, val icmpBytes: Int? = null) : IcmpMessage
    data class TimeExceeded(val echo: IcmpEcho?) : IcmpMessage
    data class DestinationUnreachable(val echo: IcmpEcho?) : IcmpMessage
}

fun icmpChecksum(data: ByteArray, offset: Int = 0, length: Int = data.size - offset): Int {
    var sum = 0L
    var i = offset
    val end = offset + length
    while (i + 1 < end) {
        sum += ((data[i].toInt() and 0xFF) shl 8) or (data[i + 1].toInt() and 0xFF)
        i += 2
    }
    if (i < end) {
        sum += (data[i].toInt() and 0xFF) shl 8
    }
    while ((sum ushr 16) != 0L) {
        sum = (sum and 0xFFFF) + (sum ushr 16)
    }
    return (sum.inv() and 0xFFFF).toInt()
}

fun icmpEchoRequest(isIpv6: Boolean, identifier: Int, sequence: Int, payload: ByteArray = ByteArray(32)): ByteArray {
    val type = if (isIpv6) 128 else 8
    val out = ByteArray(8 + payload.size)
    out[0] = type.toByte()
    out[1] = 0
    out[4] = ((identifier ushr 8) and 0xFF).toByte()
    out[5] = (identifier and 0xFF).toByte()
    out[6] = ((sequence ushr 8) and 0xFF).toByte()
    out[7] = (sequence and 0xFF).toByte()
    payload.copyInto(out, 8)
    val sum = icmpChecksum(out)
    out[2] = ((sum ushr 8) and 0xFF).toByte()
    out[3] = (sum and 0xFF).toByte()
    return out
}

fun readIcmpMessage(bytes: ByteArray, isIpv6: Boolean): IcmpMessage? {
    if (bytes.isEmpty()) return null
    var offset = 0
    var ttl: Int? = null
    if (!isIpv6) {
        val b0 = bytes[0].toInt() and 0xFF
        val version = b0 ushr 4
        val ihl = (b0 and 0x0F) * 4
        if (version == 4 && ihl >= 20 && bytes.size >= ihl + 8) {
            ttl = bytes[8].toInt() and 0xFF
            offset = ihl
        }
    }
    if (bytes.size - offset < 8) return null
    val type = bytes[offset].toInt() and 0xFF
    val icmpBytes = bytes.size - offset
    return when {
        !isIpv6 && type == 0 -> IcmpMessage.EchoReply(readEcho(bytes, offset) ?: return null, ttl, icmpBytes)
        isIpv6 && type == 129 -> IcmpMessage.EchoReply(readEcho(bytes, offset) ?: return null, ttl, icmpBytes)
        !isIpv6 && type == 11 -> IcmpMessage.TimeExceeded(readInnerEcho(bytes, offset + 8, false))
        !isIpv6 && type == 3 -> IcmpMessage.DestinationUnreachable(readInnerEcho(bytes, offset + 8, false))
        isIpv6 && type == 3 -> IcmpMessage.TimeExceeded(readInnerEcho(bytes, offset + 8, true))
        isIpv6 && type == 1 -> IcmpMessage.DestinationUnreachable(readInnerEcho(bytes, offset + 8, true))
        else -> null
    }
}

private fun readEcho(bytes: ByteArray, offset: Int): IcmpEcho? {
    val id = readU16(bytes, offset + 4) ?: return null
    val seq = readU16(bytes, offset + 6) ?: return null
    return IcmpEcho(id, seq)
}

private fun readInnerEcho(bytes: ByteArray, offset: Int, isIpv6: Boolean): IcmpEcho? {
    var inner = offset
    if (!isIpv6) {
        if (bytes.size - inner < 20) return null
        val b0 = bytes[inner].toInt() and 0xFF
        val ihl = (b0 and 0x0F) * 4
        if ((b0 ushr 4) != 4 || ihl < 20 || bytes.size - inner < ihl + 8) return null
        inner += ihl
    } else {
        if (bytes.size - inner < 48) return null
        inner += 40
    }
    if (bytes.size - inner < 8) return null
    val type = bytes[inner].toInt() and 0xFF
    val echoRequest = if (isIpv6) 128 else 8
    if (type != echoRequest) return null
    return readEcho(bytes, inner)
}

fun pingEventFor(
    message: IcmpMessage,
    identifier: Int,
    sequence: Int,
    sender: String,
    elapsedMs: Float,
): PingEvent? {
    val wireSeq = sequence and 0xFFFF
    return when (message) {
        is IcmpMessage.EchoReply -> {
            if (message.echo.identifier == identifier && message.echo.sequence == wireSeq) {
                PingEvent.Reply(sequence, sender, elapsedMs, ttl = message.ttl, bytes = message.icmpBytes)
            } else {
                null
            }
        }
        is IcmpMessage.TimeExceeded -> {
            val echo = message.echo ?: return null
            if (echo.identifier == identifier && echo.sequence == wireSeq) {
                PingEvent.Expired(sequence, sender)
            } else {
                null
            }
        }
        is IcmpMessage.DestinationUnreachable -> {
            val echo = message.echo ?: return null
            if (echo.identifier == identifier && echo.sequence == wireSeq) {
                PingEvent.Lost(sequence, "Destination unreachable from $sender")
            } else {
                null
            }
        }
    }
}

private fun readU16(bytes: ByteArray, offset: Int): Int? {
    if (offset + 1 >= bytes.size) return null
    return ((bytes[offset].toInt() and 0xFF) shl 8) or (bytes[offset + 1].toInt() and 0xFF)
}
