package com.jetsetslow.omniterm.data

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class SnmpDevicesTest {
    @Test
    fun nonPrintableOctetStringRendersAsTwoDigitHex() {
        val snapshot = SnmpDevices.snapshot(
            at = 0L,
            system = mapOf("1.3.6.1.2.1.1.5.0" to SnmpValue.Text(byteArrayOf(0x00, 0x0f, 0x80.toByte(), 0xff.toByte()))),
            columns = emptyMap(),
        )
        assertThat(snapshot.name).isEqualTo("00:0f:80:ff")
    }
}
