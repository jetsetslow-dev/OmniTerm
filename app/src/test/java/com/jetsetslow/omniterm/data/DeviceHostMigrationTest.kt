package com.jetsetslow.omniterm.data

import com.google.common.truth.Truth.assertThat
import org.junit.Test

/**
 * Version 41 lets SNMP devices and Proxmox servers use a saved host. Every row saved before keeps its
 * own address: the new column reads NULL. The migration runs against a real database in
 * `AppDatabaseMigrationTest` (device).
 */
class DeviceHostMigrationTest {
    @Test
    fun devicesAndServersGainANullableHostColumnOnly() {
        for (table in listOf("snmp_devices", "proxmox_servers")) {
            val now = columns(41, table)
            assertThat(now["hostId"]).isEqualTo(false to "INTEGER")
            assertThat(now - "hostId").isEqualTo(columns(40, table))
        }
        assertThat(statementsOf(AppDatabase.MIGRATION_40_41)).containsExactly(
            "ALTER TABLE `snmp_devices` ADD COLUMN `hostId` INTEGER",
            "ALTER TABLE `proxmox_servers` ADD COLUMN `hostId` INTEGER",
        )
        assertThat(AppDatabase.ALL_MIGRATIONS.toList()).contains(AppDatabase.MIGRATION_40_41)
    }
}
