package com.jetsetslow.omniterm.data

import androidx.sqlite.SQLiteConnection
import androidx.sqlite.execSQL
import com.jetsetslow.omniterm.data.tunnel.TunnelNetworks

/**
 * One home Wi-Fi list for every tunnel ([TunnelNetworks]): the names each tunnel had of its own go
 * into it, in the order the tunnels were added, and the tunnels keep none.
 */
internal object HomeWifiMigration {
    fun run(connection: SQLiteConnection) {
        val names = connection.rows("SELECT directWifi FROM tunnels WHERE directWifi <> '' ORDER BY id") {
            TunnelNetworks.names(text(0))
        }.flatten()
        if (names.isEmpty()) return
        connection.execSQL(
            "INSERT OR REPLACE INTO app_settings (`key`, value) VALUES (?, ?)",
            listOf(TunnelNetworks.HOME_WIFI_SETTING, TunnelNetworks.stored(names)),
        )
        connection.execSQL("UPDATE tunnels SET directWifi = ''")
    }
}
