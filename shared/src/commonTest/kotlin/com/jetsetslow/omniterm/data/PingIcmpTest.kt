package com.jetsetslow.omniterm.data

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class PingIcmpTest {
    @Test
    fun buildsIpv4EchoRequestAndReadsReply() {
        val request = icmpEchoRequest(isIpv6 = false, identifier = 0x1234, sequence = 7, payload = ByteArray(4) { 1 })
        assertEquals(8, request[0].toInt() and 0xFF)
        assertEquals(0, request[1].toInt() and 0xFF)
        assertEquals(0x12, request[4].toInt() and 0xFF)
        assertEquals(0x34, request[5].toInt() and 0xFF)
        assertEquals(0, request[6].toInt() and 0xFF)
        assertEquals(7, request[7].toInt() and 0xFF)
        assertEquals(0, icmpChecksum(request))

        val reply = request.copyOf()
        reply[0] = 0.toByte()
        reply[2] = 0.toByte()
        reply[3] = 0.toByte()
        val sum = icmpChecksum(reply)
        reply[2] = ((sum ushr 8) and 0xFF).toByte()
        reply[3] = (sum and 0xFF).toByte()

        val message = readIcmpMessage(reply, isIpv6 = false)
        assertEquals(IcmpMessage.EchoReply(IcmpEcho(0x1234, 7), ttl = null, icmpBytes = 12), message)
    }

    @Test
    fun readsIpv4ReplyWithIpHeader() {
        val icmp = byteArrayOf(
            0, 0, 0, 0,
            0x02, 0x34, 0x00, 0x01,
            9, 8, 7, 6,
        )
        val sum = icmpChecksum(icmp)
        icmp[2] = ((sum ushr 8) and 0xFF).toByte()
        icmp[3] = (sum and 0xFF).toByte()
        val ip = byteArrayOf(
            0x45, 0, 0, 32,
            0, 0, 0, 0,
            64, 1, 0, 0,
            127, 0, 0, 1,
            127, 0, 0, 1,
        )
        val packet = ip + icmp
        val message = readIcmpMessage(packet, isIpv6 = false)
        assertEquals(IcmpMessage.EchoReply(IcmpEcho(0x0234, 1), ttl = 64, icmpBytes = icmp.size), message)
    }

    @Test
    fun readsTimeExceededAndUnreachableWithInnerEcho() {
        val innerRequest = icmpEchoRequest(isIpv6 = false, identifier = 0x0A0B, sequence = 9, payload = ByteArray(8) { 2 })
        val innerIp = byteArrayOf(
            0x45, 0, 0, 28,
            0, 0, 0, 0,
            1, 1, 0, 0,
            10, 0, 0, 1,
            10, 0, 0, 2,
        )
        val timeExceeded = ByteArray(8) + innerIp + innerRequest.copyOf(8)
        timeExceeded[0] = 11.toByte()
        timeExceeded[1] = 0.toByte()
        val teSum = icmpChecksum(timeExceeded)
        timeExceeded[2] = ((teSum ushr 8) and 0xFF).toByte()
        timeExceeded[3] = (teSum and 0xFF).toByte()
        assertEquals(
            IcmpMessage.TimeExceeded(IcmpEcho(0x0A0B, 9)),
            readIcmpMessage(timeExceeded, isIpv6 = false),
        )

        val unreachable = timeExceeded.copyOf()
        unreachable[0] = 3.toByte()
        unreachable[2] = 0.toByte()
        unreachable[3] = 0.toByte()
        val unSum = icmpChecksum(unreachable)
        unreachable[2] = ((unSum ushr 8) and 0xFF).toByte()
        unreachable[3] = (unSum and 0xFF).toByte()
        assertEquals(
            IcmpMessage.DestinationUnreachable(IcmpEcho(0x0A0B, 9)),
            readIcmpMessage(unreachable, isIpv6 = false),
        )
    }

    @Test
    fun readsIpv4ReplyTtlAndIcmpSize() {
        val icmp = byteArrayOf(
            0, 0, 0, 0,
            0x02, 0x34, 0x00, 0x01,
            9, 8, 7, 6,
        )
        val sum = icmpChecksum(icmp)
        icmp[2] = ((sum ushr 8) and 0xFF).toByte()
        icmp[3] = (sum and 0xFF).toByte()
        val ip = byteArrayOf(
            0x45, 0, 0, 32,
            0, 0, 0, 0,
            64, 1, 0, 0,
            127, 0, 0, 1,
            127, 0, 0, 1,
        )
        val packet = ip + icmp
        val message = readIcmpMessage(packet, isIpv6 = false) as IcmpMessage.EchoReply
        assertEquals(64, message.ttl)
        assertEquals(icmp.size, message.icmpBytes)
    }

    @Test
    fun readsIpv6EchoReply() {
        val request = icmpEchoRequest(isIpv6 = true, identifier = 0x00AA, sequence = 3, payload = ByteArray(0))
        request[0] = 129.toByte()
        request[2] = 0.toByte()
        request[3] = 0.toByte()
        val sum = icmpChecksum(request)
        request[2] = ((sum ushr 8) and 0xFF).toByte()
        request[3] = (sum and 0xFF).toByte()
        assertEquals(IcmpMessage.EchoReply(IcmpEcho(0x00AA, 3), ttl = null, icmpBytes = 8), readIcmpMessage(request, isIpv6 = true))
    }

    @Test
    fun brokenOrShortPacketsReturnNull() {
        assertNull(readIcmpMessage(byteArrayOf(1, 2, 3), isIpv6 = false))
        assertNull(readIcmpMessage(byteArrayOf(), isIpv6 = true))
        val shortReply = byteArrayOf(0, 0, 0, 0, 0, 1)
        assertNull(readIcmpMessage(shortReply, isIpv6 = false))
    }

    @Test
    fun mapsReplyToPingEvent() {
        val message = IcmpMessage.EchoReply(IcmpEcho(0x1234, 7), ttl = 52, icmpBytes = 40)
        val event = pingEventFor(message, identifier = 0x1234, sequence = 7, sender = "203.0.113.1", elapsedMs = 12.5f)
        assertEquals(PingEvent.Reply(7, "203.0.113.1", 12.5f, ttl = 52, bytes = 40), event)
    }

    @Test
    fun ignoresReplyWithWrongIdentifier() {
        val message = IcmpMessage.EchoReply(IcmpEcho(0x1234, 7), ttl = 52, icmpBytes = 40)
        assertNull(pingEventFor(message, identifier = 0x9999, sequence = 7, sender = "203.0.113.1", elapsedMs = 1f))
    }

    @Test
    fun ignoresReplyWithWrongSequence() {
        val message = IcmpMessage.EchoReply(IcmpEcho(0x1234, 7), ttl = 52, icmpBytes = 40)
        assertNull(pingEventFor(message, identifier = 0x1234, sequence = 8, sender = "203.0.113.1", elapsedMs = 1f))
    }

    @Test
    fun mapsReplyWhenSequenceWraps16Bits() {
        val message = IcmpMessage.EchoReply(IcmpEcho(0x1234, 3), ttl = 52, icmpBytes = 40)
        val event = pingEventFor(message, identifier = 0x1234, sequence = 65536 + 3, sender = "203.0.113.1", elapsedMs = 1f)
        assertEquals(PingEvent.Reply(65536 + 3, "203.0.113.1", 1f, ttl = 52, bytes = 40), event)
    }

    @Test
    fun mapsTimeExceededFromRouter() {
        val message = IcmpMessage.TimeExceeded(IcmpEcho(0x1234, 2))
        val event = pingEventFor(message, identifier = 0x1234, sequence = 2, sender = "198.51.100.1", elapsedMs = 30f)
        assertEquals(PingEvent.Expired(2, "198.51.100.1"), event)
    }

    @Test
    fun mapsUnreachableFromRouter() {
        val message = IcmpMessage.DestinationUnreachable(IcmpEcho(0x1234, 2))
        val event = pingEventFor(message, identifier = 0x1234, sequence = 2, sender = "198.51.100.1", elapsedMs = 30f)
        assertEquals(PingEvent.Lost(2, "Destination unreachable from 198.51.100.1"), event)
    }
}
