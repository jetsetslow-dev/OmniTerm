package com.jetsetslow.omniterm

import com.jetsetslow.omniterm.data.AlertRuleEntity
import com.jetsetslow.omniterm.data.PortForwardEntity
import com.jetsetslow.omniterm.data.ProxmoxServerEntity
import com.jetsetslow.omniterm.data.SnmpDeviceEntity
import com.jetsetslow.omniterm.data.TunnelEntity
import com.jetsetslow.omniterm.data.TunnelKinds
import com.jetsetslow.omniterm.ui.AccessEditDraft
import com.jetsetslow.omniterm.ui.AlertRuleDraft
import com.jetsetslow.omniterm.ui.BulkEditDraft
import com.jetsetslow.omniterm.ui.CronLine
import com.jetsetslow.omniterm.ui.CronScheduleDraft
import com.jetsetslow.omniterm.ui.KeyedEditorDraftSlot
import com.jetsetslow.omniterm.ui.MeasurementSystem
import com.jetsetslow.omniterm.ui.PortForwardEditDraft
import com.jetsetslow.omniterm.ui.ProxmoxServerDraft
import com.jetsetslow.omniterm.ui.SnmpDeviceDraft
import com.jetsetslow.omniterm.ui.TailscaleEditDraft
import com.jetsetslow.omniterm.ui.TunnelEditDraft
import com.jetsetslow.omniterm.ui.VpnEditorDraft
import com.jetsetslow.omniterm.ui.tunnelCheckPassed
import com.jetsetslow.omniterm.ui.vpnEditorDraftKey
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Rotation rebuilds a screen but keeps its ViewModel: an editor's draft reopened through
 * [KeyedEditorDraftSlot] must come back with every typed value (secrets included) and its
 * dirty baseline, and closing must drop it. These run on the JVM because the drafts are plain
 * state holders; the source guard in [DraftSaveableSourceTest] checks the editors read them and
 * that no secret goes through saved state.
 */
class EditorDraftRotationTest {

    private fun savedTunnel(kind: String = TunnelKinds.WIREGUARD) =
        TunnelEntity(id = 7, name = "home", kind = kind, config = "saved", directWifi = "home-wifi")

    @Test
    fun aTunnelIsSavedOnlyOnceItsPresentTextWasChecked() {
        assertFalse("still being checked", tunnelCheckPassed("new", "old", null))
        assertFalse("never checked", tunnelCheckPassed("new", null, null))
    }

    @Test
    fun aCheckedTunnelIsSavedUnlessSomethingIsWrong() {
        assertTrue(tunnelCheckPassed("new", "new", null))
        assertFalse(tunnelCheckPassed("new", "new", "No peer"))
    }

    @Test
    fun tunnelDraftKeepsTypedConfigAndBaselineAcrossRotation() {
        val slot = KeyedEditorDraftSlot<VpnEditorDraft> { it.key }
        fun open() = slot.open(vpnEditorDraftKey(savedTunnel(), TunnelKinds.WIREGUARD)) {
            TunnelEditDraft(savedTunnel(), TunnelKinds.WIREGUARD)
        } as TunnelEditDraft

        val first = open()
        assertFalse(first.hasChanges())
        first.nameState.value = "edited"
        first.configState.value = "PrivateKey = test-value"
        assertTrue(first.hasChanges())

        // The rotation: the screen is rebuilt and asks for the same editor again.
        val reopened = open()
        assertSame(first, reopened)
        assertEquals("edited", reopened.nameState.value)
        assertEquals("PrivateKey = test-value", reopened.configState.value)
        assertTrue("the dirty baseline survives too", reopened.hasChanges())

        slot.close(reopened)
        assertNull(slot.current)
    }

    @Test
    fun tailscaleAndAccessDraftsKeepTheirSecrets() {
        val slot = KeyedEditorDraftSlot<VpnEditorDraft> { it.key }
        val tsKey = vpnEditorDraftKey(savedTunnel(TunnelKinds.TAILSCALE), TunnelKinds.TAILSCALE)
        val ts = slot.open(tsKey) { TailscaleEditDraft(savedTunnel(TunnelKinds.TAILSCALE)) } as TailscaleEditDraft
        // What the saved settings load fills in, then the baseline is taken.
        ts.controlState.value = "https://headscale.example"
        ts.markLoaded()
        ts.authKeyState.value = "test-auth-key"
        assertTrue(ts.hasChanges())

        val reopenedTs = slot.open(tsKey) { TailscaleEditDraft(savedTunnel(TunnelKinds.TAILSCALE)) } as TailscaleEditDraft
        assertSame(ts, reopenedTs)
        assertEquals("test-auth-key", reopenedTs.authKeyState.value)
        assertTrue(reopenedTs.hasChanges())

        val accessKey = vpnEditorDraftKey(savedTunnel(TunnelKinds.CLOUDFLARE_ACCESS), TunnelKinds.CLOUDFLARE_ACCESS)
        val access = slot.open(accessKey) { AccessEditDraft(savedTunnel(TunnelKinds.CLOUDFLARE_ACCESS)) } as AccessEditDraft
        access.secretState.value = "test-service-token"
        val reopenedAccess = slot.open(accessKey) { AccessEditDraft(savedTunnel(TunnelKinds.CLOUDFLARE_ACCESS)) } as AccessEditDraft
        assertSame(access, reopenedAccess)
        assertEquals("test-service-token", reopenedAccess.secretState.value)
    }

    @Test
    fun cronDraftKeepsItsFieldsAndDirtyBaseline() {
        val initial = CronLine(index = 4, raw = "0 2 * * * /bin/true", expression = "0 2 * * *", command = "/bin/true", editable = true)
        val slot = KeyedEditorDraftSlot<CronScheduleDraft> { it.key }
        fun open() = slot.open("cron:4") { CronScheduleDraft(initial) }

        val first = open()
        assertEquals("0", first.minuteState.value)
        assertFalse(first.isDirty())
        first.minuteState.value = "30"
        first.commandState.value = "/bin/false"
        assertTrue(first.isDirty())

        val reopened = open()
        assertSame(first, reopened)
        assertEquals("30", reopened.minuteState.value)
        assertEquals("/bin/false", reopened.commandState.value)
        assertTrue(reopened.isDirty())
    }

    @Test
    fun portForwardDraftKeepsItsFields() {
        val slot = KeyedEditorDraftSlot<PortForwardEditDraft> { it.key }
        val first = slot.open("port-forward:0") { PortForwardEditDraft(null, firstServerId = 3) }
        assertEquals(3, first.serverIdState.value)
        assertFalse(first.hasChanges())
        first.bindPortState.value = "8080"
        first.destHostState.value = "db.internal"

        val reopened = slot.open("port-forward:0") { PortForwardEditDraft(null, firstServerId = 3) }
        assertSame(first, reopened)
        assertEquals("8080", reopened.bindPortState.value)
        assertEquals("db.internal", reopened.destHostState.value)
        assertTrue(reopened.hasChanges())
    }

    @Test
    fun deviceDraftsKeepTheirSecretFields() {
        val snmpSlot = KeyedEditorDraftSlot<SnmpDeviceDraft> { it.key }
        val snmp = snmpSlot.open("snmp:0") { SnmpDeviceDraft(SnmpDeviceEntity(name = "switch", host = "10.0.0.2")) }
        assertFalse(snmp.hasChanges())
        snmp.deviceState.value = snmp.deviceState.value.copy(community = "test-community", authPassword = "test-auth")
        snmp.portTextState.value = "1161"

        val reopenedSnmp = snmpSlot.open("snmp:0") { SnmpDeviceDraft(SnmpDeviceEntity(name = "switch", host = "10.0.0.2")) }
        assertSame(snmp, reopenedSnmp)
        assertEquals("test-community", reopenedSnmp.deviceState.value.community)
        assertEquals("test-auth", reopenedSnmp.deviceState.value.authPassword)
        assertEquals("1161", reopenedSnmp.portTextState.value)
        assertTrue(reopenedSnmp.hasChanges())

        val pxSlot = KeyedEditorDraftSlot<ProxmoxServerDraft> { it.key }
        val px = pxSlot.open("proxmox:0") { ProxmoxServerDraft(ProxmoxServerEntity(name = "pve", host = "10.0.0.3")) }
        assertFalse(px.hasChanges())
        px.serverState.value = px.serverState.value.copy(tokenSecret = "test-token")
        val reopenedPx = pxSlot.open("proxmox:0") { ProxmoxServerDraft(ProxmoxServerEntity(name = "pve", host = "10.0.0.3")) }
        assertSame(px, reopenedPx)
        assertEquals("test-token", reopenedPx.serverState.value.tokenSecret)
        assertTrue(reopenedPx.hasChanges())
    }

    @Test
    fun alertRuleDraftKeepsFieldsAndDirtyBaseline() {
        val rule = AlertRuleEntity(id = 3, serverId = 7, metricName = "CPU Usage", thresholdValue = 90f, severity = "CRITICAL")
        val slot = KeyedEditorDraftSlot<AlertRuleDraft> { it.key }
        fun open() = slot.open("alert-rule:3") { AlertRuleDraft(rule, MeasurementSystem.Metric) }

        val first = open()
        assertEquals("90.0", first.threshInputState.value)
        assertFalse(first.isDirty())
        first.threshInputState.value = "75"
        first.selectedSrvIds.clear()
        first.selectedSrvIds.add(9)
        first.backupSecretState.value = "test-backup-secret"
        assertTrue(first.isDirty())

        val reopened = open()
        assertSame(first, reopened)
        assertEquals("75", reopened.threshInputState.value)
        assertEquals(listOf(9), reopened.selectedSrvIds.toList())
        assertEquals("test-backup-secret", reopened.backupSecretState.value)
        assertTrue(reopened.isDirty())
    }

    @Test
    fun bulkEditDraftKeepsItsChoices() {
        val slot = KeyedEditorDraftSlot<BulkEditDraft> { it.key }
        val first = slot.open("bulk-edit") { BulkEditDraft() }
        assertFalse(first.isDirty())
        first.groupTextState.value = "web"
        first.keepAliveChoiceState.value = 30
        first.notesTextState.value = "note"
        assertTrue(first.isDirty())

        val reopened = slot.open("bulk-edit") { BulkEditDraft() }
        assertSame(first, reopened)
        assertEquals("web", reopened.groupTextState.value)
        assertEquals(30, reopened.keepAliveChoiceState.value)
        assertEquals("note", reopened.notesTextState.value)
        slot.close(reopened)
        assertNull(slot.current)
    }
}
