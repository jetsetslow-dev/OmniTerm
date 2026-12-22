package com.jetsetslow.omniterm

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.jetsetslow.omniterm.billing.UnlockState
import com.jetsetslow.omniterm.data.ActiveAlertEntity
import com.jetsetslow.omniterm.data.AlertHistoryEntity
import com.jetsetslow.omniterm.data.AlertRuleEntity
import com.jetsetslow.omniterm.data.AnsiblePlaybookEntity
import com.jetsetslow.omniterm.data.HostDependentCounts
import com.jetsetslow.omniterm.data.MetricHistoryEntity
import com.jetsetslow.omniterm.data.PersistentSessionEntity
import com.jetsetslow.omniterm.data.PortForwardEntity
import com.jetsetslow.omniterm.data.StackRegistryEntity
import com.jetsetslow.omniterm.data.TerraformConfigEntity
import com.jetsetslow.omniterm.data.ssh.SshHostKeyTrust
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * The free Play Store build's "Choose host to keep": it may ask, and delete, only while Google Play
 * confirms that there is no purchase, and it deletes exactly what it listed.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class HostLimitPromptRobolectricTest {

    @get:Rule val keyStore = TestAndroidKeyStore()

    private fun text(id: Int) = ApplicationProvider.getApplicationContext<Context>().getString(id)

    private suspend fun HostLimitFixture.answer(unlock: UnlockState, enabled: Boolean = true) =
        onMain { model.updateLicenseEntitlement(enabled, unlock) }

    @Test
    fun onlyAConfirmedNoAsksWhichHostToKeep() = withHostLimitFixture {
        addHosts("Alpha", "Beta", "Gamma")
        for (unlock in listOf(UnlockState.UNKNOWN, UnlockState.PURCHASED, UnlockState.UNKNOWN)) {
            answer(unlock)
            assertFalse("$unlock asks nothing", promptShows())
        }
        answer(UnlockState.CONFIRMED_NONE, enabled = false)
        assertFalse("the source build has no limit", promptShows())
        assertEquals(listOf("Alpha", "Beta", "Gamma"), hostNames())
        answer(UnlockState.CONFIRMED_NONE)
        assertTrue(promptShows())
    }

    /** Unknown keeps the free build's limits for new things; it only leaves what is saved alone. */
    @Test
    fun whileUnknownTheLimitsForNewThingsStay() = withHostLimitFixture {
        answer(UnlockState.UNKNOWN)
        assertTrue(onMain { model.hasHostLimit })
        assertFalse(onMain { model.isQuickConnectAvailable })
        answer(UnlockState.PURCHASED)
        assertFalse(onMain { model.hasHostLimit })
    }

    /** "No longer active" is for a purchase that was there, not for a user who never had one. */
    @Test
    fun thePromptSaysTheUnlockWasLostOnlyWhenItWasConfirmedBefore() = withHostLimitFixture {
        addHosts("Alpha", "Beta")
        answer(UnlockState.UNKNOWN)
        answer(UnlockState.CONFIRMED_NONE)
        assertTrue(promptShows())
        assertEquals(text(R.string.host_limit_choose_one), onMain { model.hostLimitReconciliationReason })
        answer(UnlockState.PURCHASED)
        assertFalse(promptShows())
        answer(UnlockState.CONFIRMED_NONE)
        assertTrue(promptShows())
        assertEquals(text(R.string.host_limit_unlock_inactive), onMain { model.hostLimitReconciliationReason })
    }

    /** A restore brings more hosts while Google Play has not answered: it asks once Play has. */
    @Test
    fun aRestoreWhileUnknownAsksNothing() = withHostLimitFixture {
        answer(UnlockState.UNKNOWN)
        addHosts("Alpha", "Beta")
        onMain { model.reconcileHostLimit(R.string.host_limit_after_restore) }
        assertFalse(promptShows())
        answer(UnlockState.CONFIRMED_NONE)
        assertTrue(promptShows())
    }

    @Test
    fun aPurchaseOrAnErrorWhileTheDialogIsOpenDeletesNothing() = withHostLimitFixture {
        val (alpha) = addHosts("Alpha", "Beta", "Gamma")
        for (unlock in listOf(UnlockState.PURCHASED, UnlockState.UNKNOWN)) {
            answer(UnlockState.CONFIRMED_NONE)
            val shown = choose(alpha)
            answer(unlock)
            assertFalse("$unlock closes the dialog", onMain { model.hostLimitReconciliationRequired })
            keep(shown)
            assertEquals("a tap that was already on its way deletes nothing", listOf("Alpha", "Beta", "Gamma"), hostNames())
            assertEquals(text(R.string.host_limit_nothing_deleted), onMain { model.hostLimitNotice })
            onMain { model.dismissHostLimitNotice() }
        }
    }

    /** Google Play is asked again each time the app returns, which closes the dialog for a moment. */
    @Test
    fun theHostPickedIsStillPickedWhenTheDialogComesBack() = withHostLimitFixture {
        val (_, beta) = addHosts("Alpha", "Beta", "Gamma")
        answer(UnlockState.CONFIRMED_NONE)
        choose(beta)
        answer(UnlockState.UNKNOWN)
        answer(UnlockState.CONFIRMED_NONE)
        until { model.hostLimitReconciliationRequired && model.hostLimitRemoval != null }
        assertEquals(beta, onMain { model.hostLimitRemoval?.keepId })
    }

    @Test
    fun aListThatChangedIsShownAgainInsteadOfDeleted() = withHostLimitFixture {
        val (alpha, beta) = addHosts("Alpha", "Beta")
        answer(UnlockState.CONFIRMED_NONE)
        val shown = choose(alpha)
        repository.insertAnsiblePlaybook(AnsiblePlaybookEntity(name = "late", controlHostId = beta, rawYaml = "- hosts: all"))
        keep(shown)
        assertEquals(listOf("Alpha", "Beta"), hostNames())
        assertTrue(onMain { model.hostLimitRemovalChanged })
        val again = checkNotNull(onMain { model.hostLimitRemoval })
        assertEquals(1, again.counts.ansiblePlaybooks)
        keep(again)
        assertEquals(listOf("Alpha"), hostNames())
        assertNull(onMain { model.hostLimitNotice })
    }

    @Test
    fun aHostToKeepThatIsGoneDeletesNoOther() = withHostLimitFixture {
        val (alpha) = addHosts("Alpha", "Beta", "Gamma")
        answer(UnlockState.CONFIRMED_NONE)
        val shown = choose(alpha)
        repository.deleteServerAndDependents(alpha)
        keep(shown)
        assertEquals(listOf("Beta", "Gamma"), hostNames())
    }

    /**
     * What the dialog lists is what goes: each count is the number of rows missing afterwards, and
     * every table with a host's id in it is either counted, history, or left alone on purpose.
     */
    @Test
    fun theListedCountsAreTheRowsDeleted() = withHostLimitFixture {
        SshHostKeyTrust.replaceEntries(emptyMap())
        val ids = addHosts("Alpha", "Beta", "Gamma")
        // Alpha, kept, has one of each; Beta two; Gamma three.
        ids.forEachIndexed { index, id ->
            repeat(index + 1) { n ->
                val name = "$index-$n"
                repository.insertPortForward(PortForwardEntity(serverId = id, name = name, bindPort = 18080 + n))
                repository.insertRule(AlertRuleEntity(serverId = id, metricName = "CPU Usage", thresholdValue = 90f + n, severity = "WARNING"))
                repository.upsertStacks(listOf(StackRegistryEntity(serverId = id, runtime = "docker", project = name, workingDir = "/srv", configFiles = "/srv/$name.yml")))
                repository.upsertPersistentSession(PersistentSessionEntity("omniterm-$name", id, name))
                repository.insertAnsiblePlaybook(AnsiblePlaybookEntity(name = name, controlHostId = id, rawYaml = "- hosts: all"))
                repository.insertTerraformConfig(TerraformConfigEntity(name = name, controlHostId = id, mainTf = ""))
                repository.insertMetric(MetricHistoryEntity(serverId = id, timestamp = System.currentTimeMillis() + n, cpuUsage = 1f, ramUsage = 1f, diskUsage = 1f, latency = 1, networkIn = 0f, networkOut = 0f))
                repository.insertAlert(ActiveAlertEntity(ruleId = 1, serverId = id, metricName = "CPU Usage", currentValue = 95f, thresholdValue = 90f, severity = "WARNING", triggeredTime = 1L))
                repository.insertAlertHistory(AlertHistoryEntity(activeAlertId = 1, serverId = id, serverName = name, metricName = "CPU Usage", currentValue = 95f, thresholdValue = 90f, severity = "WARNING", triggeredTime = 1L, historyTime = 2L, status = "resolved"))
            }
            repository.insertSetting("sftp_bookmarks_$id", (0..index).joinToString("|||") { "/srv/$it" })
        }
        SshHostKeyTrust.replaceEntries(listOf("alpha", "beta", "gamma").associate { "$it.invalid|ssh-ed25519" to "AAAA$it" })
        val trustedBefore = SshHostKeyTrust.exportEntries().size

        answer(UnlockState.CONFIRMED_NONE)
        val listed = choose(ids[0])
        val before = hostRows()
        keep(listed)
        val gone = before.mapValues { (table, rows) -> rows - hostRows().getValue(table) }

        assertEquals(mapOf(ids[1] to "Beta", ids[2] to "Gamma"), listed.hosts)
        assertEquals(listOf("Alpha"), hostNames())
        assertEquals(
            HostDependentCounts(
                bookmarks = 5,
                tunnels = gone.getValue("port_forwards"),
                alertRules = gone.getValue("alert_rules"),
                savedTmuxSessions = gone.getValue("persistent_sessions"),
                composeStacks = gone.getValue("stack_registry"),
                ansiblePlaybooks = gone.getValue("ansible_playbooks"),
                terraformConfigs = gone.getValue("terraform_configs"),
                trustedHostKeys = trustedBefore - SshHostKeyTrust.exportEntries().size,
            ),
            listed.counts,
        )
        assertEquals("playbooks really went", 5, gone["ansible_playbooks"])
        assertNotNull(repository.getSetting("sftp_bookmarks_${ids[0]}"))
        ids.drop(1).forEach { assertNull(repository.getSetting("sftp_bookmarks_$it")) }
        // Named in the dialog as history, without a number. A table that starts to hold a host's
        // rows fails here until the deletion and the dialog both know it.
        assertEquals(
            setOf(
                "port_forwards", "alert_rules", "persistent_sessions", "stack_registry", "ansible_playbooks", "terraform_configs",
                "metric_history", "active_alerts", "alert_history",
                // Kept: the history of a fleet run belongs to the run.
                "fleet_run_hosts",
            ),
            before.keys,
        )
        assertEquals("only the kept host's own rows are left", 0, hostRows(ids.drop(1)).values.sum())
    }

    /** Rows per table that name a host by id, for [ids] or for every host. */
    private fun HostLimitFixture.hostRows(ids: List<Int>? = null): Map<String, Int> {
        val sql = db.openHelper.readableDatabase
        fun strings(query: String, column: Int = 0) = sql.query(query).use { c -> buildList { while (c.moveToNext()) add(c.getString(column)) } }
        return strings("SELECT name FROM sqlite_master WHERE type = 'table'").mapNotNull { table ->
            val column = strings("PRAGMA table_info(`$table`)", 1).firstOrNull { it == "serverId" || it == "controlHostId" } ?: return@mapNotNull null
            val where = ids?.let { " WHERE $column IN (${it.joinToString()})" } ?: " WHERE $column > 0"
            table to strings("SELECT COUNT(*) FROM `$table`$where").single().toInt()
        }.toMap()
    }
}
