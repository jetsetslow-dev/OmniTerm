package com.jetsetslow.omniterm.data

import com.google.common.truth.Truth.assertThat
import org.junit.Test

/**
 * Version 39 gives saved Kubernetes clusters and Telnet hosts a tunnel (OB-1). Every row saved
 * before keeps going direct, as it did: the new column is nullable with no default, so it reads
 * NULL. The migration itself runs against a real database in `AppDatabaseMigrationTest` (device).
 */
class KubeTelnetTunnelMigrationTest {
    @Test
    fun clustersAndTelnetHostsGainANullableTunnelColumn() {
        for (table in listOf("kube_clusters", "telnet_hosts")) {
            assertThat(columns(38, table)).doesNotContainKey("tunnelId")
            val now = columns(39, table)
            assertThat(now["tunnelId"]).isEqualTo(false to "INTEGER")
            assertThat(now - "tunnelId").isEqualTo(columns(38, table))
        }
    }

    @Test
    fun theMigrationAddsOnlyThoseColumnsWithNoDefault() {
        val run = statementsOf(AppDatabase.MIGRATION_38_39)

        assertThat(run).containsExactly(
            "ALTER TABLE `kube_clusters` ADD COLUMN `tunnelId` INTEGER",
            "ALTER TABLE `telnet_hosts` ADD COLUMN `tunnelId` INTEGER",
        )
        assertThat(AppDatabase.ALL_MIGRATIONS.toList()).contains(AppDatabase.MIGRATION_38_39)
    }
}
