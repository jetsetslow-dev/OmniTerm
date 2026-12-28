package com.jetsetslow.omniterm.ui

import android.content.Context
import android.content.Intent
import androidx.core.content.pm.ShortcutInfoCompat
import androidx.core.content.pm.ShortcutManagerCompat
import androidx.core.graphics.drawable.IconCompat
import com.jetsetslow.omniterm.MainActivity
import com.jetsetslow.omniterm.R
import com.jetsetslow.omniterm.data.NetworkShareEntity
import com.jetsetslow.omniterm.data.ServerEntity
import com.jetsetslow.omniterm.incoming.LaunchProof

object ShortcutHelper {

    private val shortcutFlags =
        Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP

    private val ownIdPrefixes = listOf("server_", "share_", "split_")

    fun serverShortcutId(serverId: Int) = "server_$serverId"
    fun shareShortcutId(shareId: Int) = "share_$shareId"

    private fun serverIntent(context: Context, serverId: Int) =
        Intent(context, MainActivity::class.java).apply {
            action = Intent.ACTION_VIEW
            LaunchProof.addTo(context, this)
            putExtra("shortcut_server_id", serverId)
            flags = shortcutFlags
        }

    private fun buildServerShortcut(context: Context, server: ServerEntity): ShortcutInfoCompat {
        val name = HostDisplay.name(server)
        return ShortcutInfoCompat.Builder(context, serverShortcutId(server.id))
            .setShortLabel(name)
            .setLongLabel("Connect to $name")
            .setIcon(IconCompat.createWithResource(context, R.drawable.ic_shortcut_terminal))
            .setIntent(serverIntent(context, server.id))
            .build()
    }

    fun pushServerShortcut(context: Context, server: ServerEntity) {
        ShortcutManagerCompat.pushDynamicShortcut(context, buildServerShortcut(context, server))
    }

    /** Offer to pin this host's shortcut to the home screen, saying so when the launcher cannot. */
    fun pinServerShortcut(context: Context, server: ServerEntity) {
        if (ShortcutManagerCompat.isRequestPinShortcutSupported(context)) {
            ShortcutManagerCompat.requestPinShortcut(context, buildServerShortcut(context, server), null)
        } else {
            android.widget.Toast.makeText(context, context.getString(R.string.pin_shortcut_unsupported), android.widget.Toast.LENGTH_LONG).show()
        }
    }

    fun pushSplitTerminalShortcut(context: Context, server1: ServerEntity, server2: ServerEntity) {
        val intent = Intent(context, MainActivity::class.java).apply {
            action = Intent.ACTION_VIEW
            LaunchProof.addTo(context, this)
            putExtra("shortcut_split_server1_id", server1.id)
            putExtra("shortcut_split_server2_id", server2.id)
            flags = shortcutFlags
        }

        val name1 = HostDisplay.name(server1)
        val name2 = HostDisplay.name(server2)
        val shortcut = ShortcutInfoCompat.Builder(context, "split_${server1.id}_${server2.id}")
            .setShortLabel("Split: $name1 / $name2")
            .setLongLabel("Split Terminal: $name1 and $name2")
            .setIcon(IconCompat.createWithResource(context, R.drawable.ic_shortcut_split))
            .setIntent(intent)
            .build()

        ShortcutManagerCompat.pushDynamicShortcut(context, shortcut)
    }

    fun pushNetworkShareShortcut(context: Context, share: NetworkShareEntity) {
        val intent = Intent(context, MainActivity::class.java).apply {
            action = Intent.ACTION_VIEW
            LaunchProof.addTo(context, this)
            putExtra("shortcut_share_id", share.id)
            flags = shortcutFlags
        }

        val name = HostDisplay.shareName(share)
        val shortcut = ShortcutInfoCompat.Builder(context, shareShortcutId(share.id))
            .setShortLabel("Share: $name")
            .setLongLabel("Open Network Share $name")
            .setIcon(IconCompat.createWithResource(context, R.drawable.ic_shortcut_share))
            .setIntent(intent)
            .build()

        ShortcutManagerCompat.pushDynamicShortcut(context, shortcut)
    }

    /** Let the launcher rank frequently used hosts even when opened from inside the app. */
    fun reportServerShortcutUsed(context: Context, serverId: Int) {
        ShortcutManagerCompat.reportShortcutUsed(context, serverShortcutId(serverId))
    }

    /**
     * A deleted host must not leave a dead launcher entry behind: remove its dynamic shortcut
     * (and any split shortcut referencing it) and disable pinned copies with an explanation.
     */
    fun removeShortcutsForServer(context: Context, serverId: Int) {
        val doomed = ShortcutManagerCompat.getDynamicShortcuts(context)
            .map { it.id }
            .filter {
                it == serverShortcutId(serverId) ||
                    (it.startsWith("split_") && it.split("_").drop(1).contains(serverId.toString()))
            }
        val allDoomed = (doomed + serverShortcutId(serverId)).distinct()
        ShortcutManagerCompat.removeDynamicShortcuts(context, allDoomed)
        ShortcutManagerCompat.disableShortcuts(context, allDoomed, "Host removed")
    }

    fun removeShortcutForShare(context: Context, shareId: Int) {
        val id = shareShortcutId(shareId)
        ShortcutManagerCompat.removeDynamicShortcuts(context, listOf(id))
        ShortcutManagerCompat.disableShortcuts(context, listOf(id), "Share removed")
    }

    /** Gives shortcuts made before [LaunchProof] (pinned ones too) their proof, so they open without a question. */
    fun proveOlderShortcuts(context: Context) {
        val older = ShortcutManagerCompat.getShortcuts(
            context,
            ShortcutManagerCompat.FLAG_MATCH_DYNAMIC or ShortcutManagerCompat.FLAG_MATCH_PINNED,
        ).filter { shortcut ->
            shortcut.isEnabled && ownIdPrefixes.any(shortcut.id::startsWith) && !LaunchProof.isOn(context, shortcut.intent)
        }
        if (older.isEmpty()) return
        ShortcutManagerCompat.updateShortcuts(
            context,
            older.map { shortcut ->
                ShortcutInfoCompat.Builder(context, shortcut.id)
                    .setShortLabel(shortcut.shortLabel)
                    .setLongLabel(shortcut.longLabel ?: shortcut.shortLabel)
                    .setIntent(LaunchProof.addTo(context, Intent(shortcut.intent)))
                    .build()
            },
        )
    }

    /** Refresh the label/icon of an existing dynamic shortcut after a rename; no-op otherwise. */
    fun refreshServerShortcutIfPresent(context: Context, server: ServerEntity) {
        val present = ShortcutManagerCompat.getDynamicShortcuts(context)
            .any { it.id == serverShortcutId(server.id) }
        if (present) pushServerShortcut(context, server)
    }
}
