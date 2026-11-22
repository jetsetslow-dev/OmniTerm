package com.jetsetslow.omniterm

import com.jetsetslow.omniterm.data.ssh.TerminalSession
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow

/** A shell that stays open and prints nothing until closed: for tests that need a live terminal. */
internal class IdleShell : TerminalSession {
    override val output = MutableSharedFlow<ByteArray>(replay = 1)
    override val closed = MutableStateFlow(false)
    override val exitStatus = MutableStateFlow<Int?>(null)
    override val remoteExited = MutableStateFlow(false)
    override suspend fun write(bytes: ByteArray) = Unit
    override suspend fun resize(cols: Int, rows: Int) = Unit
    override fun close() { closed.value = true }
}
