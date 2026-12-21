package com.jetsetslow.omniterm

import android.app.Application
import androidx.lifecycle.ViewModelStore
import androidx.test.core.app.ApplicationProvider
import com.jetsetslow.omniterm.data.AppDatabase
import com.jetsetslow.omniterm.data.AppRepository
import com.jetsetslow.omniterm.data.ServerEntity
import com.jetsetslow.omniterm.data.WolTargetEntity
import com.jetsetslow.omniterm.data.ssh.SshCredentials
import com.jetsetslow.omniterm.data.ssh.SshTransport
import com.jetsetslow.omniterm.data.ssh.TerminalSession
import com.jetsetslow.omniterm.ui.AppViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExecutorCoroutineDispatcher
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.SocketTimeoutException
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors

/**
 * Sending a magic packet through the view model: the bytes on a loopback socket are the real
 * packet (102 bytes, 108 with a SecureOn password), an invalid target reports failure and
 * sends nothing, and a second wake while one is in flight is told so instead of vanishing.
 * Saving validates in the open: the error comes back to the caller and no row is written.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class WakeOnLanRobolectricTest {
    @get:Rule val keystore = TestAndroidKeyStore()

    private val mac = "00:11:22:33:44:55"
    private val macBytes = byteArrayOf(0x00, 0x11, 0x22, 0x33, 0x44, 0x55)

    @Test
    fun thePacketOnTheWireIsTheMagicPacket() = withModel { model, _ ->
        receiver().use { socket ->
            val results = CopyOnWriteArrayList<Boolean>()
            withContext(main) { model.triggerWol(target(port = socket.localPort)) { results.add(it) } }
            waitForResult(results)
            assertEquals(listOf(true), results.toList())
            val packet = receive(socket)
            assertEquals(102, packet.size)
            assertArrayEquals(ByteArray(6) { 0xff.toByte() }, packet.copyOfRange(0, 6))
            for (repeat in 0 until 16) {
                assertArrayEquals(macBytes, packet.copyOfRange(6 + repeat * 6, 12 + repeat * 6))
            }
        }
    }

    @Test
    fun aSecureOnPasswordAppendsSixBytes() = withModel { model, _ ->
        receiver().use { socket ->
            val results = CopyOnWriteArrayList<Boolean>()
            withContext(main) {
                model.triggerWol(target(port = socket.localPort, secureOn = "a1b2c3d4e5f6")) { results.add(it) }
            }
            waitForResult(results)
            assertEquals(listOf(true), results.toList())
            val packet = receive(socket)
            assertEquals(108, packet.size)
            assertArrayEquals(
                byteArrayOf(0xa1.toByte(), 0xb2.toByte(), 0xc3.toByte(), 0xd4.toByte(), 0xe5.toByte(), 0xf6.toByte()),
                packet.copyOfRange(102, 108),
            )
        }
    }

    @Test
    fun anInvalidTargetReportsFailureAndSendsNothing() = withModel { model, _ ->
        receiver().use { socket ->
            val results = CopyOnWriteArrayList<Boolean>()
            withContext(main) { model.triggerWol(target(port = socket.localPort, mac = "not-a-mac")) { results.add(it) } }
            waitForResult(results)
            assertEquals(listOf(false), results.toList())
            assertNoPacket(socket)

            withContext(main) { model.triggerWol(target(port = socket.localPort, broadcast = "")) { results.add(it) } }
            waitForResult(results, count = 2)
            assertEquals(listOf(false, false), results.toList())
            assertNoPacket(socket)
        }
    }

    @Test
    fun aSecondWakeWhileOneIsInFlightIsToldItDidNotSend() = withModel { model, _ ->
        receiver().use { socket ->
            val results = CopyOnWriteArrayList<Boolean>()
            withContext(main) {
                model.triggerWol(target(port = socket.localPort)) { results.add(it) }
                // wolSendRunning is set synchronously by the first call, so this second wake
                // is refused at once — its callback must fire with false, not be swallowed.
                model.triggerWol(target(port = socket.localPort)) { results.add(it) }
            }
            waitForResult(results, count = 2)
            assertEquals("the retry is refused, the first goes out", listOf(false, true), results.sorted())
            // Only the first wake reached the wire.
            receive(socket)
            assertNoPacket(socket, timeoutMs = 700)
        }
    }

    @Test
    fun savingAnInvalidTargetReturnsTheReasonAndWritesNothing() = withModel { model, repository ->
        val error = withContext(main) { model.addWolTarget("pc", "bad-mac", "192.168.1.255", "", 9, "") }
        assertNotNull(error)
        assertTrue(repository.getAllWolTargets().isEmpty())

        val saved = withContext(main) {
            model.addWolTarget("pc", mac, "192.168.1.255", "127.0.0.1", 9, "", secureOnPassword = "A1B2C3D4E5F6") // gitleaks:allow -- fake SecureOn test-fixture password, not a real credential
        }
        assertNull(saved)
        withTimeout(5_000) {
            while (repository.getAllWolTargets().isEmpty()) delay(50)
        }
        val stored = repository.getAllWolTargets().single()
        assertEquals("a1b2c3d4e5f6", stored.secureOnPassword)

        // An invalid edit is refused the same way, and the stored target is untouched.
        val editError = withContext(main) {
            model.updateWolTarget(stored, "pc", mac, "192.168.1.255", "", 9, "", secureOnPassword = "a1b2")
        }
        assertNotNull(editError)
        delay(300)
        assertEquals("a1b2c3d4e5f6", repository.getAllWolTargets().single().secureOnPassword)
    }

    /**
     * Round-3 N7: the WoL editor draft lives in the ViewModel (WolDialogDraft), so edits —
     * SecureOn included — survive a recomposition/rotation-equivalent re-open, a different
     * target cannot clobber it, save clears it (password included), and dismiss forgets it.
     */
    @Test
    fun wolDialogDraftSurvivesReopenRefusesClobberAndClearsOnSave() = withModel { model, repository ->
        // A routable broadcast (the loopback helper default is refused as a WoL target).
        repository.insertWolTarget(target(port = 9, broadcast = "192.168.1.255"))
        val stored = repository.getAllWolTargets().single()
        withContext(main) {
            assertTrue(model.beginWolDialog(stored, null))
            val opened = model.wolDialogDraft!!
            assertEquals("pc", opened.name)
            assertFalse(opened.isDirty())
            model.updateWolDialogDraft(opened.copy(name = "renamed-pc", secureOnPassword = "a1b2c3d4e5f6")) // gitleaks:allow -- fake test fixture, not a real credential
            assertTrue(model.wolDialogDraft!!.isDirty())
            // Rotation-equivalent: re-opening the same target keeps the edits and the dirty flag.
            assertTrue(model.beginWolDialog(stored, null))
            assertEquals("renamed-pc", model.wolDialogDraft?.name)
            assertEquals("a1b2c3d4e5f6", model.wolDialogDraft?.secureOnPassword)
            assertTrue(model.wolDialogDraft!!.isDirty())
            // A different target cannot silently overwrite the open draft.
            assertFalse(model.beginWolDialog(stored.copy(id = 99, name = "other"), null))
            assertEquals("renamed-pc", model.wolDialogDraft?.name)
            assertTrue(model.wolDialogSaveError.orEmpty().contains("already open"))

            // Save clears the draft (SecureOn included) and persists the edit.
            val saved = kotlinx.coroutines.CompletableDeferred<Boolean>()
            model.saveWolDialogDraft { saved.complete(it) }
            assertEquals(true, withTimeout(10_000) { saved.await() })
            assertNull(model.wolDialogDraft)
            assertNull(model.wolDialogSaveError)

            // A refused save keeps the draft and its reason; dismiss forgets both.
            assertTrue(model.beginWolDialog(null, null))
            model.updateWolDialogDraft(
                model.wolDialogDraft!!.copy(name = "new-pc", mac = "not-a-mac", broadcastIp = "192.168.1.255"),
            )
            val refusedSaved = kotlinx.coroutines.CompletableDeferred<Boolean>()
            model.saveWolDialogDraft { refusedSaved.complete(it) }
            assertEquals(false, withTimeout(10_000) { refusedSaved.await() })
            assertNotNull(model.wolDialogDraft)
            assertNotNull(model.wolDialogSaveError)
            model.dismissWolDialogDraft()
            assertNull(model.wolDialogDraft)
            assertNull(model.wolDialogSaveError)
        }
        withTimeout(10_000) {
            while (repository.getAllWolTargets().singleOrNull()?.name != "renamed-pc") delay(25)
        }
        val savedRow = repository.getAllWolTargets().single()
        assertEquals("renamed-pc", savedRow.name)
        assertEquals("a1b2c3d4e5f6", savedRow.secureOnPassword)
    }

    @Test
    fun hostSetupPrefillsEditorAndReturnsTheSavedTargetForAWakeOffer() = withModel { model, repository ->
        val offered = kotlinx.coroutines.CompletableDeferred<WolTargetEntity>()
        withContext(main) {
            model.beginWolSetupForHost(
                ServerEntity(id = 4, name = "desk", host = "192.168.1.20", username = "admin", status = "offline"),
            )
            val draft = model.wolDialogDraft!!
            assertEquals(4, draft.hostId)
            assertEquals("desk", draft.name)
            assertEquals("192.168.1.20", draft.ipAddress)
            assertEquals("192.168.1.255", draft.broadcastIp)
            assertEquals("9", draft.portText)
            model.updateWolDialogDraft(draft.copy(mac = mac))
            model.saveWolDialogDraft(onNewTarget = { offered.complete(it) }) { }
        }
        val target = withTimeout(10_000) { offered.await() }
        assertTrue(target.id > 0)
        assertEquals(target.id, repository.getAllWolTargets().single().id)
    }

    @Test
    fun anOnlineHostsMacIsReadOverSshAndPrefilled() {
        val transport = MacLookupTransport()
        withModel(transport = transport) { model, _ ->
            withContext(main) {
                model.beginWolSetupForHost(
                    ServerEntity(id = 4, name = "desk", host = "192.168.1.20", username = "admin", status = "online"),
                )
            }
            val filled = clearsOnMainWithin(main, 10_000) { model.wolDialogDraft?.mac.orEmpty().isEmpty() }
            assertTrue("the MAC read over SSH fills the editor (draft=${model.wolDialogDraft})", filled)
            assertEquals("00:11:22:33:44:55", model.wolDialogDraft?.mac)
        }
        assertTrue(transport.commands.contains("ip -o addr show"))
        assertTrue(transport.commands.contains("ip -o link"))
    }

    @Test
    fun severalMacsArePrefilledForPicking() = withModel(
        transport = MacLookupTransport(listOf(
            "uname" to "Linux\n/bin/bash\n",
            "ip -o addr show" to (
                "2: eth0    inet 192.168.1.20/24 brd 192.168.1.255 scope global eth0\\       valid_lft forever preferred_lft forever\n" +
                    "4: br0    inet 192.168.1.20/24 brd 192.168.1.255 scope global br0\\       valid_lft forever preferred_lft forever\n"
                ),
            "ip -o link" to (
                "2: eth0: <BROADCAST,MULTICAST,UP,LOWER_UP> mtu 1500 qdisc fq_codel state UP\\    link/ether 00:11:22:33:44:55 brd ff:ff:ff:ff:ff:ff\n" +
                    "4: br0: <BROADCAST,MULTICAST,UP,LOWER_UP> mtu 1500 qdisc noqueue state UP\\    link/ether 02:42:ac:11:00:02 brd ff:ff:ff:ff:ff:ff\n"
                ),
        )),
    ) { model, _ ->
        withContext(main) {
            model.beginWolSetupForHost(
                ServerEntity(id = 4, name = "desk", host = "192.168.1.20", username = "admin", status = "online"),
            )
        }
        val kept = clearsOnMainWithin(main, 10_000) { model.wolDialogDraft?.macCandidates.orEmpty().size < 2 }
        assertTrue("both MACs are kept for the picker", kept)
        val draft = model.wolDialogDraft
        assertEquals(listOf("00:11:22:33:44:55", "02:42:ac:11:00:02"), draft?.macCandidates)
        // Never picked silently: the field waits for the user's choice.
        assertEquals("", draft?.mac)
        assertEquals(
            ApplicationProvider.getApplicationContext<Application>().getString(R.string.wol_host_mac_several),
            draft?.macNote,
        )
    }

    @Test
    fun theEditorOpensAtOnceSayingTheMacIsBeingRead() {
        val gate = kotlinx.coroutines.CompletableDeferred<Unit>()
        val transport = object : SshTransport by MacLookupTransport() {
            override suspend fun exec(creds: SshCredentials, command: String, stdin: String?): String {
                gate.await()
                return ""
            }
        }
        withModel(transport = transport) { model, _ ->
            withContext(main) {
                model.beginWolSetupForHost(
                    ServerEntity(id = 4, name = "desk", host = "192.168.1.20", username = "admin", status = "online"),
                )
                assertEquals(
                    ApplicationProvider.getApplicationContext<Application>().getString(R.string.wol_host_mac_reading),
                    model.wolDialogDraft?.macNote,
                )
                // The user types while the host is still being asked: that is never overwritten.
                model.updateWolDialogDraft(model.wolDialogDraft!!.copy(mac = "aa:bb:cc:dd:ee:01"))
            }
            gate.complete(Unit)
            val cleared = clearsOnMainWithin(main, 10_000) { model.wolDialogDraft?.macNote.orEmpty().isNotEmpty() }
            assertTrue("the reading note goes once the lookup ends", cleared)
            assertEquals("aa:bb:cc:dd:ee:01", model.wolDialogDraft?.mac)
        }
    }

    @Test
    fun aHostNameThatIsNotAnIpAddressIsNeverPutInARemoteCommand() {
        val transport = MacLookupTransport()
        withModel(transport = transport) { model, _ ->
            withContext(main) {
                model.beginWolSetupForHost(
                    ServerEntity(id = 4, name = "x", host = "x'; calc #.invalid", username = "admin", status = "online"),
                )
            }
            val said = clearsOnMainWithin(main, 10_000) { model.wolDialogDraft?.macNote.orEmpty().let { it.isEmpty() || it.startsWith("Reading") } }
            assertTrue("the lookup ends with a reason", said)
        }
        assertTrue("nothing is run for a name that is not an IP literal", transport.commands.isEmpty())
    }

    @Test
    fun aFailedLookupStillOpensTheEditorAndSaysSo() = withModel(
        transport = MacLookupTransport(listOf("uname" to "Linux\n/bin/bash\n")),
    ) { model, _ ->
        withContext(main) {
            model.beginWolSetupForHost(
                ServerEntity(id = 4, name = "desk", host = "192.168.1.20", username = "admin", status = "online"),
            )
        }
        val said = clearsOnMainWithin(main, 10_000) { model.wolDialogDraft?.macNote.orEmpty().isEmpty() }
        assertTrue("the editor opens with the reason", said)
        assertEquals("", model.wolDialogDraft?.mac)
        assertEquals(
            ApplicationProvider.getApplicationContext<Application>().getString(R.string.wol_host_mac_not_found),
            model.wolDialogDraft?.macNote,
        )
    }

    @Test
    fun aTunneledHostIsNotAskedOverSshAndSaysSo() {
        val transport = MacLookupTransport()
        withModel(transport = transport) { model, _ ->
            withContext(main) {
                model.beginWolSetupForHost(
                    ServerEntity(id = 4, name = "desk", host = "192.168.1.20", username = "admin", status = "online", tunnelId = 7),
                )
                assertEquals(
                    ApplicationProvider.getApplicationContext<Application>().getString(R.string.wol_host_mac_tunnel),
                    model.wolDialogDraft?.macNote,
                )
            }
        }
        assertTrue("a tunneled host is not asked for its MAC", transport.commands.isEmpty())
    }

    @Test
    fun anOfflineHostsEditorOpensWithoutAskingTheHost() {
        val transport = MacLookupTransport()
        withModel(transport = transport) { model, _ ->
            withContext(main) {
                model.beginWolSetupForHost(
                    ServerEntity(id = 4, name = "desk", host = "192.168.1.20", username = "admin", status = "offline"),
                )
                assertNotNull(model.wolDialogDraft)
                assertEquals("", model.wolDialogDraft?.mac)
            }
        }
        assertTrue("an offline host is not asked for its MAC", transport.commands.isEmpty())
    }

    private lateinit var main: ExecutorCoroutineDispatcher

    private fun target(
        port: Int,
        mac: String = this.mac,
        broadcast: String = "127.0.0.1",
        secureOn: String? = null,
    ) = WolTargetEntity(
        name = "pc", macAddress = mac, broadcastIp = broadcast, ipAddress = "127.0.0.1",
        port = port, secureOnPassword = secureOn,
    )

    private fun receiver(): DatagramSocket =
        DatagramSocket(0, InetAddress.getLoopbackAddress()).apply { soTimeout = 5_000 }

    private fun receive(socket: DatagramSocket): ByteArray {
        val buffer = ByteArray(2048)
        val packet = DatagramPacket(buffer, buffer.size)
        socket.receive(packet)
        return packet.data.copyOf(packet.length)
    }

    private fun assertNoPacket(socket: DatagramSocket, timeoutMs: Int = 700) {
        socket.soTimeout = timeoutMs
        try {
            receive(socket)
            org.junit.Assert.fail("no packet should have been sent")
        } catch (expected: SocketTimeoutException) {
            // Nothing arrived, as it should not have.
        } finally {
            socket.soTimeout = 5_000
        }
    }

    private suspend fun waitForResult(results: List<Boolean>, count: Int = 1) {
        withTimeout(10_000) {
            while (results.size < count) delay(25)
        }
    }

    private fun withModel(
        transport: SshTransport = QuietTransport(),
        body: suspend (AppViewModel, AppRepository) -> Unit,
    ) = runBlocking {
        main = Executors.newSingleThreadExecutor().asCoroutineDispatcher()
        Dispatchers.setMain(main)
        val store = ViewModelStore()
        try {
            val application = ApplicationProvider.getApplicationContext<Application>()
            val db = AppDatabase.getDatabase(application)
            withContext(Dispatchers.IO) { db.clearAllTables() }
            val repository = AppRepository(db)
            val model = withContext(main) { AppViewModel(application, transport) }
            store.put("test", model)
            body(model, repository)
        } finally {
            try {
                clearViewModelsAndAwaitTerminalJobs(store, main)
            } finally {
                Dispatchers.resetMain()
                main.close()
            }
        }
    }

    /** No host is contacted: these tests only save settings and send loopback UDP. */
    private class QuietTransport : SshTransport {
        override suspend fun exec(creds: SshCredentials, command: String, stdin: String?): String =
            "Linux\n/bin/bash\n"

        override suspend fun execStream(
            creds: SshCredentials,
            command: String,
            stdin: String?,
            onChunk: suspend (String) -> Unit,
        ): String = exec(creds, command, stdin)

        override suspend fun testConnection(creds: SshCredentials): String? = null

        override suspend fun openShell(
            creds: SshCredentials,
            cols: Int,
            rows: Int,
            onPhaseChange: ((String) -> Unit)?,
        ): TerminalSession = error("No shell is opened in these tests")
    }

    /**
     * A host that answers the OS probe and the read-only MAC lookup commands as a real one
     * prints them. [answers] are matched by command prefix, in order.
     */
    private class MacLookupTransport(
        private val answers: List<Pair<String, String>> = listOf(
            "uname" to "Linux\n/bin/bash\n",
            "ip -o addr show" to "2: eth0    inet 192.168.1.20/24 brd 192.168.1.255 scope global eth0\\       valid_lft forever preferred_lft forever\n",
            "ip -o link" to "2: eth0: <BROADCAST,MULTICAST,UP,LOWER_UP> mtu 1500 qdisc fq_codel state UP\\    link/ether 00:11:22:33:44:55 brd ff:ff:ff:ff:ff:ff\n",
        ),
    ) : SshTransport {
        val commands = CopyOnWriteArrayList<String>()

        override suspend fun exec(creds: SshCredentials, command: String, stdin: String?): String {
            commands += command
            return answers.firstOrNull { command.startsWith(it.first) }?.second ?: ""
        }

        override suspend fun execStream(
            creds: SshCredentials,
            command: String,
            stdin: String?,
            onChunk: suspend (String) -> Unit,
        ): String = exec(creds, command, stdin)

        override suspend fun testConnection(creds: SshCredentials): String? = null

        override suspend fun openShell(
            creds: SshCredentials,
            cols: Int,
            rows: Int,
            onPhaseChange: ((String) -> Unit)?,
        ): TerminalSession = error("No shell is opened in these tests")
    }
}
