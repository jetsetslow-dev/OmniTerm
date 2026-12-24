package com.jetsetslow.omniterm

import com.jetsetslow.omniterm.data.EndpointChecks
import com.jetsetslow.omniterm.data.HealthScoringConfig
import com.jetsetslow.omniterm.data.MetricTiers
import com.jetsetslow.omniterm.ui.AlertHealthTiers
import com.jetsetslow.omniterm.ui.MeasurementSystem
import com.jetsetslow.omniterm.ui.UiText
import com.jetsetslow.omniterm.ui.alertHealthTiers
import com.jetsetslow.omniterm.ui.alertPingCountError
import com.jetsetslow.omniterm.ui.alertTargetError
import com.jetsetslow.omniterm.ui.alertThresholdError
import com.jetsetslow.omniterm.ui.bindHostLanWarningRes
import com.jetsetslow.omniterm.ui.broadcastIpError
import com.jetsetslow.omniterm.ui.countError
import com.jetsetslow.omniterm.ui.isLoopbackBind
import com.jetsetslow.omniterm.ui.macAddressError
import com.jetsetslow.omniterm.ui.percentError
import com.jetsetslow.omniterm.ui.portError
import com.jetsetslow.omniterm.ui.secureOnError
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * These all used to parse with `toIntOrNull() ?: default`, so an empty or malformed entry saved a
 * value the user never typed. Each test pins the "refuse, don't invent" behaviour.
 */
class InputValidationTest {

    @Test
    fun `blank input is rejected rather than defaulted`() {
        assertEquals(UiText.Res(R.string.field_required_label), portError(""))
        assertEquals(UiText.Res(R.string.field_required_label), portError("   "))
        assertEquals(UiText.Res(R.string.field_required_label), countError(""))
        assertEquals(UiText.Res(R.string.field_required_label), percentError(""))
        assertEquals(UiText.Res(R.string.field_required_label), macAddressError(""))
    }

    @Test
    fun `port accepts the valid range and rejects outside it`() {
        assertNull(portError("22"))
        assertNull(portError("1"))
        assertNull(portError("65535"))
        assertNull(portError(" 8080 "))
        // 0 means "any port" to the kernel, never a user's intent here.
        assertEquals(UiText.Res(R.string.validation_range, listOf(1, 65535)), portError("0"))
        assertEquals(UiText.Res(R.string.validation_range, listOf(1, 65535)), portError("65536"))
        assertEquals(UiText.Res(R.string.validation_range, listOf(1, 65535)), portError("-1"))
        assertEquals(UiText.Res(R.string.validation_whole_number), portError("22.5"))
        assertEquals(UiText.Res(R.string.validation_whole_number), portError("abc"))
    }

    @Test
    fun `loopback bind accepts blank and loopback addresses only`() {
        val cases = listOf(
            "" to true,
            "  localhost  " to true,
            "127.0.0.0" to true,
            "127.0.0.2" to true,
            "127.255.255.255" to true,
            "::1" to true,
            "[::1]" to true,
            "0:0:0:0:0:0:0:1" to true,
            "0.0.0.0" to false,
            "192.168.1.20" to false,
            "example.com" to false,
            "::" to false,
            "2001:db8::1" to false,
        )
        for ((host, expected) in cases) {
            assertEquals(host, expected, isLoopbackBind(host))
        }
    }

    @Test
    fun `bind warning matches the forward kind`() {
        assertEquals(R.string.bind_host_lan_warning, bindHostLanWarningRes("local"))
        assertEquals(R.string.bind_host_lan_warning, bindHostLanWarningRes("dynamic"))
        assertEquals(R.string.bind_host_lan_warning_remote, bindHostLanWarningRes("remote"))
    }

    @Test
    fun `count respects its bounds`() {
        assertNull(countError("1"))
        assertNull(countError("4"))
        assertEquals(UiText.Res(R.string.validation_range, listOf(1, 9_999)), countError("0"))
        assertNull(countError("0", min = 0))
        assertEquals(UiText.Res(R.string.validation_range, listOf(1, 9)), countError("10", max = 9))
    }

    @Test
    fun `percent is capped at one hundred`() {
        assertNull(percentError("0"))
        assertNull(percentError("100"))
        assertNull(percentError("99.5"))
        assertEquals(UiText.Res(R.string.validation_hundred_or_less), percentError("101"))
        assertEquals(UiText.Res(R.string.validation_zero_or_more), percentError("-1"))
    }

    @Test
    fun `percent rejects non numeric and non finite input`() {
        assertEquals(UiText.Res(R.string.validation_number), percentError("abc"))
        assertEquals(UiText.Res(R.string.validation_number), percentError("NaN"))
        assertEquals(UiText.Res(R.string.validation_number), percentError("Infinity"))
    }

    @Test
    fun `mac address accepts colon and hyphen forms`() {
        assertNull(macAddressError("AA:BB:CC:DD:EE:FF"))
        assertNull(macAddressError("aa-bb-cc-dd-ee-ff"))
        // Mixed separators normalize to one form, so the editor and the view model agree.
        assertNull(macAddressError("AA:BB-CC:DD-EE:FF"))
        assertNull(macAddressError(" 00:11:22:33:44:55 "))
        assertEquals(UiText.Res(R.string.validation_mac_form), macAddressError("AA:BB:CC:DD:EE"))
        assertEquals(UiText.Res(R.string.validation_mac_form), macAddressError("AA:BB:CC:DD:EE:GG"))
        assertEquals(UiText.Res(R.string.validation_mac_form), macAddressError("AABBCCDDEEFF"))
        assertEquals(UiText.Res(R.string.validation_mac_form), macAddressError("zz"))
    }

    @Test
    fun `secure on accepts blank or six bytes and rejects other lengths`() {
        assertNull(secureOnError(""))
        assertNull(secureOnError("a1b2c3d4e5f6"))
        assertEquals(UiText.Res(R.string.validation_secure_on), secureOnError("a1b2"))
    }

    @Test
    fun `a wol target is a plausible broadcast ipv4 or an ipv6 unicast`() {
        assertNull(broadcastIpError("192.168.1.255"))
        assertNull(broadcastIpError(" 10.0.0.255 "))
        // A unicast quad wakes its host too (sent with SO_BROADCAST); the subnet is not
        // known here, so no true-broadcast shape is demanded.
        assertNull(broadcastIpError("192.168.1.50"))
        assertNull(broadcastIpError("255.255.255.255"))
        // IPv6 has no broadcast: the host's own unicast address is the target.
        assertNull(broadcastIpError("2001:db8::1"))
        assertNull(broadcastIpError("fe80::1"))
        assertNull(broadcastIpError("[fd00::42]"))
        assertEquals(UiText.Res(R.string.field_required_label), broadcastIpError(""))
        assertEquals(UiText.Res(R.string.validation_broadcast_target), broadcastIpError("nas.lan"))
        assertEquals(UiText.Res(R.string.validation_broadcast_target), broadcastIpError("192.168.1.300"))
        assertEquals(UiText.Res(R.string.validation_broadcast_target), broadcastIpError("192.168.1"))
        // Loopback and unspecified can never be woken from another machine.
        assertEquals(UiText.Res(R.string.validation_loopback_or_unspecified), broadcastIpError("127.0.0.1"))
        assertEquals(UiText.Res(R.string.validation_loopback_or_unspecified), broadcastIpError("127.5.0.9"))
        assertEquals(UiText.Res(R.string.validation_loopback_or_unspecified), broadcastIpError("0.0.0.0"))
        assertEquals(UiText.Res(R.string.validation_loopback_or_unspecified), broadcastIpError("::1"))
        assertEquals(UiText.Res(R.string.validation_loopback_or_unspecified), broadcastIpError("::"))
        assertEquals(UiText.Res(R.string.validation_broadcast_target), broadcastIpError("2001:db8::1::2"))
        assertEquals(UiText.Res(R.string.validation_broadcast_target), broadcastIpError("12345::1"))
    }

    @Test
    fun `alert threshold rejects empty and non numeric instead of using eighty`() {
        assertNotNull(alertThresholdError("", "CPU Usage", MeasurementSystem.Metric))
        assertNotNull(alertThresholdError("abc", "CPU Usage", MeasurementSystem.Metric))
    }

    @Test
    fun `alert threshold caps percentage metrics at one hundred`() {
        assertNull(alertThresholdError("90", "CPU Usage", MeasurementSystem.Metric))
        assertNull(alertThresholdError("100", "Memory Usage", MeasurementSystem.Metric))
        assertNotNull(alertThresholdError("101", "Disk Usage", MeasurementSystem.Metric))
        assertNotNull(alertThresholdError("-1", "CPU Usage", MeasurementSystem.Metric))
    }

    @Test
    fun `alert threshold requires positive latency`() {
        assertNull(alertThresholdError("250", "Latency", MeasurementSystem.Metric))
        assertNotNull(alertThresholdError("0", "Latency", MeasurementSystem.Metric))
        assertNull(alertThresholdError("200", "Ping", MeasurementSystem.Metric))
        assertNotNull("a ping gives up at 3 s", alertThresholdError("3000", "Ping", MeasurementSystem.Metric))
        assertNotNull(alertThresholdError("0", "DNS", MeasurementSystem.Metric))
        assertNull(alertThresholdError("14000", "URL Check", MeasurementSystem.Metric))
    }

    @Test
    fun `tls and url thresholds are days and milliseconds under the check timeout`() {
        assertNull(alertThresholdError("14", "TLS Expiry", MeasurementSystem.Metric))
        assertNotNull(alertThresholdError("0", "TLS Expiry", MeasurementSystem.Metric))
        assertNull(alertThresholdError("2000", "URL Check", MeasurementSystem.Metric))
        assertNotNull(alertThresholdError("0", "URL Check", MeasurementSystem.Metric))
        assertNotNull(alertThresholdError("15000", "URL Check", MeasurementSystem.Metric))
    }

    /** Found on the emulator (2026-11-23): after an empty count, a valid 3 still read "Pick 1 to 10". */
    @Test
    fun `a ping check takes 1 to 10 pings as typed, and says why not 0`() {
        for (good in listOf("1", "3", " 3 ", "10")) assertNull(good, alertPingCountError(EndpointChecks.PING, good))
        assertEquals(
            "A check runs by itself, so it cannot ping until stopped: pick 1 to 10.",
            alertPingCountError(EndpointChecks.PING, "0"),
        )
        for (bad in listOf("", " ", "11", "99")) assertEquals(bad, "Pick 1 to 10 pings.", alertPingCountError(EndpointChecks.PING, bad))
        assertNull("other checks take no count", alertPingCountError(EndpointChecks.TCP_PORT, ""))
    }

    @Test
    fun `a url check needs an address and a typed address needs exactly one host`() {
        assertNotNull(alertTargetError("URL Check", "", listOf(3)))
        assertNotNull(alertTargetError("URL Check", "ftp://example.com", listOf(3)))
        assertNull(alertTargetError("URL Check", "example.com/health", listOf(3)))
        assertNotNull(alertTargetError("URL Check", "https://example.com", listOf(0)))
        assertNotNull(alertTargetError("URL Check", "https://example.com", listOf(3, 4)))
        // A blank TLS target checks each host's own address, so any hosts will do.
        assertNull(alertTargetError("TLS Expiry", "", listOf(0)))
        assertNull(alertTargetError("TLS Expiry", "example.com:8443", listOf(3)))
        assertNotNull(alertTargetError("TLS Expiry", "example.com:8443", listOf(0)))
        assertNotNull(alertTargetError("TLS Expiry", "example.com:99999", listOf(3)))
        // A bare port or DNS name is checked on each host's own address, so it suits "All hosts".
        assertNull(alertTargetError("TCP Port", "22", listOf(0)))
        assertNull(alertTargetError("TCP Port", "db.lan:5432", listOf(3)))
        assertNotNull(alertTargetError("TCP Port", "db.lan:5432", listOf(3, 4)))
        assertNotNull("a TCP check needs a port", alertTargetError("TCP Port", "", listOf(3)))
        assertNotNull(alertTargetError("TCP Port", "db.lan", listOf(3)))
        assertNotNull(alertTargetError("TCP Port", "70000", listOf(0)))
        assertNull(alertTargetError("DNS", "nas.lan", listOf(0)))
        assertNull(alertTargetError("DNS", "nas.lan@192.168.1.1", listOf(3)))
        assertNotNull(alertTargetError("DNS", "nas.lan@192.168.1.1", listOf(0)))
        assertNotNull(alertTargetError("DNS", "", listOf(3)))
        assertNull(alertTargetError("Ping", "", listOf(0)))
        assertNull(alertTargetError("Ping", "192.168.1.10", listOf(3)))
        assertNotNull(alertTargetError("Ping", "192.168.1.10", listOf(0)))
        assertNotNull("never an option", alertTargetError("Ping", "-f", listOf(3)))
        assertNull(alertTargetError("CPU Usage", "ignored", listOf(0)))
    }

    @Test
    fun `percentage cap is not unit converted`() {
        // A percentage is unitless: switching to Imperial must not change its bounds.
        assertNull(alertThresholdError("100", "CPU Usage", MeasurementSystem.Imperial))
        assertNotNull(alertThresholdError("101", "CPU Usage", MeasurementSystem.Imperial))
    }

    @Test
    fun `temperature bound honours the measurement system`() {
        // Ordinary values are fine in whichever unit is displayed.
        assertNull(alertThresholdError("80", "Temperature", MeasurementSystem.Metric))
        assertNull(alertThresholdError("176", "Temperature", MeasurementSystem.Imperial))

        // Absolute zero is -273.15C == -459.67F: the floor must hold in both units.
        assertNotNull(alertThresholdError("-300", "Temperature", MeasurementSystem.Metric))
        assertNotNull(alertThresholdError("-460", "Temperature", MeasurementSystem.Imperial))

        // -300F is about -184C, which is absurd but physically valid, so it is not rejected here.
        assertNull(alertThresholdError("-300", "Temperature", MeasurementSystem.Imperial))
    }

    @Test
    fun `temperature error messages do not leak the wrong unit`() {
        // Imperial 80F is ~26.7C: valid, so no message at all.
        assertEquals(null, alertThresholdError("80", "Temperature", MeasurementSystem.Imperial))
    }

    @Test
    fun `health tiers beside an alert threshold come from the edited health config`() {
        // The built-in CPU tiers: amber at the high tier, red at the critical one.
        assertEquals(
            AlertHealthTiers("75%", "90%"),
            alertHealthTiers("CPU Usage", HealthScoringConfig.DEFAULT, MeasurementSystem.Metric),
        )

        val edited = HealthScoringConfig(
            cpu = MetricTiers(55f, 70f, 85f, 5, 15, 30),
            mem = MetricTiers(60.5f, 71f, 82f, 5, 12, 25),
            disk = MetricTiers(65f, 76f, 87f, 10, 25, 30),
            latency = MetricTiers(40f, 90f, 180f, 3, 7, 15),
        )
        val cases = listOf(
            Triple("CPU Usage", "70%", "85%"),
            Triple("Memory Usage", "71%", "82%"),
            Triple("Disk Usage", "76%", "87%"),
            Triple("Latency", "90ms", "180ms"),
        )
        for ((metric, amber, red) in cases) {
            assertEquals(metric, AlertHealthTiers(amber, red), alertHealthTiers(metric, edited, MeasurementSystem.Metric))
        }
        // Temperature, the endpoint checks and the host checks are not part of the health score.
        for (metric in listOf("Temperature", "Ping", "URL Check", "Host Offline")) {
            assertNull(metric, alertHealthTiers(metric, edited, MeasurementSystem.Metric))
        }
    }
}
