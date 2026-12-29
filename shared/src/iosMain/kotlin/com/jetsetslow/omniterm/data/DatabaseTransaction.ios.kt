package com.jetsetslow.omniterm.data

import androidx.room.immediateTransaction
import androidx.room.useWriterConnection

actual suspend fun <T> AppDatabase.transaction(block: suspend () -> T): T =
    useWriterConnection { connection -> connection.immediateTransaction { block() } }
