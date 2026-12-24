package com.jetsetslow.omniterm

import com.google.common.truth.Truth.assertWithMessage
import java.io.File
import org.junit.Test

/**
 * Rotation must not eat a draft: the named dialog fields/visibility flags are `rememberSaveable`
 * (non-secrets; a typed password stays plain `remember` by design). A source scan, like
 * [SelectionRowSemanticsTest], because the defect is the declaration pattern at each site; the
 * script editor's draft additionally has a rotation-equivalent Robolectric spec
 * ([ScriptEditorDraftRobolectricTest]).
 */
class DraftSaveableSourceTest {

    private val root: File = generateSequence(File("").absoluteFile) { it.parentFile }
        .map { File(it, "app/src/main/java/com/jetsetslow/omniterm") }
        .firstOrNull { it.isDirectory }
        ?: error("the app's sources were not found")

    private fun source(path: String) = File(root, path).readText()

    private fun count(text: String, needle: String) = text.split(needle).size - 1

    @Test
    fun sftpAndSharesDialogDraftsAreSaveable() {
        val sftp = source("ui/SftpScreen.kt")
        assertWithMessage("both panes' rename inputs").that(count(sftp, "var renameInput by rememberSaveable")).isEqualTo(2)
        assertWithMessage("both panes resolve the rename target by saved name")
            .that(count(sftp, "renameTargetName?.let")).isEqualTo(2)
        assertWithMessage("create-folder visibility, both panes")
            .that(count(sftp, "var showCreateFolderDialog by rememberSaveable")).isEqualTo(2)
        assertWithMessage("new-file visibility").that(count(sftp, "var showNewFileDialog by rememberSaveable")).isEqualTo(1)
        assertWithMessage("path bar draft").that(sftp.contains("var pathInput by rememberSaveable")).isTrue()
        assertWithMessage("path bar visibility").that(sftp.contains("var editingPath by rememberSaveable")).isTrue()
        val newNameDialog = sftp.substring(sftp.indexOf("private fun NewNameDialog"))
        assertWithMessage("the new-name draft").that(newNameDialog.contains("var name by rememberSaveable")).isTrue()
    }

    @Test
    fun toolsScriptSheetDraftIsSaveable() {
        val tools = source("ui/ToolsScreen.kt")
        assertWithMessage("sheet visibility").that(tools.contains("var showCreateScriptSheet by rememberSaveable")).isTrue()
        assertWithMessage("shared-command prefill").that(tools.contains("var sharedCommand by rememberSaveable")).isTrue()
        assertWithMessage("edit target saved by id").that(tools.contains("var editScriptId by rememberSaveable")).isTrue()
        val editor = source("ui/ScriptEditorDialog.kt")
        for (field in listOf("nameInput", "cmdInput", "notesInput")) {
            assertWithMessage("script editor $field")
                .that(editor.contains("var $field by rememberSaveable")).isTrue()
        }
    }

    @Test
    fun fleetVisibilityAndPushSnapshotSurviveRotation() {
        val fleet = source("ui/FleetScreen.kt")
        for (flag in listOf("showPresetPicker", "showPresetEditor", "showSaved")) {
            assertWithMessage("Fleet $flag").that(fleet.contains("var $flag by rememberSaveable")).isTrue()
        }
        // The push dialog (+ frozen snapshot) and run-history dialog are VM-held instead,
        // which rotation also survives: the screen reads them back off the ViewModel.
        val viewModel = source("ui/AppViewModel.kt")
        assertWithMessage("push dialog is VM-held")
            .that(viewModel.contains("var fleetPushDialogOpen by mutableStateOf(false)")).isTrue()
        assertWithMessage("push snapshot is VM-held")
            .that(viewModel.contains("var fleetPushSnapshot by mutableStateOf<List<ServerEntity>>(emptyList())")).isTrue()
        assertWithMessage("run-history dialog is VM-held")
            .that(viewModel.contains("var fleetRunHistoryOpen by mutableStateOf(false)")).isTrue()
        assertWithMessage("Fleet reads the VM-held push state")
            .that(fleet.contains("viewModel.fleetPushDialogOpen")).isTrue()
        assertWithMessage("Fleet reads the VM-held history state")
            .that(fleet.contains("viewModel.fleetRunHistoryOpen")).isTrue()
    }

    @Test
    fun hostPickerAndKubeScaleDraftsSurviveRotation() {
        val omni = source("ui/OmniComponents.kt")
        assertWithMessage("HostPicker field dialog visibility")
            .that(omni.contains("var showDialog by rememberSaveable")).isTrue()
        assertWithMessage("HostPicker search query")
            .that(omni.contains("var query by rememberSaveable")).isTrue()
        val kube = source("ui/KubernetesTab.kt")
        // Kube scale visibility is VM-held since D3 (pendingKubeScale), which rotation
        // also survives — the screen reads and drives it off the ViewModel, never a
        // screen-local remembered target.
        assertWithMessage("Kube scale dialog is VM-held")
            .that(kube.contains("viewModel.pendingKubeScale")).isTrue()
        assertWithMessage("Kube scale dismiss goes through the ViewModel")
            .that(kube.contains("viewModel.cancelKubeScale()")).isTrue()
        val viewModel = source("ui/AppViewModel.kt")
        assertWithMessage("pendingKubeScale is VM state")
            .that(viewModel.contains("var pendingKubeScale by mutableStateOf<PendingKubeScale?>(null)")).isTrue()
        assertWithMessage("Kube scale replicas text (already saveable, verified)")
            .that(kube.contains("var text by rememberSaveable")).isTrue()
    }

    /**
     * The older editors keep what was typed in ViewModel-held drafts (owner decision D4): rotation
     * rebuilds them from the ViewModel, and no secret reaches a Bundle, SavedStateHandle or disk.
     */
    @Test
    fun olderEditorDraftsAreViewModelHeldAndNeverSavedState() {
        val viewModel = source("ui/AppViewModel.kt")
        for (slot in listOf(
            "vpnEditorDrafts", "portForwardEditorDrafts", "cronEditorDrafts", "snmpDeviceDrafts",
            "proxmoxServerDrafts", "alertRuleDrafts", "bulkEditDrafts",
        )) {
            assertWithMessage("$slot is ViewModel state").that(viewModel.contains("val $slot = KeyedEditorDraftSlot")).isTrue()
        }
        val vpn = source("ui/VpnTunnelsScreen.kt")
        assertWithMessage("the open tunnel editor is the ViewModel's")
            .that(vpn.contains("viewModel.vpnEditorDrafts.current")).isTrue()
        for (field in listOf("config", "authKey", "secret")) {
            assertWithMessage("VPN $field is the draft's").that(vpn.contains("var $field by draft.${field}State")).isTrue()
        }
        assertWithMessage("the SNMP device is the draft's").that(source("ui/SnmpScreen.kt").contains("var d by draft.deviceState")).isTrue()
        assertWithMessage("the Proxmox server is the draft's").that(source("ui/ProxmoxScreen.kt").contains("var s by draft.serverState")).isTrue()
        assertWithMessage("the cron fields are the draft's").that(source("ui/MonitorScreen.kt").contains("var minute by draft.minuteState")).isTrue()
        assertWithMessage("the alert rule fields are the draft's").that(source("ui/AlertsScreen.kt").contains("var notesInput by draft.notesInputState")).isTrue()
        assertWithMessage("the bulk-edit choices are the draft's").that(source("ui/AppUi.kt").contains("var groupText by draft.groupTextState")).isTrue()
    }

    /**
     * Nothing hands an editor secret to saved state: the app declares no SavedStateHandle, and no
     * secret-named field is a rememberSaveable (whose value Compose writes into the instance-state
     * Bundle, which outlives a rotation and can be restored after process death).
     */
    @Test
    fun noEditorSecretGoesThroughSavedState() {
        val files = root.walkTopDown().filter { it.isFile && it.extension == "kt" }.toList()
        val handles = files.filter { it.readText().contains("SavedStateHandle") }.map { it.relativeTo(root).path }
        assertWithMessage("files using SavedStateHandle").that(handles).isEmpty()

        // The credential fields the older editors hold (a typo'd name must not hide one).
        val secretFields = listOf(
            "authKey", "secret", "clientSecret", "tokenSecret", "backupSecret", "community",
            "authPassword", "privPassword", "password", "passphrase", "pPass", "pin", "pinConfirm",
        )
        val declaration = Regex("""\b(?:var|val)\s+(\w+)[^\n]*rememberSaveable""")
        val saved = files.flatMap { file ->
            file.readLines().withIndex()
                .filter { (_, line) -> !line.trim().startsWith("//") }
                .flatMap { (index, line) ->
                    declaration.findAll(line).map { it.groupValues[1] }
                        .filter { name -> secretFields.any { it.equals(name, ignoreCase = true) } }
                        .map { name -> "${file.relativeTo(root).path}:${index + 1}: $name" }
                }
        }
        assertWithMessage("secret fields declared in saved state").that(saved).isEmpty()
    }

    @Test
    fun authNonSecretFieldsAreSaveableButThePasswordIsNot() {
        val auth = source("ui/AuthCreateDialogs.kt")
        for (field in listOf("pName", "pUser", "alias", "requirePin")) {
            assertWithMessage("auth $field").that(auth.contains("var $field by rememberSaveable")).isTrue()
        }
        assertWithMessage("a typed password never enters saved state")
            .that(auth.contains("var pPass by remember {")).isTrue()
        assertWithMessage("a typed password never enters saved state")
            .that(auth.contains("var pPass by rememberSaveable")).isFalse()
    }
}
