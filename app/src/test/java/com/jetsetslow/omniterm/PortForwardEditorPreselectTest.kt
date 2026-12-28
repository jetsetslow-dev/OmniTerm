package com.jetsetslow.omniterm

import com.jetsetslow.omniterm.data.PortForwardEntity
import com.jetsetslow.omniterm.data.ServerEntity
import com.jetsetslow.omniterm.ui.PortForwardEditDraft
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
        assertEquals(2, PortForwardEditDraft(existing, 1).serverIdState.value)
    }

    @Test
    fun aNewForwardStartsOnTheHostTheListWasOpenedFor() {
        assertEquals(2, PortForwardEditDraft(null, 2).serverIdState.value)
    }

    @Test
    fun withNoPreselectANewForwardStartsOnTheFirstHost() {
        assertEquals(1, PortForwardEditDraft(null, servers.firstOrNull()?.id ?: 0).serverIdState.value)
    }

    @Test
    fun withNoHostAtAllItStartsAtZero() {
        assertEquals(0, PortForwardEditDraft(null, emptyList<ServerEntity>().firstOrNull()?.id ?: 0).serverIdState.value)
    }
}
