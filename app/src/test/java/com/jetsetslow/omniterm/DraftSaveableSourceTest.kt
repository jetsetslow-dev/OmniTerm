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
