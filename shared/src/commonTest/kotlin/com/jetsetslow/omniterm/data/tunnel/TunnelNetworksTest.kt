package com.jetsetslow.omniterm.data.tunnel

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The home Wi-Fi networks, where no tunnel is needed: only a network the user named, spelled exactly,
 * sends hosts direct, and a name Android gave once is kept for that connection only.
 */
class TunnelNetworksTest {
    @Test
    fun namesAreKeptAsSpelledOnceEachAndWithinTheLimits() {
        val stored = TunnelNetworks.stored(listOf("Home", "Café 5G, upstairs", "Home", "", " Guest ", "line\nbreak", "x".repeat(33)))
        assertEquals(listOf("Home", "Café 5G, upstairs", " Guest ", "linebreak"), TunnelNetworks.names(stored))
        assertEquals(emptyList<String>(), TunnelNetworks.names(""))
        val merged = (1..120).map { "net$it" }
        assertEquals(merged, TunnelNetworks.names(TunnelNetworks.stored(merged)), "a list merged from many tunnels loses no name")
        assertFalse(TunnelNetworks.tooLong("x".repeat(32)), "32 bytes is the longest a name can be")
        assertTrue(TunnelNetworks.tooLong("é".repeat(17)), "counted in bytes, as the network does")
    }

    @Test
    fun onlyANamedWifiSpelledExactlyGoesDirect() {
        val stored = TunnelNetworks.stored(listOf("Home", "Office"))
        assertTrue(TunnelNetworks.goesDirect(stored, "Home"))
        assertTrue(TunnelNetworks.goesDirect(stored, "Office"))
        assertFalse(TunnelNetworks.goesDirect(stored, "Cafe"), "another network")
        assertFalse(TunnelNetworks.goesDirect(stored, "home"), "a Wi-Fi name is case-sensitive")
        assertFalse(TunnelNetworks.goesDirect(stored, "Hom"), "part of a name is not the name")
        assertFalse(TunnelNetworks.goesDirect(stored, null), "not on Wi-Fi, or Android did not say which")
        assertFalse(TunnelNetworks.goesDirect("", "Home"), "with no name on the list, tunnels are always used")
    }

    @Test
    fun androidsSpellingOfANameIsReadAsTheUserSeesIt() {
        assertEquals("Home", WifiMemory.clean("\"Home\""))
        assertEquals("say \"hi\"", WifiMemory.clean("\"say \"hi\"\""))
        assertEquals("486f6d65", WifiMemory.clean("486f6d65"), "a name that is not text stays as its hex digits")
        assertNull(WifiMemory.clean("<unknown ssid>"))
        assertNull(WifiMemory.clean("\"\""))
        assertNull(WifiMemory.clean(""))
        assertNull(WifiMemory.clean(null))
    }

    @Test
    fun aNameGivenOnceIsKeptForThatConnectionAndNoOther() {
        val memory = WifiMemory()
        assertNull(memory.name(boot = 7, connection = 100, reported = "<unknown ssid>"), "never told: not known")
        assertEquals("Home", memory.name(7, 100, "\"Home\""))
        assertEquals("Home", memory.name(7, 100, "<unknown ssid>"), "withheld in the background: the same connection is still Home")
        assertEquals("Home", memory.name(7, 100, null))
        assertNull(memory.name(7, 101, "<unknown ssid>"), "the phone joined another Wi-Fi")
        assertNull(memory.name(8, 100, "<unknown ssid>"), "the phone restarted: its count of connections began again")
        assertEquals("Cafe", memory.name(7, 101, "\"Cafe\""))
        assertNull(memory.name(7, 100, "<unknown ssid>"), "the earlier connection is forgotten once another was named")
        assertEquals(WifiMemory.Seen(7, 101, "Cafe"), memory.seen)
    }

    @Test
    fun aKeptNameSurvivesTheAppBeingStartedAgain() {
        val restarted = WifiMemory(WifiMemory.Seen(boot = 7, connection = 100, name = "Home"))
        assertEquals("Home", restarted.name(7, 100, "<unknown ssid>"))
        assertNull(restarted.name(7, 102, "<unknown ssid>"))
    }
}
