package com.jetsetslow.omniterm.data.tunnel

import com.jetsetslow.omniterm.data.tunnel.RouteChanges.Moved
import org.junit.Assert.assertEquals
import org.junit.Test

/** The home Wi-Fi list is every tunnel's: a change of network, or of the list, moves the hosts of all of them or of none. */
class RouteChangesTest {
    private val tunnels = listOf(3, 8, 9)
    private val all = tunnels.toSet()
    private val list = TunnelNetworks.stored(listOf("Home", "Office"))

    @Test
    fun joiningOrLeavingAHomeWifiMovesTheHostsOfEveryTunnel() {
        assertEquals(Moved(direct = all), RouteChanges.onNetwork(tunnels, list, was = null, now = "Home"))
        assertEquals(Moved(tunnelled = all), RouteChanges.onNetwork(tunnels, list, was = "Office", now = "Cafe"))
        assertEquals("a Wi-Fi without a known name is not home", Moved(tunnelled = all), RouteChanges.onNetwork(tunnels, list, was = "Home", now = null))
        assertEquals("from one home Wi-Fi to another", Moved(), RouteChanges.onNetwork(tunnels, list, was = "Home", now = "Office"))
        assertEquals("from one other network to another", Moved(), RouteChanges.onNetwork(tunnels, list, was = "Cafe", now = null))
        assertEquals("no list, no change", Moved(), RouteChanges.onNetwork(tunnels, "", was = null, now = "Home"))
    }

    @Test
    fun namingOrNoLongerNamingTheWifiThePhoneIsOnMovesTheHostsOfEveryTunnel() {
        assertEquals(Moved(direct = all), RouteChanges.onListSaved(tunnels, before = "", after = list, wifi = "Home"))
        assertEquals(Moved(tunnelled = all), RouteChanges.onListSaved(tunnels, before = list, after = "Office", wifi = "Home"))
        assertEquals("another name", Moved(), RouteChanges.onListSaved(tunnels, before = "Home", after = list, wifi = "Home"))
        assertEquals("the phone is elsewhere", Moved(), RouteChanges.onListSaved(tunnels, before = "", after = list, wifi = "Cafe"))
        assertEquals("the phone's Wi-Fi is not known", Moved(), RouteChanges.onListSaved(tunnels, before = "", after = list, wifi = null))
    }
}
