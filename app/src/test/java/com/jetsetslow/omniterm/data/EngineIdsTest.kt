package com.jetsetslow.omniterm.data

import com.google.common.truth.Truth.assertThat
import org.junit.Test

/** SNMP engine IDs as RFC 3411 lays them out: who made the agent and how the rest is built. */
class EngineIdsTest {
    private fun bytes(hex: String) = hex.chunked(2).map { it.toInt(16).toByte() }.toByteArray()

    @Test
    fun netSnmpsOwnFormatNamesNetSnmp() {
        // What net-snmp makes by default: enterprise 8072, format 128 (its own), random and time.
        val id = EngineIds.parse(bytes("80001f8880a1b2c3d4e5f60708"))!!
        assertThat(id.enterprise).isEqualTo(8072L)
        assertThat(id.maker).isEqualTo("Net-SNMP")
        assertThat(id.madeBy).isEqualTo("Net-SNMP (enterprise 8072)")
        assertThat(id.format).isEqualTo("maker's own")
        assertThat(id.hex).isEqualTo("80001f8880a1b2c3d4e5f60708")
        assertThat(id.detail).isEqualTo("a1b2c3d4e5f60708")
    }

    @Test
    fun aMacIpOrTextEngineIdShowsWhatItHolds() {
        val mac = EngineIds.parse(bytes("800000090300163e1a2b3c"))!!
        assertThat(mac.madeBy).isEqualTo("Cisco (enterprise 9)")
        assertThat(mac.format).isEqualTo("MAC address")
        assertThat(mac.detail).isEqualTo("00:16:3E:1A:2B:3C")
        val ip = EngineIds.parse(bytes("8000114d01c0a80101"))!!
        assertThat(ip.madeBy).isEqualTo("enterprise 4429")
        assertThat(ip.format).isEqualTo("IPv4 address")
        assertThat(ip.detail).isEqualTo("192.168.1.1")
        val text = EngineIds.parse(bytes("80003a8c04") + "rack-ups".toByteArray())!!
        assertThat(text.maker).isEqualTo("MikroTik")
        assertThat(text.format).isEqualTo("text")
        assertThat(text.detail).isEqualTo("rack-ups")
    }

    @Test
    fun theOlderRfc1910LayoutAndWhatIsNoEngineId() {
        val old = EngineIds.parse(bytes("0000013e0102030405060708"))!!
        assertThat(old.madeBy).isEqualTo("APC (enterprise 318)")
        assertThat(old.format).isEqualTo("RFC 1910")
        assertThat(EngineIds.parse(bytes("0000013e01"))).isNull()
        assertThat(EngineIds.parse(bytes("80001f88"))).isNull()
        assertThat(EngineIds.parse(ByteArray(33) { 0x80.toByte() })).isNull()
    }
}
