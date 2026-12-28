package com.jetsetslow.omniterm.data

import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.alloc
import kotlinx.cinterop.convert
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.reinterpret
import kotlinx.cinterop.sizeOf
import kotlinx.cinterop.value
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import platform.posix.AF_INET
import platform.posix.IPPROTO_TCP
import platform.posix.SOCK_STREAM
import platform.posix.bind
import platform.posix.close
import platform.posix.getsockname
import platform.posix.listen
import platform.posix.memset
import platform.posix.sockaddr_in
import platform.posix.socket
import platform.posix.socklen_tVar
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.time.TimeSource

@OptIn(ExperimentalForeignApi::class)
class PosixNetworkTest {

    @Test
    fun portProbeOpenAndClosedLoopback() {
        val server = socket(AF_INET, SOCK_STREAM, IPPROTO_TCP)
        assertTrue(server >= 0)
        val openPort = try {
            memScoped {
                val addr = alloc<sockaddr_in>()
                memset(addr.ptr, 0, sizeOf<sockaddr_in>().convert())
                addr.sin_family = AF_INET.convert()
                addr.sin_port = 0u
                addr.sin_addr.s_addr = 0x0100007fu
                assertTrue(bind(server, addr.ptr.reinterpret(), sizeOf<sockaddr_in>().convert()) == 0)
                assertTrue(listen(server, 1) == 0)
                val bound = alloc<sockaddr_in>()
                val len = alloc<socklen_tVar>()
                len.value = sizeOf<sockaddr_in>().convert()
                assertTrue(getsockname(server, bound.ptr.reinterpret(), len.ptr) == 0)
                portFromNetwork(bound.sin_port)
            }
        } catch (t: Throwable) {
            close(server)
            throw t
        }
        try {
            assertTrue(PosixPortProbe.open("127.0.0.1", openPort, 500))
        } finally {
            close(server)
        }

        val closed = socket(AF_INET, SOCK_STREAM, IPPROTO_TCP)
        assertTrue(closed >= 0)
        val closedPort = memScoped {
            val addr = alloc<sockaddr_in>()
            memset(addr.ptr, 0, sizeOf<sockaddr_in>().convert())
            addr.sin_family = AF_INET.convert()
            addr.sin_port = 0u
            addr.sin_addr.s_addr = 0x0100007fu
            assertTrue(bind(closed, addr.ptr.reinterpret(), sizeOf<sockaddr_in>().convert()) == 0)
            val bound = alloc<sockaddr_in>()
            val len = alloc<socklen_tVar>()
            len.value = sizeOf<sockaddr_in>().convert()
            assertTrue(getsockname(closed, bound.ptr.reinterpret(), len.ptr) == 0)
            portFromNetwork(bound.sin_port)
        }
        close(closed)

        assertFalse(PosixPortProbe.open("127.0.0.1", closedPort, 200))
    }

    @Test
    fun pingLoopback() = runBlocking {
        val events = PosixPingEngine().echo("127.0.0.1", count = 1, timeoutMs = 1000).toList()
        assertTrue(events.any { it is PingEvent.Reply })
    }

    @Test
    fun pingLocalhostReportsNumericAddress() = runBlocking {
        val events = PosixPingEngine().echo("localhost", count = 1, timeoutMs = 1000).toList()
        val started = events.filterIsInstance<PingEvent.Started>().single()
        assertTrue(started.address == "127.0.0.1" || started.address == "::1")
    }

    @Test
    fun pingCountZeroStopsAfterCancel() = runBlocking {
        val startedAt = TimeSource.Monotonic.markNow()
        PosixPingEngine().echo("127.0.0.1", count = 0, timeoutMs = 1000).take(2).toList()
        assertTrue(startedAt.elapsedNow().inWholeMilliseconds < 1000)
    }

    private fun portFromNetwork(value: UShort): Int {
        val v = value.toInt() and 0xFFFF
        return ((v and 0xFF) shl 8) or ((v shr 8) and 0xFF)
    }
}
