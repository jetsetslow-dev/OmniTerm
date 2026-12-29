package com.jetsetslow.omniterm

import android.app.Application
import android.app.Dialog
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ComposeTimeoutException
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.dp
import androidx.compose.runtime.saveable.LocalSaveableStateRegistry
import androidx.compose.runtime.saveable.SaveableStateRegistry
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.test.core.app.ApplicationProvider
import com.jetsetslow.omniterm.data.AppDatabase
import com.jetsetslow.omniterm.data.AppRepository
import com.jetsetslow.omniterm.data.CredentialProfileEntity
import com.jetsetslow.omniterm.data.ServerEntity
import com.jetsetslow.omniterm.data.SshKeyEntity
import com.jetsetslow.omniterm.data.TunnelEntity
import com.jetsetslow.omniterm.data.TunnelKinds
import com.jetsetslow.omniterm.data.ssh.SshCredentials
import com.jetsetslow.omniterm.data.ssh.SshTransport
import com.jetsetslow.omniterm.data.ssh.TerminalSession
import com.jetsetslow.omniterm.data.tunnel.CloudflareAccessSettings
import com.jetsetslow.omniterm.ui.AddServerSheet
import com.jetsetslow.omniterm.ui.AppViewModel
import com.jetsetslow.omniterm.ui.INFO_HINT_TAG
import com.jetsetslow.omniterm.ui.INFO_HINT_TEXT_TAG
import com.jetsetslow.omniterm.ui.EditorTabRow
import com.jetsetslow.omniterm.ui.rememberEditorPages
import com.jetsetslow.omniterm.ui.theme.MyApplicationTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withContext
import org.junit.Assume.assumeFalse
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowDialog
import java.util.Collections
import java.util.concurrent.Executors

/**
 * The host editor's buttons. Cancel, Test and Save are on every tab: Test was only on Credentials,
 * Save only on Advanced, and the other tabs had Back and Next. Save checks every tab: a port of 70000
 * typed on Connection was only checked by Next, so jumping to Advanced and saving kept it. Back with
 * unsaved changes asks before it discards them.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35])
@OptIn(ExperimentalCoroutinesApi::class, ExperimentalTestApi::class)
class HostEditorActionsRobolectricTest {

    @get:Rule val composeTestRule = createComposeRule()
    @get:Rule val keyStore = TestAndroidKeyStore()

    @Test
    fun savingFromAdvancedRefusesAPortOutOfRangeAndOpensItsTab() = withEditor { model, _ ->
        field("Display Name (Unique)").performTextInput("Port fixture")
        field("IP Address / Hostname").performTextInput("port.invalid")
        field("SSH Port").performTextReplacement("70000")

        composeTestRule.onNodeWithText("Advanced").performClick()
        composeTestRule.onNodeWithText("Save Server").performClick()

        awaitText("SSH port: Must be 1-65535")
        field("Display Name (Unique)").assertExists()
        check(composeTestRule.onAllNodes(hasTestTag("serverForm.unverified.dialog")).fetchSemanticsNodes().isEmpty()) {
            "Save went on to the save-without-testing question with port 70000"
        }
        check(model.servers.value.none { it.name == "Port fixture" }) { "a host with port 70000 was saved" }
    }

    @Test
    fun cancelAndTestAreOnEveryTabAndTestTheDraftAsItStands() = withEditor { _, transport ->
        field("Display Name (Unique)").performTextInput("Draft fixture")
        field("IP Address / Hostname").performTextInput("editor.invalid")
        field("SSH Port").performTextReplacement("2222")

        listOf("Connection", "Credentials", "Advanced").forEachIndexed { index, tab ->
            composeTestRule.onNodeWithText(tab).performClick()
            composeTestRule.waitForIdle()
            check(composeTestRule.onAllNodes(hasText("Cancel") and hasClickAction()).fetchSemanticsNodes().isNotEmpty()) {
                "no Cancel on the $tab tab"
            }
            val test = composeTestRule.onAllNodes(hasText("Test", substring = true) and hasClickAction()).fetchSemanticsNodes()
            check(test.size == 1) { "${test.size} Test buttons on the $tab tab" }
            composeTestRule.onNode(hasText("Test", substring = true) and hasClickAction()).performClick()
            composeTestRule.waitUntil(10_000) { transport.tested.size == index + 1 }
            val creds = transport.tested.last()
            check(creds.host == "editor.invalid" && creds.port == 2222) { "the $tab tab tested ${creds.host}:${creds.port}" }
            awaitText("Connection failed")
            composeTestRule.waitUntil(10_000) {
                composeTestRule.onAllNodes(hasText("Test", substring = true) and hasClickAction())
                    .fetchSemanticsNodes().singleOrNull()?.config?.contains(androidx.compose.ui.semantics.SemanticsProperties.Disabled) == false
            }
        }
    }

    /**
     * BT-3: the tabs already navigate, so the action bar must not offer Next beside them, and the
     * connection test's result and the jump-password label are string resources.
     */
    @Test
    fun theEditorOffersNoNextAndShowsItsTestResultFromResources() = withEditor { _, _ ->
        field("Display Name (Unique)").performTextInput("No next fixture")
        field("IP Address / Hostname").performTextInput("nonext.invalid")
        check(composeTestRule.onAllNodes(hasTestTag("editor.next")).fetchSemanticsNodes().isEmpty()) {
            "the host editor still offers Next beside the tabs"
        }

        composeTestRule.onNodeWithTag("editor.test").performClick()
        val app = ApplicationProvider.getApplicationContext<Application>()
        val failed = app.getString(R.string.editor_test_failed, "")
        composeTestRule.waitUntil(10_000) {
            composeTestRule.onAllNodesWithTag("editor.test.result").fetchSemanticsNodes()
                .flatMap { it.config[SemanticsProperties.Text] }
                .any { it.text.startsWith(failed) }
        }

        composeTestRule.onNodeWithText("Advanced").performClick()
        composeTestRule.onNodeWithText("SSH Jump").performScrollTo().performClick()
        composeTestRule.onNodeWithText(app.getString(R.string.jump_password_optional)).assertExists()
    }

    /** The title moved into the scrolling form; TalkBack still gets it as a heading, not body text. */
    @Test
    fun theEditorTitleIsAHeadingInTheScrollingForm() = withEditor { _, _ ->
        val title = composeTestRule.onNodeWithText("Add Linux Remote Host").fetchSemanticsNode()
        check(title.config.contains(SemanticsProperties.Heading)) { "the editor title is plain body text" }
    }

    @Test
    fun theTunnelPickerOpensTheTunnelPopupWithoutLeavingTheEditor() = withEditor { model, _ ->
        field("Display Name (Unique)").performTextInput("Tunnel fixture")
        composeTestRule.onNodeWithText("Advanced").performClick()
        composeTestRule.onNodeWithTag("host.tunnel.manage").performScrollTo().performClick()
        check(model.tunnelsPopupOpen) { "Manage tunnels did not open the VPN tunnels popup" }
        // The popup is modal over the editor; close it before going back to a tab.
        composeTestRule.runOnUiThread { model.tunnelsPopupOpen = false }
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithText("Add Linux Remote Host").performScrollTo()
        composeTestRule.onNodeWithTag("serverForm.tab.connection").performClick()
        composeTestRule.waitForIdle()
        org.junit.Assert.assertEquals("Tunnel fixture", editableText("Display Name (Unique)"))
    }

    @Test
    fun backWithUnsavedChangesAsksBeforeItDiscardsThem() = withEditor { _, _ ->
        // Nothing typed: Back closes it straight away.
        backOnEditor()
        composeTestRule.waitUntil(10_000) { !open }
        open = true
        captureEditor()

        field("Display Name (Unique)").performTextInput("Unsaved fixture")
        backOnEditor()
        awaitText("Discard changes?")
        check(open) { "Back closed the editor with unsaved changes" }
        composeTestRule.onNodeWithTag("confirm.cancel").performClick()
        composeTestRule.waitForIdle()
        check(open) { "keeping the changes closed the editor" }
        awaitText("Unsaved fixture")

        backOnEditor()
        awaitText("Discard changes?")
        composeTestRule.onNodeWithTag("confirm.ok").performClick()
        composeTestRule.waitUntil(10_000) { !open }
    }

    /**
     * A marked tab keeps its label on one line, at the width the tab row has in the editor on a
     * 411 dp phone (272 dp). The marker sat beside the label and took the room "Connection" needs,
     * so the word broke in two. The tab row is drawn alone: Robolectric never settled the whole
     * editor's layout at a phone's size, where the phone itself draws it once.
     */
    @Test
    fun aMarkedTabKeepsItsLabelOnOneLine() {
        val labels = listOf("Connection", "Credentials", "Advanced")
        composeTestRule.setContent {
            MyApplicationTheme {
                EditorTabRow(
                    rememberEditorPages(selected = 0, pageCount = labels.size) {},
                    labels = labels,
                    flagged = labels.indices.toSet(),
                    tags = labels.map { "tab.$it" },
                    modifier = Modifier.width(272.dp),
                )
            }
        }
        labels.forEach { label ->
            val text = placed(hasText(label) and hasAnyAncestor(hasTestTag("tab.$label")))
            val layouts = mutableListOf<TextLayoutResult>()
            text.config[SemanticsActions.GetTextLayoutResult].action?.invoke(layouts)
            val layout = layouts.single()
            // One line, and its letters end inside the label.
            check(layout.lineCount == 1 && layout.getLineRight(0) <= layout.size.width) {
                "the $label tab's label takes ${layout.lineCount} lines, ending at ${layout.getLineRight(0)} of ${layout.size.width}px"
            }
            // The marker covers none of the letters and stays on its own tab.
            val marker = placed(hasContentDescription("Needs attention") and hasAnyAncestor(hasTestTag("tab.$label"))).boundsInRoot
            val letters = text.boundsInRoot.left + layout.getLineRight(0)
            val tab = placed(hasTestTag("tab.$label")).boundsInRoot
            check(marker.left >= letters && marker.right <= tab.right) {
                "the $label tab's marker spans ${marker.left}..${marker.right}: letters end at $letters, the tab at ${tab.right}"
            }
        }
    }

    /**
     * The one copy of [matcher]'s node that is placed: EditorTabRow also measures its tabs to
     * decide whether they overflow, and that measuring copy is never placed.
     */
    private fun placed(matcher: SemanticsMatcher): SemanticsNode =
        composeTestRule.onAllNodes(matcher, useUnmergedTree = true).fetchSemanticsNodes()
            .single { it.layoutInfo.isPlaced && it.size.width > 0 && it.size.height > 0 }

    /** A tapped tab slides in beside the one it leaves, and what was typed on that one is there on the way back. */
    @Test
    fun theEditorsTabsSlideAndKeepWhatWasTyped() = withEditor { _, _ ->
        field("Display Name (Unique)").performTextInput("Slide fixture")
        composeTestRule.mainClock.autoAdvance = false
        composeTestRule.onNodeWithTag("serverForm.tab.credentials").performClick()
        composeTestRule.mainClock.advanceTimeBy(120)
        composeTestRule.onNode(hasText("Display Name (Unique)") and hasSetTextAction()).assertExists("the tab left is gone at once")
        composeTestRule.onNode(hasText("SSH Username") and hasSetTextAction()).assertExists("the tab tapped is not there yet")
        composeTestRule.mainClock.autoAdvance = true
        composeTestRule.waitForIdle()
        // Gone, with the focus it had: the keyboard must not type into a field out of sight.
        composeTestRule.onNode(hasText("Display Name (Unique)") and hasSetTextAction()).assertDoesNotExist()
        composeTestRule.onNodeWithTag("serverForm.tab.connection").performClick()
        field("Display Name (Unique)").assertTextContains("Slide fixture")
    }

    /** A password typed under password sign-in must not be stored when the host switches to a key. */
    @Test
    fun typingAPasswordThenSwitchingToKeyStoresNoPassword() {
        runBlocking {
            repository().insertKey(
                SshKeyEntity(
                    alias = "authfixkey",
                    keyType = "ED25519",
                    privateKey = "fixture-private-key",
                    publicKey = "fixture-public-key",
                    fingerprint = "fixture-fingerprint",
                ),
            )
        }
        withEditor { model, _ ->
            field("Display Name (Unique)").performTextInput("Key switch fixture")
            field("IP Address / Hostname").performTextInput("keyswitch.invalid")
            composeTestRule.onNodeWithText("Credentials").performClick()
            field("SSH Username").performTextInput("fixture-user")
            field("SSH Password").performTextInput("typedpass123")

            composeTestRule.onNodeWithTag("addHost.auth.key").performClick()
            composeTestRule.waitUntil(10_000) {
                composeTestRule.onAllNodesWithText("authfixkey").fetchSemanticsNodes().isNotEmpty()
            }
            composeTestRule.onNodeWithText("authfixkey").performClick()

            composeTestRule.onNodeWithText("Save Server").performClick()
            awaitText("Save without testing?")
            composeTestRule.onNodeWithText("Save anyway").performClick()

            composeTestRule.waitUntil(10_000) {
                model.servers.value.any { it.name == "Key switch fixture" }
            }
            val saved = model.servers.value.first { it.name == "Key switch fixture" }
            check(saved.authType == "key") { "saved as ${saved.authType}, not key sign-in" }
            check(saved.authPassword.isNullOrEmpty()) {
                "a key host stored a password: switching sign-in method must clear it"
            }
        }
    }

    /** An SSH jump with no jump host must not save (it used to dial the target directly). */
    @Test
    fun jumpHostWithABlankProxyHostIsRefusedOnSave() = withEditor { model, _ ->
        field("Display Name (Unique)").performTextInput("Proxy draft fixture")
        field("IP Address / Hostname").performTextInput("proxydraft.invalid")
        composeTestRule.onNodeWithText("Credentials").performClick()
        field("SSH Username").performTextInput("fixture-user")
        composeTestRule.onNodeWithText("Advanced").performClick()
        // The proxy chips sit far down the scrolling Advanced tab: scroll one into view first.
        composeTestRule.onNodeWithText("SSH Jump").performScrollTo()
        composeTestRule.onNodeWithText("SSH Jump").performClick()

        composeTestRule.onNodeWithText("Save Server").performClick()

        awaitText("Proxy host is required.")
        check(model.servers.value.none { it.name == "Proxy draft fixture" }) {
            "a host with an incomplete proxy was saved"
        }
    }

    /**
     * A linked host keeps the address its jump host had when it was picked. What the form says goes
     * through Cloudflare Access must be the jump host's address now, which is what is dialled.
     */
    @Test
    fun aLinkedHostShowsItsJumpHostsAddressNowForAccess() {
        val linked = runBlocking {
            val repo = repository()
            val settings = CloudflareAccessSettings("ssh.example.com", "fixture-id", "fixture-value")
            val tunnel = repo.insertTunnel(TunnelEntity(name = "Edge", kind = TunnelKinds.CLOUDFLARE_ACCESS, config = settings.toConfig()))
            val jump = repo.insertServer(ServerEntity(name = "Access bastion", host = "bastion.invalid", username = "fixture-user")).toInt()
            val id = repo.insertServer(
                ServerEntity(
                    name = "Behind the bastion", host = "inner.invalid", username = "fixture-user", tunnelId = tunnel,
                    proxyType = "ssh", proxyHost = "bastion.invalid", proxyPort = 22, proxyUser = "fixture-user", jumpHostId = jump,
                ),
            ).toInt()
            repo.updateServer(repo.getServerById(jump)!!.copy(host = "ssh.example.com"))
            repo.getServerById(id)!!
        }
        withEditor(serverToEdit = linked) { model, _ ->
            composeTestRule.onNodeWithText("Advanced").performClick()
            awaitAccessText("Reaches this host’s proxy or jump host, ssh.example.com, through Cloudflare Access.")

            // Moved away again while the form is open: that address is not in the tunnel.
            runBlocking { repository().run { updateServer(getServerById(linked.jumpHostId!!)!!.copy(host = "moved.invalid")) } }
            composeTestRule.waitUntil(10_000) { model.servers.value.any { it.host == "moved.invalid" } }
            awaitAccessText(
                "This host’s proxy or jump host, “moved.invalid”, is not one of this tunnel’s Access hostnames, so this cannot connect. " +
                    "Add it to the tunnel under Tools → VPN tunnels, or change the proxy or jump host.",
            )

            // On the same tunnel it is dialled at the hostname it names there, and the form says so.
            runBlocking {
                repository().run { updateServer(getServerById(linked.jumpHostId!!)!!.copy(tunnelId = linked.tunnelId, tunnelHost = "ssh.example.com")) }
            }
            awaitAccessText("Reaches this host’s proxy or jump host, ssh.example.com, through Cloudflare Access.")
            composeTestRule.onNodeWithTag("serverForm.jump.tunnelHost").assertTextEquals("Through the VPN tunnel it is reached at ssh.example.com.")
        }
    }

    /** Unlinking copies the jump host's plain address; a host that connects to that address already loses nothing by it. */
    @Test
    fun unlinkingADirectHostSaysWhichAddressItKeeps() = assertUnlinkNote(onItsTunnel = false)

    /** A host dialled at its jump host's tunnel address is told that it may stop connecting. */
    @Test
    fun unlinkingAHostOnItsJumpHostsTunnelSaysItMayStopConnecting() = assertUnlinkNote(onItsTunnel = true)

    private fun assertUnlinkNote(onItsTunnel: Boolean) {
        val linked = runBlocking {
            val repo = repository()
            val tunnel = repo.insertTunnel(TunnelEntity(name = "Home", kind = TunnelKinds.WIREGUARD, config = ""))
            val jumpId = repo.insertServer(
                ServerEntity(
                    name = "Unlink bastion", host = "bastion.invalid", port = 2203, username = "fixture-user",
                    tunnelId = tunnel, tunnelHost = "bastion.tunnel.invalid",
                ),
            ).toInt()
            val id = repo.insertServer(
                ServerEntity(
                    name = "Unlink inner", host = "inner.invalid", username = "fixture-user", tunnelId = tunnel.takeIf { onItsTunnel },
                    proxyType = "ssh", proxyHost = "bastion.invalid", proxyPort = 2203, jumpHostId = jumpId,
                ),
            ).toInt()
            repo.getServerById(id)!!
        }
        withEditor(serverToEdit = linked) { model, _ ->
            composeTestRule.waitUntil(10_000) { model.servers.value.any { it.id == linked.id } }
            composeTestRule.onNodeWithText("Advanced").performClick()
            val note = composeTestRule.onNodeWithTag("serverForm.jump.unlinkNote").performScrollTo()
            note.assertTextContains("bastion.invalid", substring = true)
            note.assertTextContains("password is not copied", substring = true)
            val warns = composeTestRule.onAllNodesWithText("may no longer connect", substring = true).fetchSemanticsNodes().isNotEmpty()
            check(warns == onItsTunnel) { "the tunnel address warning is ${if (warns) "shown" else "missing"}" }
            composeTestRule.onNodeWithTag("serverForm.jump.unlink").performScrollTo().performClick()
            composeTestRule.waitUntil(10_000) {
                composeTestRule.onAllNodes(hasTestTag("serverForm.jump.unlinkNote")).fetchSemanticsNodes().isEmpty()
            }
        }
    }

    /**
     * Editing a jump host so its Access tunnel no longer reaches it warns before anything is
     * saved, naming the hosts behind it: Cancel keeps the saved row, Save anyway saves the change.
     */
    @Test
    fun editingAJumpHostThatCutsOffTheHostsBehindItWarnsBeforeSave() {
        val (jump, tunnelId, innerId) = runBlocking {
            val repo = repository()
            val settings = CloudflareAccessSettings("ssh.example.com", "fixture-id", "fixture-value")
            val tunnel = repo.insertTunnel(TunnelEntity(name = "Edge", kind = TunnelKinds.CLOUDFLARE_ACCESS, config = settings.toConfig()))
            val jumpId = repo.insertServer(
                ServerEntity(
                    name = "Cut bastion", host = "bastion.invalid", username = "fixture-user",
                    tunnelId = tunnel, tunnelHost = "ssh.example.com",
                ),
            ).toInt()
            val innerId = repo.insertServer(
                ServerEntity(
                    name = "Cut inner", host = "inner.invalid", username = "fixture-user", tunnelId = tunnel,
                    proxyType = "ssh", proxyHost = "bastion.invalid", proxyPort = 22, jumpHostId = jumpId,
                ),
            ).toInt()
            Triple(repo.getServerById(jumpId)!!, tunnel, innerId)
        }
        withEditor(serverToEdit = jump) { model, _ ->
            composeTestRule.waitUntil(10_000) { model.accessHostnames.value != null && model.servers.value.any { it.id == innerId } }
            composeTestRule.onNodeWithText("Advanced").performClick()
            composeTestRule.onNodeWithTag("host.tunnel.none").performScrollTo().performClick()

            composeTestRule.onNodeWithText("Update Server").performClick()
            composeTestRule.waitUntil(10_000) {
                composeTestRule.onAllNodes(hasTestTag("serverForm.jumpCutOff.dialog")).fetchSemanticsNodes().isNotEmpty()
            }
            check(composeTestRule.onAllNodesWithText("Cut inner", substring = true).fetchSemanticsNodes().isNotEmpty()) {
                "the warning does not name the host behind the jump host"
            }
            composeTestRule.onNodeWithTag("serverForm.jumpCutOff.cancel").performClick()
            composeTestRule.waitForIdle()
            check(model.servers.value.first { it.id == jump.id }.tunnelId == tunnelId) { "Cancel saved the change" }

            composeTestRule.onNodeWithText("Update Server").performClick()
            composeTestRule.waitUntil(10_000) {
                composeTestRule.onAllNodes(hasTestTag("serverForm.jumpCutOff.dialog")).fetchSemanticsNodes().isNotEmpty()
            }
            composeTestRule.onNodeWithTag("serverForm.jumpCutOff.save").performClick()
            // The existing save-without-testing confirmation still follows: it is not weakened.
            composeTestRule.waitUntil(10_000) {
                composeTestRule.onAllNodes(hasTestTag("serverForm.unverified.dialog")).fetchSemanticsNodes().isNotEmpty()
            }
            composeTestRule.onNodeWithText("Save anyway").performClick()
            composeTestRule.waitUntil(10_000) { model.servers.value.first { it.id == jump.id }.tunnelId == null }
        }
    }

    /** The name label says unique: renaming onto another host's name, in any case, is refused. */
    @Test
    fun renamingAHostToAnotherHostsNameInAnotherCaseIsRefused() {
        val bravo = runBlocking {
            val repo = repository()
            repo.insertServer(
                ServerEntity(name = "Alpha fixture", host = "alpha.invalid", username = "fixture-user", authPassword = "alphapass123"),
            )
            val bravoId = repo.insertServer(
                ServerEntity(name = "Bravo fixture", host = "bravo.invalid", username = "fixture-user", authPassword = "bravopass123"),
            )
            repository().getServerById(bravoId.toInt())!!
        }
        withEditor(serverToEdit = bravo) { model, _ ->
            field("Display Name (Unique)").performTextReplacement("ALPHA FIXTURE")
            composeTestRule.onNodeWithText("Update Server").performClick()

            awaitText("already exists")
            val saved = model.servers.value.first { it.id == bravo.id }
            check(saved.name == "Bravo fixture") { "the rename went through as ${saved.name}" }
        }
    }

    /** A host whose key was deleted after it was saved cannot be re-saved until another key is picked. */
    @Test
    fun savingAHostWhoseKeyWasDeletedIsRefusedNamingTheKey() {
        val dangling = runBlocking {
            val repo = repository()
            val id = repo.insertServer(
                ServerEntity(
                    name = "Dangling key fixture", host = "dangling.invalid", username = "fixture-user",
                    authType = "key", authKeyAlias = "gonekey",
                ),
            )
            repo.getServerById(id.toInt())!!
        }
        withEditor(serverToEdit = dangling) { model, _ ->
            composeTestRule.onNodeWithText("Update Server").performClick()

            awaitText("gonekey")
            awaitText("no longer exists")
            check(composeTestRule.onAllNodes(hasTestTag("serverForm.unverified.dialog")).fetchSemanticsNodes().isEmpty()) {
                "Save went on to the save-without-testing question with a deleted key"
            }
            composeTestRule.waitUntil(10_000) { model.servers.value.any { it.id == dangling.id } }
            val saved = model.servers.value.first { it.id == dangling.id }
            check(saved.authKeyAlias == "gonekey") { "the refused save changed the stored key to ${saved.authKeyAlias}" }
        }
    }

    /** A stored password this phone can no longer decrypt warns in the editor instead of showing blank-as-if-none. */
    @Test
    fun editingAHostWhoseStoredPasswordIsUnreadableWarnsToRetypeIt() {
        val unreadable = runBlocking {
            val repo = repository()
            val id = repo.insertServer(
                ServerEntity(
                    name = "Unreadable password fixture", host = "unreadablepw.invalid",
                    username = "fixture-user", authType = "password", authPassword = "fixture-secret",
                ),
            ).toInt()
            val db = AppDatabase.getDatabase(ApplicationProvider.getApplicationContext<Application>())
            val raw = db.serverDao().getServerById(id)!!
            db.serverDao().updateServer(raw.copy(authPassword = "enc:v1:AAAAcorruptAAAA"))
            repo.getServerById(id)!!
        }
        check(unreadable.authPasswordUnreadable) { "fixture must read back flagged unreadable" }
        withEditor(serverToEdit = unreadable) { _, _ ->
            composeTestRule.onNodeWithText("Credentials").performClick()
            awaitText("unreadable on this phone")
            check(composeTestRule.onAllNodesWithText("A password is saved").fetchSemanticsNodes().isEmpty()) {
                "the editor presented an unreadable password as a usable saved one"
            }
        }
    }

    /** Same refusal for a host whose credential profile was deleted after it was saved. */
    @Test
    fun savingAHostWhoseProfileWasDeletedIsRefusedNamingIt() {
        val dangling = runBlocking {
            val repo = repository()
            val profileId = repo.insertProfile(
                CredentialProfileEntity(
                    profileName = "Deleted profile", username = "fixture-user",
                    authType = "password", password = "fixture-profile-secret",
                ),
            ).toInt()
            val hostId = repo.insertServer(
                ServerEntity(
                    name = "Dangling profile fixture", host = "danglingprofile.invalid", username = "",
                    authType = "profile", authProfileId = profileId,
                ),
            )
            val host = repo.getServerById(hostId.toInt())!!
            // The repository refuses to delete a profile a host uses; the dangling state comes only
            // from data saved before that (or a partial restore), so it is made under the repository.
            val db = AppDatabase.getDatabase(ApplicationProvider.getApplicationContext<Application>())
            db.credentialProfileDao().deleteProfile(db.credentialProfileDao().getProfileById(profileId)!!)
            host
        }
        withEditor(serverToEdit = dangling) { model, _ ->
            composeTestRule.onNodeWithText("Update Server").performClick()

            awaitText("no longer exists")
            check(composeTestRule.onAllNodes(hasTestTag("serverForm.unverified.dialog")).fetchSemanticsNodes().isEmpty()) {
                "Save went on to the save-without-testing question with a deleted profile"
            }
            composeTestRule.waitUntil(10_000) { model.servers.value.any { it.id == dangling.id } }
            val saved = model.servers.value.first { it.id == dangling.id }
            check(saved.authProfileId == dangling.authProfileId) { "the refused save changed the stored profile" }
        }
    }

    /**
     * A persistent host's control-mode switch, shown only while persistent sessions are on,
     * persists on save as the host's stored choice, and its "i" opens the explanation.
     */
    @Test
    fun theControlModeSwitchOnAPersistentHostPersistsOnSave() {
        val host = runBlocking {
            val repo = repository()
            val id = repo.insertServer(
                ServerEntity(
                    name = "Control mode fixture", host = "control.invalid", username = "fixture-user",
                    persistentSession = true, tmuxControlMode = false,
                ),
            ).toInt()
            repo.getServerById(id)!!
        }
        withEditor(serverToEdit = host) { model, _ ->
            composeTestRule.onNodeWithText("Advanced").performClick()
            val controlMode = composeTestRule.onNodeWithTag("server.tmuxControlMode")
            controlMode.performScrollTo().assertIsOff()
            composeTestRule.onNodeWithText("Start new sessions in control mode").assertExists()

            composeTestRule.onAllNodesWithTag(INFO_HINT_TAG)[0].performScrollTo()
            composeTestRule.onAllNodesWithTag(INFO_HINT_TAG)[0].performClick()
            composeTestRule.waitUntil(10_000) {
                composeTestRule.onAllNodesWithTag(INFO_HINT_TEXT_TAG).fetchSemanticsNodes().isNotEmpty() &&
                    composeTestRule.onAllNodesWithText("Keeps every line of output", substring = true).fetchSemanticsNodes().isNotEmpty()
            }
            composeTestRule.onNodeWithText("Close").performClick()
            composeTestRule.waitForIdle()

            // Turning persistent sessions off hides the switch; back on brings it back as it was.
            composeTestRule.onNodeWithTag("server.persistent").performScrollTo().performClick()
            composeTestRule.waitForIdle()
            check(composeTestRule.onAllNodesWithTag("server.tmuxControlMode").fetchSemanticsNodes().isEmpty()) {
                "the control-mode switch showed while persistent sessions were off"
            }
            composeTestRule.onNodeWithTag("server.persistent").performClick()
            composeTestRule.waitUntil(10_000) {
                composeTestRule.onAllNodesWithTag("server.tmuxControlMode").fetchSemanticsNodes().isNotEmpty()
            }

            composeTestRule.onNodeWithTag("server.tmuxControlMode").performScrollTo().assertIsOff().performClick()
            composeTestRule.onNodeWithTag("server.tmuxControlMode").assertIsOn()
            composeTestRule.onNodeWithText("Update Server").performClick()
            composeTestRule.waitUntil(10_000) {
                model.servers.value.firstOrNull { it.id == host.id }?.tmuxControlMode == true
            }
            val saved = model.servers.value.first { it.id == host.id }
            check(saved.tmuxControlMode == true && model.tmuxControlModeFor(saved)) {
                "the switch did not persist as the host's choice: ${saved.tmuxControlMode}"
            }
        }
    }

    /**
     * A stored proxy command is not the editor's to clear: no connect path reads it any more, but
     * old backups still carry it, so editing a host must leave the stored value alone.
     */
    @Test
    fun editingAHostKeepsItsStoredProxyCommand() {
        val legacy = runBlocking {
            val repo = repository()
            val id = repo.insertServer(
                ServerEntity(
                    name = "Legacy proxy fixture", host = "legacyproxy.invalid", username = "fixture-user",
                    proxyCommand = "ssh -W %h:%p jump.invalid",
                ),
            )
            repo.getServerById(id.toInt())!!
        }
        withEditor(serverToEdit = legacy) { model, _ ->
            field("Display Name (Unique)").performTextReplacement("Legacy proxy renamed")
            composeTestRule.onNodeWithText("Update Server").performClick()
            composeTestRule.waitUntil(10_000) {
                model.servers.value.firstOrNull { it.id == legacy.id }?.name == "Legacy proxy renamed"
            }
            val saved = model.servers.value.first { it.id == legacy.id }
            org.junit.Assert.assertEquals(
                "editing a host cleared a stored proxy command that old backups restore",
                "ssh -W %h:%p jump.invalid",
                saved.proxyCommand,
            )
        }
    }

    /**
     * A host with no stored control-mode choice says it follows Settings' default, and an
     * explicit choice replaces that line.
     */
    @Test
    fun theControlModeSwitchSaysWhenItFollowsTheSettingsDefault() {
        val host = runBlocking {
            val repo = repository()
            val id = repo.insertServer(
                ServerEntity(
                    name = "Control default fixture", host = "controldefault.invalid", username = "fixture-user",
                    persistentSession = true, tmuxControlMode = null,
                ),
            ).toInt()
            repo.getServerById(id)!!
        }
        withEditor(serverToEdit = host) { _, _ ->
            composeTestRule.onNodeWithText("Advanced").performClick()
            composeTestRule.onNodeWithTag("server.tmuxControlMode").performScrollTo().assertIsOff()
            composeTestRule.onNodeWithText("Follows default (Settings)").assertExists()

            composeTestRule.onNodeWithTag("server.tmuxControlMode").performClick()
            composeTestRule.waitForIdle()
            composeTestRule.onNodeWithTag("server.tmuxControlMode").assertIsOn()
            check(composeTestRule.onAllNodesWithText("Follows default (Settings)").fetchSemanticsNodes().isEmpty()) {
                "the switch still says it follows the default after an explicit choice"
            }
        }
    }


    /**
     * Rotation keeps the typed form (non-secret fields) but never the typed password.
     * Robolectric's activity-scenario recreation does not carry the compose rule's saved-state
     * registry into a re-presented hierarchy, so rotation is simulated through the exact
     * contract a real recreation uses: performSave on the saveable registry (what the activity
     * wrapper parcels into its saved-instance-state Bundle), dispose the composition, and
     * restore those values into a fresh registry over the same content.
     */
    @Test
    fun rotationKeepsTheFormFieldsButNotTheTypedPassword() =
        withEditor(rotationRegistry = EditorSaveableRegistry()) { _, _ ->
        field("Display Name (Unique)").performTextInput("Rotation fixture")
        field("IP Address / Hostname").performTextInput("rotation.invalid")
        composeTestRule.onNodeWithText("Credentials").performClick()
        field("SSH Username").performTextInput("fixture-user")
        field("SSH Password").performTextInput("rotationpass123")

        simulateRotation()

        composeTestRule.onNodeWithText("Connection").performClick()
        org.junit.Assert.assertEquals("Rotation fixture", editableText("Display Name (Unique)"))
        org.junit.Assert.assertEquals("rotation.invalid", editableText("IP Address / Hostname"))
        composeTestRule.onNodeWithText("Credentials").performClick()
        org.junit.Assert.assertEquals("fixture-user", editableText("SSH Username"))
        org.junit.Assert.assertEquals("", editableText("SSH Password"))
    }

    private var open by mutableStateOf(true)
    private var editorDialog: Dialog? = null

    /** Back, as the system sends it to the editor's window. */
    private fun backOnEditor() {
        val dialog = checkNotNull(editorDialog) { "the editor's dialog was not found" }
        composeTestRule.runOnUiThread { dialog.onBackPressed() }
        composeTestRule.waitForIdle()
    }

    private fun field(label: String): SemanticsNodeInteraction =
        composeTestRule.onNode(hasSetTextAction() and hasText(label))

    /** The text typed into the field labelled [label] (assertTextEquals would include the label). */
    private fun editableText(label: String): String =
        field(label).fetchSemanticsNode().config[SemanticsProperties.EditableText].text

    private fun awaitText(text: String) {
        composeTestRule.waitUntil(10_000) {
            composeTestRule.onAllNodesWithText(text, substring = true).fetchSemanticsNodes().isNotEmpty()
        }
    }

    /** Waits for what the form says about the Access tunnel picked, and on a timeout names what it says instead. */
    private fun awaitAccessText(expected: String) {
        fun shown() = composeTestRule.onAllNodes(hasTestTag("host.access.uses") or hasTestTag("host.access.problem"))
            .fetchSemanticsNodes().flatMap { it.config[SemanticsProperties.Text] }.map { it.text }
        try {
            composeTestRule.waitUntil(10_000) { shown() == listOf(expected) }
        } catch (e: ComposeTimeoutException) {
            throw AssertionError("the form should say \"$expected\" but says ${shown()}", e)
        }
    }

    /** Waits for the editor to show, and keeps its dialog window for [backOnEditor]. */
    private fun captureEditor() {
        composeTestRule.waitUntil(10_000) {
            composeTestRule.onAllNodes(hasSetTextAction() and hasText("Display Name (Unique)")).fetchSemanticsNodes().isNotEmpty()
        }
        editorDialog = ShadowDialog.getLatestDialog()
    }

    private fun repository(): AppRepository =
        AppRepository(AppDatabase.getDatabase(ApplicationProvider.getApplicationContext<Application>()))

    /** The saveable registry the editor is composed under in [withEditor], swapped by [simulateRotation]. */
    private val editorRotationRegistry = mutableStateOf<EditorSaveableRegistry?>(null)

    /** A rotation, through the saveable registry: save it, dispose the editor, restore it. */
    private fun simulateRotation() {
        val saved = checkNotNull(editorRotationRegistry.value) { "rotation without a registry" }.save()
        // Closing the editor takes AddServerSheet out of composition (its saveable registrations
        // go with it), as activity destruction would; reopening it under the restored registry
        // consumes the saved values. (The rule itself allows only one setContent per activity.)
        open = false
        composeTestRule.waitForIdle()
        editorRotationRegistry.value = EditorSaveableRegistry(saved)
        open = true
        composeTestRule.waitForIdle()
        editorDialog = ShadowDialog.getLatestDialog()
    }

    /**
     * A stand-in for the activity's saveable registry: [SaveableStateRegistry.performSave] here
     * is what the activity wrapper parcels into the saved-instance-state Bundle on recreation.
     */
    private class EditorSaveableRegistry(restored: Map<String, List<Any?>> = emptyMap()) {
        val registry: SaveableStateRegistry = SaveableStateRegistry(restored) { true }
        fun save(): Map<String, List<Any?>> = registry.performSave()
    }

    private fun withEditor(
        serverToEdit: ServerEntity? = null,
        rotationRegistry: EditorSaveableRegistry? = null,
        body: (AppViewModel, RecordingHost) -> Unit,
    ) {
        assumeFalse(
            "Robolectric native runtime is not available on Linux aarch64 hosts.",
            System.getProperty("os.name").equals("Linux", ignoreCase = true) &&
                System.getProperty("os.arch").equals("aarch64", ignoreCase = true),
        )
        val main = Executors.newSingleThreadExecutor().asCoroutineDispatcher()
        Dispatchers.setMain(main)
        val store = ViewModelStore()
        val transport = RecordingHost()
        try {
            val application = ApplicationProvider.getApplicationContext<Application>()
            val model = runBlocking { withContext(main) { AppViewModel(application, transport) } }
            store.put("test", model)
            open = true
            editorRotationRegistry.value = rotationRegistry
            val content: @Composable () -> Unit = {
                MyApplicationTheme {
                    CompositionLocalProvider(LocalLifecycleOwner provides AnyThreadLifecycle) {
                        val holder = editorRotationRegistry.value
                        if (holder != null) {
                            CompositionLocalProvider(LocalSaveableStateRegistry provides holder.registry) {
                                if (open) AddServerSheet(model, serverToEdit = serverToEdit, onDismiss = { open = false })
                            }
                        } else if (open) {
                            AddServerSheet(model, serverToEdit = serverToEdit, onDismiss = { open = false })
                        }
                    }
                }
            }
            composeTestRule.setContent(content)
            captureEditor()
            body(model, transport)
        } finally {
            runBlocking {
                try {
                    clearViewModelsAndAwaitTerminalJobs(store, main)
                } finally {
                    Dispatchers.resetMain()
                    main.close()
                }
            }
        }
    }

    /** Answers every connection test with a refusal, and records what it was asked to test. */
    private class RecordingHost : SshTransport {
        val tested: MutableList<SshCredentials> = Collections.synchronizedList(mutableListOf())

        override suspend fun exec(creds: SshCredentials, command: String, stdin: String?): String = ""

        override suspend fun execStream(
            creds: SshCredentials,
            command: String,
            stdin: String?,
            onChunk: suspend (String) -> Unit,
        ): String = ""

        override suspend fun testConnection(creds: SshCredentials): String? {
            tested += creds
            return "refused by the fixture"
        }

        override suspend fun openShell(
            creds: SshCredentials,
            cols: Int,
            rows: Int,
            onPhaseChange: ((String) -> Unit)?,
        ): TerminalSession = IdleShell()
    }
}
