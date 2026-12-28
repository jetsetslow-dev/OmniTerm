package com.jetsetslow.omniterm

import android.app.Application
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.test.core.app.ApplicationProvider
import com.jetsetslow.omniterm.data.AppDatabase
import com.jetsetslow.omniterm.data.AppRepository
import com.jetsetslow.omniterm.data.WolTargetEntity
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

/** A Wake-on-LAN target's SecureOn password is kept encrypted, and one saved before that is converted. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class WolPasswordStorageRobolectricTest {
    @get:Rule val keyStore = TestAndroidKeyStore()

    private val password = "aabbccddeeff"
    private fun target(name: String, secureOn: String?) =
        WolTargetEntity(name = name, macAddress = "AA:BB:CC:DD:EE:01", lastWokenTime = 42L, secureOnPassword = secureOn)

    private fun withRepository(block: suspend (AppDatabase, AppRepository) -> Unit) = runBlocking {
        val db = AppDatabase.getDatabase(ApplicationProvider.getApplicationContext<Application>())
        withContext(Dispatchers.IO) { db.clearAllTables() }
        try {
            block(db, AppRepository(db))
        } finally {
            withContext(Dispatchers.IO) { db.clearAllTables() }
        }
    }

    private suspend fun AppDatabase.stored(): String? = wolTargetDao().getAllWolTargets().single().secureOnPassword

    @Test
    fun aSavedPasswordIsStoredEncryptedAndReadBack() = withRepository { db, repo ->
        repo.insertWolTarget(target("nas", password))
        assertTrue("stored encrypted", db.stored()!!.startsWith("enc:v1:"))
        assertEquals(password, repo.getAllWolTargets().single().secureOnPassword)
        assertEquals(password, repo.wolTargetsFlow.first().single().secureOnPassword)
    }

    @Test
    fun aTargetWithoutAPasswordStaysWithoutOne() = withRepository { db, repo ->
        repo.insertWolTarget(target("nas", null))
        repo.encryptSavedWolPasswords()
        assertNull(db.stored())
        assertNull(repo.getAllWolTargets().single().secureOnPassword)
    }

    @Test
    fun aPasswordSavedByAnOlderVersionWorksAndIsConvertedOnce() = withRepository { db, repo ->
        db.wolTargetDao().insertWolTarget(target("nas", password))
        val before = repo.getAllWolTargets().single()
        assertEquals("usable before it is converted", password, before.secureOnPassword)

        repo.encryptSavedWolPasswords()
        val converted = db.stored()
        assertTrue("converted", converted!!.startsWith("enc:v1:"))
        assertEquals("nothing else of the row changed", before, repo.getAllWolTargets().single())

        repo.encryptSavedWolPasswords()
        assertEquals("a second start leaves it alone", converted, db.stored())
    }

    @Test
    fun aConvertedPasswordIsGoneFromTheDatabaseFiles() = runBlocking {
        // Its own database: the app's is opened once per process, so its files can belong to an earlier test.
        val context = ApplicationProvider.getApplicationContext<Application>()
        val db = Room.databaseBuilder(context, AppDatabase::class.java, "files_test")
            .setJournalMode(RoomDatabase.JournalMode.WRITE_AHEAD_LOGGING).build()
        val folder = context.getDatabasePath("files_test").parentFile!!
        fun holding() = folder.listFiles().orEmpty().filter { it.readBytes().toString(Charsets.ISO_8859_1).contains(password) }.map { it.name }
        try {
            db.wolTargetDao().insertWolTarget(target("nas", password))
            withContext(Dispatchers.IO) { db.openHelper.writableDatabase.query("PRAGMA wal_checkpoint(TRUNCATE)").use { it.moveToFirst() } }
            assertEquals("in the file itself, as an older version leaves it", listOf("files_test"), holding())

            AppRepository(db).encryptSavedWolPasswords()
            assertEquals(emptyList<String>(), holding())
        } finally {
            db.close()
        }
    }

    @Test
    fun anUnreadablePasswordSurvivesAnEditAndANewOneReplacesIt() = withRepository { db, repo ->
        val corrupt = "enc:v1:AAAAcorruptAAAA"
        db.wolTargetDao().insertWolTarget(target("nas", corrupt))
        val shown = repo.getAllWolTargets().single()
        assertNull(shown.secureOnPassword)

        repo.insertWolTarget(shown.copy(name = "renamed"))
        assertEquals(corrupt, db.stored())

        repo.insertWolTarget(shown.copy(secureOnPassword = password))
        assertEquals(password, repo.getAllWolTargets().single().secureOnPassword)
    }
}
