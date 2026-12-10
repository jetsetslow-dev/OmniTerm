package com.jetsetslow.omniterm

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import com.jetsetslow.omniterm.data.AppDatabase
import com.jetsetslow.omniterm.data.AppRepository
import com.jetsetslow.omniterm.data.ServerEntity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * A stored secret this phone can no longer decrypt must survive an edit-save round trip:
 * the edit form never renders passwords back, so the field saves blank, and encrypting that
 * blank would permanently destroy the still-recoverable ciphertext.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class SecretPreservationRobolectricTest {
    @get:Rule val keyStore = TestAndroidKeyStore()

    @Test
    fun blankSavePreservesUndecryptableCiphertextButNewSecretReplacesIt() = runBlocking {
        val application = ApplicationProvider.getApplicationContext<Application>()
        val db = AppDatabase.getDatabase(application)
        withContext(Dispatchers.IO) { db.clearAllTables() }
        try {
            val repo = AppRepository(db)
            val id = repo.insertServer(
                ServerEntity(name = "srv", host = "127.0.0.1", port = 22, username = "fixture", authPassword = "secret123"),
            ).toInt()
            // Corrupt the stored ciphertext (simulates keystore loss for this row).
            val corrupt = "enc:v1:AAAAcorruptAAAA"
            val raw = db.serverDao().getServerById(id)!!
            db.serverDao().updateServer(raw.copy(authPassword = corrupt))

            val readBack = repo.getServerById(id)!!
            assertNull("undecryptable reads back blank", readBack.authPassword)

            // Edit-save with the blank field: ciphertext preserved verbatim.
            repo.updateServer(readBack.copy(name = "renamed"))
            assertEquals(corrupt, db.serverDao().getServerById(id)!!.authPassword)

            // Typing a new secret replaces it.
            repo.updateServer(readBack.copy(name = "renamed", authPassword = "newpass456"))
            assertEquals("newpass456", repo.getServerById(id)!!.authPassword)
        } finally {
            withContext(Dispatchers.IO) { db.clearAllTables() }
        }
    }
}
