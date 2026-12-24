package com.jetsetslow.omniterm

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.jetsetslow.omniterm.ui.UiText
import com.jetsetslow.omniterm.ui.broadcastIpError
import com.jetsetslow.omniterm.ui.countError
import com.jetsetslow.omniterm.ui.cronSummary
import com.jetsetslow.omniterm.ui.hostDraftProblems
import com.jetsetslow.omniterm.ui.macAddressError
import com.jetsetslow.omniterm.ui.percentError
import com.jetsetslow.omniterm.ui.portError
import com.jetsetslow.omniterm.ui.resolve
import com.jetsetslow.omniterm.ui.secureOnError
import com.jetsetslow.omniterm.ui.wolTargetError
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Every UiText a validator can produce must resolve against the real resources. The plain JVM
 * tests pin the ids and args; this one pins that the resources they name exist and that each
 * resource's format arguments match what the message carries (a missing one throws here, not on
 * a phone).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class UiTextResolutionTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()

    private fun assertResolves(text: UiText?, expected: String? = null) {
        val resolved = checkNotNull(text) { "expected a UiText" }.resolve(context)
        assertFalse("unfilled format placeholder in \"$resolved\"", resolved.contains("%"))
        expected?.let { assertEquals(it, resolved) }
    }

    @Test
    fun inputValidationMessagesResolve() {
        listOf(
            portError(""), portError("abc"), portError("0"),
            countError(""), countError("abc"), countError("0"), countError("10", max = 9),
            percentError(""), percentError("abc"), percentError("-1"), percentError("101"),
            macAddressError(""), macAddressError("zz"),
            broadcastIpError(""), broadcastIpError("nas.lan"), broadcastIpError("127.0.0.1"),
            secureOnError("a1b2"),
        ).forEach { assertResolves(it) }
        assertResolves(portError("0"), "Must be 1-65535")
        assertResolves(countError("10", max = 9), "Must be 1-9")
        assertResolves(broadcastIpError("nas.lan"), "Use a broadcast IPv4 address like 192.168.1.255, or the host's IPv6 address")
        assertResolves(wolTargetError("pc", "00:11:22:33:44:55", "192.168.1.255", 9, "a1b2"), "SecureOn password must be 6 bytes (12 hex digits), or blank.")
    }

    @Test
    fun wolTargetMessagesResolve() {
        listOf(
            wolTargetError("", "00:11:22:33:44:55", "192.168.1.255", 9, ""),
            wolTargetError("pc", "bad", "192.168.1.255", 9, ""),
            wolTargetError("pc", "00:11:22:33:44:55", "nas.lan", 9, ""),
            wolTargetError("pc", "00:11:22:33:44:55", "192.168.1.255", 0, ""),
            wolTargetError("pc", "00:11:22:33:44:55", "192.168.1.255", 9, "a1b2"),
        ).forEach { assertResolves(it) }
    }

    @Test
    fun hostDraftMessagesResolve() {
        val drafts = listOf(
            hostDraftProblems("", "", "22", "user", "password", null, "", "none", "", ""),
            hostDraftProblems("n", "my host", "22", "user", "password", null, "", "none", "", ""),
            hostDraftProblems("n", "host", "", "user", "password", null, "", "none", "", ""),
            hostDraftProblems("n", "host", "0", "user", "password", null, "", "none", "", ""),
            hostDraftProblems("n", "host", "22", "", "password", null, "", "none", "", ""),
            hostDraftProblems("n", "host", "22", "user", "profile", null, "", "none", "", ""),
            hostDraftProblems("n", "host", "22", "user", "key", null, "", "none", "", ""),
            hostDraftProblems("n", "host", "22", "user", "password", null, "", "ssh", "", "22"),
            hostDraftProblems("n", "host", "22", "user", "password", null, "", "ssh", "jump host", "22"),
            hostDraftProblems("n", "host", "22", "user", "password", null, "", "ssh", "jump", ""),
        )
        drafts.flatten().forEach { assertResolves(it.message) }
        assertResolves(drafts[2].single().message, "SSH port: Required")
        assertResolves(drafts[3].single().message, "SSH port: Must be 1-65535")
        assertResolves(drafts[7].single().message, "Proxy host is required.")
    }

    @Test
    fun cronSummariesResolve() {
        listOf(
            "0 * * * *", "0 2 * * *", "0 2 1 * *",
            "0 2 * * 0", "0 2 * * 1", "0 2 * * 2", "0 2 * * 3", "0 2 * * 4",
            "0 2 * * 5", "0 2 * * 6", "0 2 * * 7", "0 2 * * 1-5", "0 2 * * 6,0",
            "0 2 * * 0,6", "0 2 * * 9",
            "*/5 * * * *", "*/1 * * * *", "* * * * *", "30 * * * *", "0 */6 * * *", "0 */1 * * *",
            "@reboot", "@yearly", "@annually", "@monthly", "@weekly", "@daily", "@midnight", "@hourly",
            "0 0 1,15 */2 3", "gibberish", "0 2 * *",
        ).forEach { assertResolves(cronSummary(it)) }
        assertResolves(cronSummary("*/5 * * * *"), "Every 5 minutes")
        assertResolves(cronSummary("0 2 * * 0"), "Every Sunday at 02:00")
        assertResolves(cronSummary("0 2 1 * *"), "Monthly on day 1 at 02:00")
        assertResolves(cronSummary("30 * * * *"), "Every hour at 30 past")
        assertResolves(cronSummary("0 */6 * * *"), "Every 6 hours, at 00 past")
        assertResolves(cronSummary("30 7 * * 1-5"), "Every weekday at 07:30")
        assertResolves(cronSummary("@reboot"), "At every boot")
        assertResolves(cronSummary("@daily"), "Every day at 00:00")
        assertResolves(cronSummary("@hourly"), "Every hour")
    }
}
