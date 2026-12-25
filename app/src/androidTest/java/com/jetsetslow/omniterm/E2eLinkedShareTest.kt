package com.jetsetslow.omniterm

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.lifecycle.ViewModelProvider
import androidx.test.platform.app.InstrumentationRegistry
import com.jetsetslow.omniterm.data.AppDatabase
import com.jetsetslow.omniterm.data.AppRepository
import com.jetsetslow.omniterm.data.CredentialProfileEntity
import com.jetsetslow.omniterm.data.NetworkShareEntity
import com.jetsetslow.omniterm.data.ServerEntity
import com.jetsetslow.omniterm.data.shares.ShareHostLinks
import com.jetsetslow.omniterm.ui.AppViewModel
import com.jetsetslow.omniterm.ui.BroadcastResultItem
import com.jetsetslow.omniterm.ui.BroadcastStatus
import com.jetsetslow.omniterm.ui.Screen
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test

/**
 * What a saved host's own sign-in gives to other screens, on real sign-ins to the repository's
 * fixtures (`direct`, the `bastion` that asks its login for a sudo password, and `internal-a`, which
 * only the bastion reaches):
 * - an SFTP share linked to a host lists that host's files with the host's password, with its key
 *   and through its jump host; after the host's port or user is edited the share follows; after the
 *   host is deleted the share asks for a login and connects to nothing;
 * - a host with no sudo password of its own runs a Fleet command as root with its credential
 *   profile's; with none, or a wrong one, the result offers to add or change it, and the host
 *   editor opens over the results with the field ready to type in.
 *
 * Run with `./scripts/test-hosts.sh suite E2eLinkedShareTest omniterm_e2e_linked_share=yes host
 * second_port user pass`. A two-step sign-in is not covered: no fixture asks for a code. Everything
 * it adds, here and on the fixtures, is removed again.
 */
class E2eLinkedShareTest {
    @get:Rule val composeRule = createAndroidComposeRule<MainActivity>()

    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext
    private val repository by lazy { AppRepository(AppDatabase.getDatabase(context)) }
    private val stamp = System.currentTimeMillis().toString().takeLast(6)
    private val folder = "/tmp/omniterm-e2e-share-$stamp"
    private val address by lazy { E2eArgs.require("host") }
    private val user by lazy { E2eArgs.require("user") }
    private val pass by lazy { E2eArgs.require("pass") }

    @Test fun aLinkedShareSignsInAsItsHostDoesAndFollowsIt() = withModel { vm ->
        val alias = "E2E linked share $stamp"
        val seeded = mutableListOf<ServerEntity>()
        try {
            val direct = E2eLabHosts.add(vm, DIRECT, address, E2eArgs.require("second_port").toInt(), user, pass)
            val bastion = E2eLabHosts.add(vm, BASTION, address, BASTION_PORT, user, pass)
            val inner = E2eLabHosts.save(
                vm,
                direct.copy(
                    id = 0, name = INNER, host = INTERNAL, port = INTERNAL_PORT,
                    proxyType = "ssh", proxyHost = address, proxyPort = BASTION_PORT, proxyUser = user, jumpHostId = bastion.id,
                ),
            )
            // Each machine's folder holds one file named after it: a listing says which one answered.
            for (host in listOf(direct, bastion, inner)) {
                E2eLabHosts.connectOnce(vm, host)
                // Cleaned up without the saved bastion, which is gone by then.
                seeded += if (host.jumpHostId == null) host else host.copy(jumpHostId = null, proxyPassword = pass)
                vm.executeSshCommand(host, "mkdir -p $folder && touch '$folder/${fileOn(host)}'")
            }

            val share = link(direct)
            assertLists(vm, share, direct, "password")
            assertLists(vm, link(inner), inner, "jump")

            // The same host by key only: its password is gone from it.
            composeRule.runOnUiThread { vm.generateSshKey(alias, "RSA") }
            composeRule.waitUntil(60_000) { runBlocking { repository.getKeyByAlias(alias) } != null }
            val key = repository.getKeyByAlias(alias)!!
            vm.executeSshCommand(direct, "mkdir -p -m 700 ~/.ssh && echo '${key.publicKey.trim()} $alias' >> ~/.ssh/authorized_keys && chmod 600 ~/.ssh/authorized_keys")
            E2eLabHosts.update(vm, stored(direct).copy(authType = "key", authKeyAlias = alias, authPassword = ""))
            assertEquals("no password is left to sign in with", "", stored(direct).authPassword.orEmpty())
            assertLists(vm, share, direct, "key")
            E2eLabHosts.update(vm, stored(direct).copy(authType = "password", authKeyAlias = null, authPassword = pass))

            // The bastion's row goes, so the host may be edited to that machine's port: the same share
            // then lists the other machine. A user it does not know is refused; the right one is not.
            E2eLabHosts.remove(vm, INNER)
            E2eLabHosts.remove(vm, BASTION)
            E2eLabHosts.update(vm, stored(direct).copy(port = BASTION_PORT))
            assertLists(vm, share, bastion, "moved")
            E2eLabHosts.update(vm, stored(direct).copy(username = "$user-not-a-user"))
            val refused = composeRule.browseShare(vm, shown(share), tunnelId = null, tunnelName = null)
            assertTrue("the share still signs in as the host's old user: $refused", refused.isFailure)
            E2eLabHosts.update(vm, stored(direct).copy(username = user))
            assertLists(vm, share, bastion, "moved-back")

            E2eLabHosts.remove(vm, DIRECT)
            composeRule.waitUntil(10_000) { shown(share).hostId == null }
            val left = shown(share)
            assertEquals("no login stays behind", listOf("", "", null), listOf(left.username, left.password.orEmpty(), left.authProfileId))
            assertEquals(ShareHostLinks.needsLoginMessage(left.name), composeRule.testShare(vm, left))
            composeRule.saveScreen("linked-share-needs-login")
            val unopened = composeRule.browseShare(vm, left, tunnelId = null, tunnelName = null)
            assertEquals(ShareHostLinks.needsLoginMessage(left.name), unopened.exceptionOrNull()?.message)
        } finally {
            repository.getAllNetworkShares().filter { it.name.endsWith(stamp) }.forEach { repository.deleteNetworkShare(it) }
            for (host in seeded) runCatching {
                vm.executeSshCommand(host, "rm -rf $folder; f=~/.ssh/authorized_keys; [ ! -f \$f ] || sed -i '/$alias/d' \$f; [ -s \$f ] || rm -f \$f")
            }
            for (name in listOf(INNER, BASTION, DIRECT)) E2eLabHosts.remove(vm, name)
            repository.getKeyByAlias(alias)?.let { repository.deleteKey(it) }
        }
    }

    @Test fun aProfilesSudoPasswordIsUsedAndAMissingOrWrongOneCanBeFixedFromTheResult() = withModel { vm ->
        val profileName = "E2E sudo profile $stamp"
        try {
            repository.insertProfile(CredentialProfileEntity(profileName = profileName, username = user, authType = "password", password = pass))
            val profile = repository.getAllProfiles().single { it.profileName == profileName }
            val added = E2eLabHosts.add(vm, BASTION, address, BASTION_PORT, user, pass)
            E2eLabHosts.connectOnce(vm, added)
            composeRule.waitUntil(10_000) { vm.profiles.value.any { it.id == profile.id } }
            E2eLabHosts.update(vm, stored(added).copy(authType = "profile", authProfileId = profile.id, authPassword = "", sudoPassword = ""))
            composeRule.runOnUiThread { vm.refreshServer(added.id); vm.updateBroadcastInTmux(false); vm.fleetTabIndex = 1; vm.navigateTo(Screen.Fleet) }
            composeRule.waitUntil(60_000) { vm.servers.value.single { it.id == added.id }.status == "online" }

            refusedWithOffer(vm, added, R.string.add_sudo_password, "add")

            saveSudoPassword(vm, profile, "not-the-password")
            refusedWithOffer(vm, added, R.string.change_sudo_password, "change", usesProfile = profileName)

            saveSudoPassword(vm, profile, pass)
            assertEquals("the host has none of its own", "", stored(added).sudoPassword.orEmpty())
            val root = asRoot(vm, added)
            assertEquals("${root.output} ${root.note}", BroadcastStatus.Success, root.status)
            assertEquals("root is user 0: ${root.output}", "0", root.output.trim().lines().last().trim())
        } finally {
            composeRule.runOnUiThread { vm.sudoPasswordHostId = null; vm.cancelPendingSudoAction(); vm.clearBroadcastOutputs() }
            E2eLabHosts.remove(vm, BASTION)
            repository.getAllProfiles().filter { it.profileName == profileName }.forEach { repository.deleteProfile(it) }
        }
    }

    /** sudo refuses on [host]; [offer] in its result opens the host editor over Fleet, ready for the password. */
    private suspend fun refusedWithOffer(vm: AppViewModel, host: ServerEntity, offer: Int, shot: String, usesProfile: String? = null) {
        val result = asRoot(vm, host)
        assertEquals("${result.output} ${result.note}", BroadcastStatus.Failure, result.status)
        val label = context.getString(offer)
        composeRule.waitUntil(15_000) { composeRule.showsNode(hasText(label)) }
        composeRule.saveScreen("linked-sudo-$shot-result")
        composeRule.onNodeWithText(label).performScrollTo().performClick()
        val field = hasSetTextAction() and hasText(context.getString(R.string.sudo_password_optional))
        // The label is a node of its own in the unmerged tree showsNode looks through.
        composeRule.waitUntil(15_000) { composeRule.showsNode(hasText(context.getString(R.string.sudo_password_optional))) }
        composeRule.onNode(field).performScrollTo().assertIsDisplayed()
        usesProfile?.let {
            composeRule.onNodeWithTag("server.sudo.source", useUnmergedTree = true).performScrollTo().assertIsDisplayed()
                .assertTextContains(context.getString(R.string.uses_profile_sudo_password, it))
        }
        composeRule.saveScreen("linked-sudo-$shot-editor")
        composeRule.onNode(field).performTextInput("typed-over-the-results")
        composeRule.waitForIdle()
        // An own password typed here hides the line about the profile's: the text went in.
        composeRule.onNodeWithTag("server.sudo.source", useUnmergedTree = true).assertDoesNotExist()
        composeRule.runOnUiThread { vm.sudoPasswordHostId = null }
        composeRule.waitUntil(10_000) { !composeRule.showsNode(field) }
    }

    /** Saves [profile] with [password] for sudo, as its edit dialog does. */
    private fun saveSudoPassword(vm: AppViewModel, profile: CredentialProfileEntity, password: String) {
        var saved: Pair<Boolean, String>? = null
        composeRule.runOnUiThread {
            vm.updateCredentialProfile(profile, profile.profileName, profile.username, "", newSudoPassword = password) { ok, message -> saved = ok to message }
        }
        composeRule.waitUntil(15_000) { saved != null }
        assertTrue(saved!!.second, saved!!.first)
    }

    private suspend fun asRoot(vm: AppViewModel, host: ServerEntity): BroadcastResultItem {
        composeRule.runOnUiThread { vm.clearBroadcastOutputs(); vm.runFleetBroadcast("id -u", listOf(host.id), sudo = true) }
        return composeRule.answerSudoBroadcast(vm, host.id)
    }

    /** Saves an SFTP share of [folder] linked to [host], as the form does; its id. */
    private fun link(host: ServerEntity): Int =
        runBlocking { repository.insertNetworkShare(NetworkShareEntity(name = "E2E ${host.name} $stamp", protocol = "SFTP", address = "", sharePath = folder, hostId = host.id)) }.toInt()

    /** The share tests online and lists the file only [machine] has. */
    private fun assertLists(vm: AppViewModel, shareId: Int, machine: ServerEntity, shot: String) {
        val share = shown(shareId)
        val message = composeRule.testShare(vm, share)
        assertTrue("$shot: $message", message.startsWith("${share.name}: online"))
        val names = composeRule.browseShare(vm, share, tunnelId = null, tunnelName = null, shot = "linked-share-$shot")
        assertEquals("$shot: $names", listOf(fileOn(machine)), names.getOrThrow().filter { it.startsWith("on-") })
    }

    private fun fileOn(host: ServerEntity) = "on-${host.name.substringAfterLast(' ')}.txt"

    private fun shown(shareId: Int): NetworkShareEntity =
        runBlocking { repository.getAllNetworkShares() }.single { it.id == shareId }

    private suspend fun stored(host: ServerEntity): ServerEntity = repository.getServerById(host.id)!!

    private fun withModel(body: suspend (AppViewModel) -> Unit) {
        assumeTrue(E2eArgs.on("omniterm_e2e_linked_share"))
        val vm = ViewModelProvider(composeRule.activity)[AppViewModel::class.java]
        composeRule.runOnUiThread { vm.isAppLocked = false }
        val screenshotsBlocked = composeRule.allowE2eScreenshots(vm)
        val tmux = vm.broadcastInTmux
        val screen = vm.currentScreen
        try {
            runBlocking { body(vm) }
        } finally {
            composeRule.runOnUiThread { vm.updateBroadcastInTmux(tmux); vm.dismissNetworkShareMessage(); vm.navigateTo(screen) }
            composeRule.blockE2eScreenshots(vm, screenshotsBlocked)
        }
    }

    private companion object {
        const val DIRECT = "E2E Linked Direct"
        const val BASTION = "E2E Linked Bastion"
        const val INNER = "E2E Linked Inner"
        const val BASTION_PORT = 2203
        const val INTERNAL = "omniterm-test-internal-a"
        const val INTERNAL_PORT = 2222
    }
}
