package com.jetsetslow.omniterm

import com.jetsetslow.omniterm.ui.HostEditorTab
import com.jetsetslow.omniterm.ui.UiText
import com.jetsetslow.omniterm.ui.hostDraftProblems
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The host editor's save check: a named proxy must be complete, and hosts carry no whitespace. */
class HostDraftCheckTest {

    private fun problems(
        name: String = "Fixture",
        host: String = "host.invalid",
        port: String = "22",
        user: String = "fixture",
        authType: String = "password",
        profileId: Int? = null,
        keyAlias: String = "",
        proxyType: String = "none",
        proxyHost: String = "",
        proxyPort: String = "",
    ) = hostDraftProblems(name, host, port, user, authType, profileId, keyAlias, proxyType, proxyHost, proxyPort)

    @Test
    fun `a plain valid draft has no problems`() {
        assertEquals(emptyList<Any>(), problems())
    }

    @Test
    fun `a proxy with a host and a valid port passes`() {
        assertEquals(
            emptyList<Any>(),
            problems(proxyType = "ssh", proxyHost = "bastion.invalid", proxyPort = "2200"),
        )
        assertEquals(
            emptyList<Any>(),
            problems(proxyType = "socks5", proxyHost = "proxy.invalid", proxyPort = "1080"),
        )
    }

    @Test
    fun `a proxy with a blank host is refused on the Advanced tab and stops the test`() {
        val found = problems(proxyType = "ssh", proxyHost = "", proxyPort = "22")
        assertEquals(listOf(UiText.Res(R.string.host_draft_proxy_host_required)), found.map { it.message })
        assertEquals(HostEditorTab.Advanced, found.single().tab)
        assertTrue(found.single().stopsTest)
    }

    @Test
    fun `a proxy with a blank port is refused`() {
        val found = problems(proxyType = "http", proxyHost = "proxy.invalid", proxyPort = "")
        assertEquals(
            listOf(UiText.Res(R.string.host_draft_proxy_port, listOf(UiText.Res(R.string.field_required_label)))),
            found.map { it.message },
        )
        assertEquals(HostEditorTab.Advanced, found.single().tab)
        assertTrue(found.single().stopsTest)
    }

    @Test
    fun `a proxy port of 0 or above 65535 is refused`() {
        assertEquals(
            listOf(UiText.Res(R.string.host_draft_proxy_port, listOf(UiText.Res(R.string.validation_range, listOf(1, 65535))))),
            problems(proxyType = "ssh", proxyHost = "bastion.invalid", proxyPort = "0").map { it.message },
        )
        assertEquals(
            listOf(UiText.Res(R.string.host_draft_proxy_port, listOf(UiText.Res(R.string.validation_range, listOf(1, 65535))))),
            problems(proxyType = "ssh", proxyHost = "bastion.invalid", proxyPort = "65536").map { it.message },
        )
    }

    @Test
    fun `a host containing whitespace is refused and stops the test`() {
        val found = problems(host = "my host.invalid")
        assertEquals(listOf(UiText.Res(R.string.host_draft_host_whitespace)), found.map { it.message })
        assertEquals(HostEditorTab.Connection, found.single().tab)
        assertTrue(found.single().stopsTest)
    }

    @Test
    fun `a proxy host containing whitespace is refused`() {
        val found = problems(proxyType = "ssh", proxyHost = "jump host.invalid", proxyPort = "22")
        assertEquals(listOf(UiText.Res(R.string.host_draft_proxy_host_whitespace)), found.map { it.message })
        assertEquals(HostEditorTab.Advanced, found.single().tab)
        assertTrue(found.single().stopsTest)
    }

    @Test
    fun `blank name or host keeps the existing required problem`() {
        val found = problems(name = "", host = "")
        assertEquals(listOf(UiText.Res(R.string.host_draft_name_and_host)), found.map { it.message })
        assertEquals(HostEditorTab.Connection, found.single().tab)
        assertTrue(found.single().stopsTest)
    }

    @Test
    fun `proxy fields left over while no proxy is used do not block the draft`() {
        assertEquals(
            emptyList<Any>(),
            problems(proxyType = "none", proxyHost = "", proxyPort = "99999"),
        )
    }
}
