package com.jetsetslow.omniterm

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.core.app.ApplicationProvider
import com.jetsetslow.omniterm.ui.BackupContents
import com.jetsetslow.omniterm.ui.BackupHostOption
import com.jetsetslow.omniterm.ui.BackupHostSelectionList
import com.jetsetslow.omniterm.ui.BackupSelection
import com.jetsetslow.omniterm.ui.BackupSelectionList
import com.jetsetslow.omniterm.ui.backupSelectionFromContents
import com.jetsetslow.omniterm.ui.backupServerExtras
import com.jetsetslow.omniterm.ui.preselectedRestoreHosts
import com.jetsetslow.omniterm.ui.theme.MyApplicationTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** What the backup dialogs tick by themselves, and what they say about it. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w411dp-h891dp")
class BackupSelectionListRobolectricTest {
    @get:Rule val compose = createComposeRule()

    private val hosts = listOf("web", "db", "nas").mapIndexed { i, name -> BackupHostOption(i + 1, name, "$name.lan", 22) }

    @Test
    fun aBackupWithOnlySchedulesTicksTheAutomationRow() {
        assertTrue(backupSelectionFromContents(BackupContents(servers = 1, fleetSchedules = 2)).automation)
        assertFalse(backupSelectionFromContents(BackupContents(servers = 1)).automation)
    }

    /** DA-BACKUP-4: with no SSH host in the file, its other connections could not be ticked at all. */
    @Test
    fun aBackupWithoutHostsStillOffersWhatIsSavedWithThem() {
        val withoutHosts = listOf(
            BackupContents(vpnTunnels = 1), BackupContents(telnetHosts = 1), BackupContents(kubeClusters = 1),
            BackupContents(snmpDevices = 1), BackupContents(proxmoxServers = 1),
        )
        for (contents in withoutHosts) assertTrue("$contents", backupSelectionFromContents(contents).servers)
        assertTrue(backupSelectionFromContents(BackupContents(proxmoxServers = 1, alertRules = 1, activeAlerts = 1)).activeAlerts)
        assertFalse("nothing of the section is in the file", backupSelectionFromContents(BackupContents(scripts = 1)).servers)
        assertFalse("a tmux session needs its host", backupSelectionFromContents(BackupContents(tmuxSessions = 1)).servers)
        assertFalse("so does an SSH tunnel", backupSelectionFromContents(BackupContents(telnetHosts = 1, portForwards = 1)).portForwards)
    }

    @Test
    fun theServersRowCanBeTickedForABackupWithoutHosts() {
        var changed: BackupSelection? = null
        show(BackupSelection.NONE, BackupContents(telnetHosts = 2)) { changed = it }
        compose.onNodeWithText("Servers *", substring = true).performScrollTo().performClick()
        compose.runOnIdle { assertEquals(true, changed?.servers) }
    }

    @Test
    fun onlyAsManyHostsAsTheLimitAllowsAreTicked() {
        assertEquals(setOf(1, 2), preselectedRestoreHosts(hosts, 2, emptyList()))
        assertEquals("a host saved here takes no free place", setOf(1, 3), preselectedRestoreHosts(hosts, 2, listOf("nas.lan" to 22)))
        assertEquals("no place is free", emptySet<Int>(), preselectedRestoreHosts(hosts, 1, listOf("other.lan" to 22)))
    }

    @Test
    fun withoutALimitEveryHostIsTicked() {
        assertEquals(setOf(1, 2, 3), preselectedRestoreHosts(hosts, Int.MAX_VALUE, listOf("nas.lan" to 22)))
    }

    @Test
    fun theHostsLeftOutAreNamed() {
        compose.setContent { MyApplicationTheme { BackupHostSelectionList(hosts, setOf(1), {}, 1) } }
        compose.onNodeWithTag("backup.restore.leftOut").assertTextEquals("Left out: db, nas.")
    }

    @Test
    fun theListSaysWhatTravelsWithServersAndSettings() {
        show(BackupSelection.NONE, null)
        for (what in listOf("SNMP devices", "Proxmox servers", "Ansible playbooks", "Terraform configurations", "Fleet target sets", "bookmarks in Files")) {
            compose.onNodeWithText(what, substring = true).performScrollTo().assertIsDisplayed()
        }
    }

    @Test
    fun anEmptySelectionIsExplained() {
        show(BackupSelection.NONE, BackupContents(servers = 1))
        compose.onNodeWithTag("backup.nothingSelected").performScrollTo().assertTextEquals(text(R.string.backup_nothing_selected))
    }

    @Test
    fun anEmptyBackupIsExplained() {
        show(BackupSelection.NONE, BackupContents())
        compose.onNodeWithTag("backup.nothingSelected").performScrollTo().assertTextEquals(text(R.string.backup_is_empty))
    }

    @Test
    fun aSelectionNeedsNoExplanation() {
        show(BackupSelection.NONE.copy(crashLogs = true), null)
        compose.onNodeWithTag("backup.nothingSelected").assertDoesNotExist()
    }

    @Test
    fun aBackupsPlaybooksTerraformAndTargetSetsAreNamed() {
        assertEquals(
            "2 Ansible playbooks, 1 Terraform configuration, 3 Fleet target sets",
            backupServerExtras(BackupContents(servers = 1, ansiblePlaybooks = 2, terraformConfigs = 1, fleetTargetSets = 3)),
        )
    }

    private fun text(id: Int) = ApplicationProvider.getApplicationContext<android.content.Context>().getString(id)

    private fun show(selection: BackupSelection, contents: BackupContents?, onChange: (BackupSelection) -> Unit = {}) = compose.setContent {
        MyApplicationTheme { Column(Modifier.verticalScroll(rememberScrollState())) { BackupSelectionList("Sections", selection, contents, onChange) } }
    }
}
