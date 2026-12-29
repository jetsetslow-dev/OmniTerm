package com.jetsetslow.omniterm.data

import androidx.room.Room
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import platform.Foundation.NSApplicationSupportDirectory
import platform.Foundation.NSFileManager
import platform.Foundation.NSUserDomainMask

actual open class OpenDatabase {
    private val lock = SyncLock()
    private var instance: AppDatabase? = null

    /** The app's database, in Application Support: kept across updates and not shown in the Files app. */
    fun getDatabase(): AppDatabase = lock.withLock {
        instance ?: openDatabase("${applicationSupport()}/omniterm_database").also { instance = it }
    }
}

/** The database in the file [path], made there when there is none, with the SQLite built into the app. */
internal fun openDatabase(path: String): AppDatabase =
    Room.databaseBuilder<AppDatabase>(name = path)
        .withMigrations()
        .setDriver(BundledSQLiteDriver())
        .setQueryCoroutineContext(Dispatchers.IO)
        .build()

@OptIn(ExperimentalForeignApi::class)
private fun applicationSupport(): String {
    // iOS does not make this folder itself.
    val folder = NSFileManager.defaultManager.URLForDirectory(
        directory = NSApplicationSupportDirectory,
        inDomain = NSUserDomainMask,
        appropriateForURL = null,
        create = true,
        error = null,
    )
    return checkNotNull(folder?.path) { "iOS gave the app no Application Support folder" }
}
