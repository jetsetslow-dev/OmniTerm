package com.jetsetslow.omniterm

import com.jetsetslow.omniterm.data.PortForwardEntity
import com.jetsetslow.omniterm.data.ServerEntity
import com.jetsetslow.omniterm.ui.tunnelEditorServerId
import org.junit.Assert.assertEquals
import org.junit.Test

/** The tunnel editor opens on the host it was asked for: an edited forward's own, else the list's. */
class PortForwardEditorPreselectTest {
    private val servers = listOf(
        ServerEntity(id = 1, name = "Alpha host", host = "alpha.invalid", username = "fixture"),
        ServerEntity(id = 2, name = "Beta host", host = "beta.invalid", username = "fixture"),
    )

    @Test
    fun anEditedForwardKeepsItsOwnHost() {
        val existing = PortForwardEntity(serverId = 2, name = "Beta forward", bindPort = 19002)
        assertEquals(2, tunnelEditorServerId(existing, preselect = 1, servers = servers))
    }

    @Test
    fun aNewForwardStartsOnTheHostTheListWasOpenedFor() {
        assertEquals(2, tunnelEditorServerId(existing = null, preselect = 2, servers = servers))
    }

    @Test
    fun withNoPreselectANewForwardStartsOnTheFirstHost() {
        assertEquals(1, tunnelEditorServerId(existing = null, preselect = null, servers = servers))
    }

    @Test
    fun withNoHostAtAllItStartsAtZero() {
        assertEquals(0, tunnelEditorServerId(existing = null, preselect = null, servers = emptyList()))
    }
}
