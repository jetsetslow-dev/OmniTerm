package com.jetsetslow.omniterm

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import com.jetsetslow.omniterm.data.AlertForwarding
import com.jetsetslow.omniterm.data.AppDatabase
import com.jetsetslow.omniterm.data.AppRepository
import com.jetsetslow.omniterm.data.AppSettingEntity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Where alerts are forwarded is kept encrypted (a webhook's address is itself a key), and one saved before that is converted. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class AlertAddressStorageRobolectricTest {
    @get:Rule val keyStore = TestAndroidKeyStore()

    private val address = "https://hooks.invalid/services/private-path"

    private fun withRepository(block: suspend (AppDatabase, AppRepository) -> Unit) = runBlocking {
        val db = AppDatabase.getDatabase(ApplicationProvider.getApplicationContext<Application>())
        withContext(Dispatchers.IO) { db.clearAllTables() }
        try {
            block(db, AppRepository(db))
        } finally {
            withContext(Dispatchers.IO) { db.clearAllTables() }
        }
    }

    private suspend fun AppDatabase.stored(): String? = appSettingDao().getSetting(AlertForwarding.SETTING_URL)?.value

    private suspend fun AppRepository.addressInTheList(): String? =
        settingsFlow.first().single { it.key == AlertForwarding.SETTING_URL }.value

    @Test
    fun aSavedAddressIsStoredEncryptedAndReadBack() = withRepository { db, repo ->
        repo.insertSetting(AlertForwarding.SETTING_URL, address)
        assertTrue("stored encrypted", db.stored()!!.startsWith("enc:v1:"))
        assertEquals(address, repo.getSetting(AlertForwarding.SETTING_URL))
        assertEquals(address, repo.addressInTheList())
    }

    @Test
    fun anAddressSavedByAnOlderVersionWorksAndIsConvertedOnce() = withRepository { db, repo ->
        db.appSettingDao().insertSetting(AppSettingEntity(AlertForwarding.SETTING_URL, address))
        assertEquals("usable before it is converted", address, repo.addressInTheList())

        repo.encryptSavedAlertAddress()
        val converted = db.stored()
        assertTrue("converted", converted!!.startsWith("enc:v1:"))
        assertEquals(address, repo.getSetting(AlertForwarding.SETTING_URL))

        repo.encryptSavedAlertAddress()
        assertEquals("a second start leaves it alone", converted, db.stored())
    }

    @Test
    fun noAddressStaysNone() = withRepository { db, repo ->
        repo.encryptSavedAlertAddress()
        assertNull(db.stored())
        repo.insertSetting(AlertForwarding.SETTING_URL, "")
        repo.encryptSavedAlertAddress()
        assertEquals("", db.stored())
    }
}
