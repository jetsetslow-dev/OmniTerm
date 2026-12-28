package com.jetsetslow.omniterm

import com.jetsetslow.omniterm.data.SnmpDevices
import com.jetsetslow.omniterm.data.SnmpValue
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SnmpDevicesHelpersTest {
    @Test
    fun upsMibDetectionAcceptsAnyPresentSignButNotMissingOrApcOnlyAnswers() {
        val battery = "1.3.6.1.2.1.33.1.2.1.0"
        val source = "1.3.6.1.2.1.33.1.4.1.0"
        val charge = "1.3.6.1.2.1.33.1.2.4.0"
        val apcStatus = "1.3.6.1.4.1.318.1.1.1.4.1.1.0"

        for (oid in listOf(battery, source, charge)) {
            assertTrue(oid, SnmpDevices.answersUpsMib(mapOf(oid to SnmpValue.Integer(2))))
        }
        assertTrue(
            SnmpDevices.answersUpsMib(
                mapOf(battery to SnmpValue.Missing, source to SnmpValue.Missing, charge to SnmpValue.Integer(100)),
            ),
        )
        assertFalse(SnmpDevices.answersUpsMib(emptyMap()))
        assertFalse(
            SnmpDevices.answersUpsMib(
                mapOf(battery to SnmpValue.Missing, source to SnmpValue.Missing, charge to SnmpValue.Missing),
            ),
        )
        assertFalse(SnmpDevices.answersUpsMib(mapOf(apcStatus to SnmpValue.Integer(3))))
    }

    @Test
    fun everyUsmReportOidAndAnUnknownOidHaveAnExactReason() {
        val expected = linkedMapOf(
            "1.3.6.1.6.3.15.1.1.1.0" to "the device does not allow that security level for this user",
            "1.3.6.1.6.3.15.1.1.2.0" to "the device's clock window refused the request; try again",
            "1.3.6.1.6.3.15.1.1.3.0" to "the device does not know this SNMPv3 user",
            "1.3.6.1.6.3.15.1.1.4.0" to "the device's engine ID could not be learnt",
            "1.3.6.1.6.3.15.1.1.5.0" to "the device refused the authentication password or protocol",
            "1.3.6.1.6.3.15.1.1.6.0" to
                "the device could not decrypt the request: check the privacy password and protocol",
        )

        for ((oid, reason) in expected) {
            assertEquals(oid, reason, SnmpDevices.reportReason(oid))
        }
        assertEquals("the device refused the request (1.2.3)", SnmpDevices.reportReason("1.2.3"))
        assertEquals("the device refused the request (null)", SnmpDevices.reportReason(null))
    }

    @Test
    fun nonTextOctetsShowAsTwoDigitHexBytes() {
        val bytes = byteArrayOf(0x00, 0x0f, 0x80.toByte(), 0xff.toByte())
        val snapshot = SnmpDevices.snapshot(0L, mapOf(SnmpDevices.SYS_NAME to SnmpValue.Text(bytes)), emptyMap())
        assertEquals("00:0f:80:ff", snapshot.name)
    }

    @Test
    fun noAnswerNamesTheCredentialKindForEachSnmpVersion() {
        assertEquals(
            "no answer within 3 s: check the address, port, community and that UDP reaches it",
            SnmpDevices.noAnswer(SnmpDevices.Access("device", version = 2)),
        )
        assertEquals(
            "no answer within 3 s: check the address, port, user and passwords and that UDP reaches it",
            SnmpDevices.noAnswer(SnmpDevices.Access("device", version = 3)),
        )
    }
}
