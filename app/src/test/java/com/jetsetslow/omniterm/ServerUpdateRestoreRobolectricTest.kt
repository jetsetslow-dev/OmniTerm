package com.jetsetslow.omniterm

import android.app.Application
import androidx.lifecycle.ViewModelStore
import androidx.test.core.app.ApplicationProvider
import com.jetsetslow.omniterm.data.AppDatabase
import com.jetsetslow.omniterm.data.AppRepository
import com.jetsetslow.omniterm.data.ServerEntity
import com.jetsetslow.omniterm.data.SshKeyEntity
import com.jetsetslow.omniterm.ui.AppViewModel
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.concurrent.Executors

/**
 * The device-sweep key-install cascade, reproduced at ViewModel level.
 *
 * E2eKeyInstallTest switched the lab host to key sign-in, then its cleanup restored the
 * password host through `vm.updateServer(host)` while counting the callback down a latch —
 * any callback, including a refusal — and deleted the key. Downstream suites then found the
 * host still using the deleted key. Root cause, proven below: the sweep seeds a second lab
 * host ("E2E Split Persistent") at the same endpoint and user by password auth, so the
 * restore collides with that twin's identity and `saveUniqueServer` refuses it by design,
 * naming the twin. The refusal is correct production behaviour (a visible message, the row
 * unchanged); the test cleanup was wrong to ignore the result and delete the key over a
 * refused restore. Without the twin the same restore lands and the key delete leaves the
 * host clean — both halves are pinned here.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class ServerUpdateRestoreRobolectricTest {

    @get:Rule val keyStore = TestAndroidKeyStore()

    private fun withVm(block: suspend (AppViewModel, AppRepository) -> Unit) = runBlocking {
        val main = Executors.newSingleThreadExecutor().asCoroutineDispatcher()
        Dispatchers.setMain(main)
        val store = ViewModelStore()
        try {
            val application = ApplicationProvider.getApplicationContext<Application>()
            val db = AppDatabase.getDatabase(application)
            withContext(Dispatchers.IO) { db.clearAllTables() }
            val repository = AppRepository(db)
            val model = withContext(main) { AppViewModel(application, QuietHosts()) }
            store.put("test", model)
            block(model, repository)
        } finally {
            try {
                clearViewModelsAndAwaitTerminalJobs(store, main)
            } finally {
                Dispatchers.resetMain()
                main.close()
            }
        }
    }

    private suspend fun AppViewModel.updateServerAwaiting(server: ServerEntity): String? {
        val result = CompletableDeferred<String?>()
        withContext(Dispatchers.Main) { updateServer(server) { result.complete(it) } }
        return withTimeout(10_000) { result.await() }
    }

    private suspend fun seedKeyAndHost(repository: AppRepository): Pair<SshKeyEntity, ServerEntity> {
        repository.insertKey(
            SshKeyEntity(
                alias = "E2E install fixture", keyType = "ED25519",
                privateKey = "fixture-private-key", publicKey = "ssh-ed25519 AAAA fixture",
                fingerprint = "fixture-fingerprint",
            ),
        )
        val passwordHost = ServerEntity(
            name = "Demo fixture", host = "demo.invalid", port = 22, username = "fixture",
            authType = "password", authPassword = "fixture-secret",
        )
        val id = repository.insertServer(passwordHost).toInt()
        val key = repository.getKeyByAlias("E2E install fixture")!!
        return key to repository.getServerById(id)!!
    }

    private suspend fun switchToKey(repository: AppRepository, host: ServerEntity, key: SshKeyEntity) {
        repository.updateServer(
            host.copy(authType = "key", authKeyAlias = key.alias, authPassword = null),
        )
    }

    /** A blank alias is never meaningful: the save boundary normalizes ""/whitespace to null. */
    @Test
    fun blankAuthKeyAliasNormalizesToNullOnSave() = withVm { _, repository ->
        val id = repository.insertServer(
            ServerEntity(
                name = "Blank alias", host = "blank.invalid", username = "fixture",
                authType = "password", authPassword = "fixture-secret", authKeyAlias = "",
            ),
        ).toInt()
        assertNull("insert with \"\" alias stores null", repository.getServerById(id)?.authKeyAlias)

        repository.updateServer(
            repository.getServerById(id)!!.copy(authType = "key", authKeyAlias = "realkey", authPassword = null),
        )
        assertEquals("realkey", repository.getServerById(id)?.authKeyAlias)

        // The key-install cleanup shape: repository.updateServer back to password with "".
        repository.updateServer(
            repository.getServerById(id)!!.copy(authType = "password", authKeyAlias = "  ", authPassword = "fixture-secret"),
        )
        assertNull("update with blank alias stores null", repository.getServerById(id)?.authKeyAlias)
        assertEquals("password", repository.getServerById(id)?.authType)
    }

    @Test
    fun restoreToPasswordLandsAndKeyDeleteLeavesNoDanglingReference() = withVm { model, repository ->
        val (key, passwordHost) = seedKeyAndHost(repository)
        switchToKey(repository, passwordHost, key)
        assertEquals("key", repository.getServerById(passwordHost.id)?.authType)

        // The exact cleanup the device suite performs through the ViewModel.
        val error = model.updateServerAwaiting(passwordHost)
        assertNull("the restore must succeed: $error", error)
        val restored = repository.getServerById(passwordHost.id)!!
        assertEquals("password", restored.authType)
        assertNull(restored.authKeyAlias)

        // And deleting the key afterwards (the suite's second step) dangles nothing.
        withContext(Dispatchers.Main) { model.deleteKey(key) }
        withTimeout(10_000) {
            while (repository.getKeyByAlias(key.alias) != null) {
                kotlinx.coroutines.delay(20)
            }
        }
        val after = repository.getServerById(passwordHost.id)!!
        assertEquals("password", after.authType)
        assertEquals("fixture-secret", after.authPassword)
    }

    @Test
    fun restoreCollidingWithATwinIsRefusedNamingItAndLeavesTheRowUnchanged() = withVm { model, repository ->
        val (key, passwordHost) = seedKeyAndHost(repository)
        // The sweep's second seeded lab host: same endpoint, user and password auth, inserted
        // through the same bypass the provisioner uses.
        repository.insertServer(
            ServerEntity(
                name = "Split twin fixture", host = "demo.invalid", port = 22, username = "fixture",
                authType = "password", authPassword = "fixture-secret",
            ),
        )
        switchToKey(repository, passwordHost, key)

        // Production refuses the restore — visibly, naming the twin — and changes nothing.
        // This refusal (counted as success by the old latch) is the cascade's root cause.
        val error = model.updateServerAwaiting(passwordHost)
        assertNotNull("the colliding restore must be refused, not silently dropped", error)
        assertTrue(error!!, error.contains("Split twin fixture"))
        val unchanged = repository.getServerById(passwordHost.id)!!
        assertEquals("key", unchanged.authType)
        assertEquals(key.alias, unchanged.authKeyAlias)

        // The fixture cleanup the device suite now performs: restore through the repository
        // bypass (symmetric with how the twin was seeded), verify, then delete the key —
        // awaited, in that order. Nothing dangles.
        repository.updateServer(passwordHost)
        repository.deleteKey(key)
        val restored = repository.getServerById(passwordHost.id)!!
        assertEquals("password", restored.authType)
        assertNull(restored.authKeyAlias)
        assertNull(repository.getKeyByAlias(key.alias))
    }
}
