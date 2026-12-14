package com.jetsetslow.omniterm

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import com.jetsetslow.omniterm.data.AppDatabase
import com.jetsetslow.omniterm.data.AppRepository
import com.jetsetslow.omniterm.data.AppSettingEntity
import com.jetsetslow.omniterm.data.ProxmoxServerEntity
import com.jetsetslow.omniterm.data.SecretStore
import io.mockk.every
import io.mockk.mockkObject
import io.mockk.unmockkObject
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.Dispatchers
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.concurrent.CopyOnWriteArrayList

/**
 * The flows that decrypt on every emission run that decrypt off the collector's thread:
 * `allSettings` is collected for the ViewModel's life on the main thread, and an encrypted
 * PIN or token decrypt is a Keystore call. The decrypt's thread is recorded here, through
 * the real repository flows over a real database.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class DecryptFlowDispatcherRobolectricTest {

    @Test
    fun settingsAndProxmoxFlowsDecryptOffTheCollectingThread() = runBlocking {
        val application = ApplicationProvider.getApplicationContext<Application>()
        val db = AppDatabase.getDatabase(application)
        withContext(Dispatchers.IO) { db.clearAllTables() }
        val repo = AppRepository(db)
        // Raw rows, as stored: a secure setting and a Proxmox token, both encrypted at rest.
        db.appSettingDao().insertSetting(AppSettingEntity("app_pin", "enc:v1:fixture"))
        db.proxmoxServerDao().insert(ProxmoxServerEntity(name = "Fixture", host = "pve.invalid", tokenSecret = "enc:v1:fixture"))

        val decryptThreads = CopyOnWriteArrayList<String>()
        mockkObject(SecretStore)
        try {
            every { SecretStore.decrypt(any()) } answers {
                decryptThreads.add(Thread.currentThread().name)
                "decrypted-fixture"
            }
            every { SecretStore.isEncrypted(any()) } returns true

            val collecting = Thread.currentThread().name
            repo.settingsFlow.first()
            repo.proxmoxServersFlow.first()

            assertTrue("decrypts ran: $decryptThreads", decryptThreads.isNotEmpty())
            assertTrue(
                "every decrypt left the collecting thread ($collecting): $decryptThreads",
                decryptThreads.none { it == collecting },
            )
        } finally {
            unmockkObject(SecretStore)
            withContext(Dispatchers.IO) { db.clearAllTables() }
        }
    }
}
