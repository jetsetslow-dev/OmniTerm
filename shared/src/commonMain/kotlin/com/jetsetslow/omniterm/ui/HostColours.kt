package com.jetsetslow.omniterm.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import com.jetsetslow.omniterm.data.ServerEntity
import com.jetsetslow.omniterm.ui.theme.OmniColors

/** A host's saved identity, or a stable ID-based automatic choice, in the current theme's tone. */
@Composable
fun getServerColor(server: ServerEntity): Color = getServerColor(server, MaterialTheme.colorScheme.surface)

fun getServerColor(server: ServerEntity, background: Color): Color =
    OmniColors.serverAccent(server.serverColor, server.id, background)

/**
 * The colour assigned to host [serverId] among [servers], for a card that holds only the host's id
 * (a broadcast result, a terminal session). Colouring by name ignored the colour the user picked.
 */
@Composable
fun hostAccent(servers: List<ServerEntity>, serverId: Int): Color =
    hostAccent(servers, serverId, MaterialTheme.colorScheme.surface)

fun hostAccent(servers: List<ServerEntity>, serverId: Int, background: Color): Color =
    servers.firstOrNull { it.id == serverId }?.let { getServerColor(it, background) }
        ?: OmniColors.hostColor(serverId, background)
