package com.jetsetslow.omniterm.data

import android.content.Context
import androidx.annotation.VisibleForTesting
import androidx.room.Room

actual open class OpenDatabase {
    @Volatile
    private var instance: AppDatabase? = null

    fun getDatabase(context: Context): AppDatabase {
        // Looked at again under the lock: a second database would never tell the first's lists of its writes.
        return instance ?: synchronized(this) {
            instance ?: Room.databaseBuilder(
                context.applicationContext,
                AppDatabase::class.java,
                "omniterm_database"
            )
            .withMigrations()
            .build()
            .also { instance = it }
        }
    }

    /** Tests only: [getDatabase] returns [replacement] until it is replaced again. */
    @VisibleForTesting
    fun replaceForTests(replacement: AppDatabase) {
        synchronized(this) { instance = replacement }
    }
}
