package com.jetsetslow.omniterm.data

import androidx.room.withTransaction

actual suspend fun <T> AppDatabase.transaction(block: suspend () -> T): T = withTransaction(block)
