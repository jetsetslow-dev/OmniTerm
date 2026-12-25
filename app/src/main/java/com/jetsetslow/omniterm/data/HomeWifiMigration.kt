package com.jetsetslow.omniterm.data

import androidx.sqlite.db.SupportSQLiteDatabase
import com.jetsetslow.omniterm.data.tunnel.TunnelNetworks

/**
 * One home Wi-Fi list for every tunnel ([TunnelNetworks]): the names each tunnel had of its own go
 * into it, in the order the tunnels were added, and the tunnels keep none.
 */
internal object HomeWifiMigration {
    fun run(db: SupportSQLiteDatabase) {
        val names = mutableListOf<String>()
        db.query("SELECT directWifi FROM tunnels WHERE directWifi <> '' ORDER BY id").use { rows ->
            while (rows.moveToNext()) names += TunnelNetworks.names(rows.getString(0))
        }
        if (names.isEmpty()) return
        db.execSQL(
            "INSERT OR REPLACE INTO app_settings (`key`, value) VALUES (?, ?)",
            arrayOf<Any>(TunnelNetworks.HOME_WIFI_SETTING, TunnelNetworks.stored(names)),
        )
        db.execSQL("UPDATE tunnels SET directWifi = ''")
    }
}
