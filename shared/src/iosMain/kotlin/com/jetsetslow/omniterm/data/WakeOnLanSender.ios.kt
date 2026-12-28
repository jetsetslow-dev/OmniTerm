package com.jetsetslow.omniterm.data

import kotlinx.cinterop.CPointer
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.IntVar
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.alloc
import kotlinx.cinterop.allocPointerTo
import kotlinx.cinterop.convert
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.pointed
import kotlinx.cinterop.ptr
import kotlinx.cinterop.sizeOf
import kotlinx.cinterop.usePinned
import kotlinx.cinterop.value
import platform.posix.AF_INET
import platform.posix.AF_UNSPEC
import platform.posix.IPPROTO_UDP
import platform.posix.SOCK_DGRAM
import platform.posix.SOL_SOCKET
import platform.posix.SO_BROADCAST
import platform.posix.addrinfo
import platform.posix.close
import platform.posix.errno
import platform.posix.freeaddrinfo
import platform.posix.getaddrinfo
import platform.posix.memset
import platform.posix.sendto
import platform.posix.setsockopt
import platform.posix.socket

@OptIn(ExperimentalForeignApi::class)
actual suspend fun sendWakeOnLanPacket(broadcastIp: String, port: Int, payload: ByteArray) {
    memScoped {
        val hints = alloc<addrinfo>()
        memset(hints.ptr, 0, sizeOf<addrinfo>().convert())
        hints.ai_socktype = SOCK_DGRAM
        hints.ai_family = AF_UNSPEC
        hints.ai_protocol = IPPROTO_UDP
        val res = allocPointerTo<addrinfo>()
        if (getaddrinfo(broadcastIp, port.toString(), hints.ptr, res.ptr) != 0) {
            throw IllegalArgumentException("invalid broadcast address")
        }
        val head = res.value ?: throw IllegalArgumentException("invalid broadcast address")
        try {
            var info: CPointer<addrinfo>? = head
            var lastErrno = 0
            while (info != null) {
                val addr = info.pointed
                val fd = socket(addr.ai_family, addr.ai_socktype, addr.ai_protocol)
                if (fd >= 0) {
                    try {
                        if (addr.ai_family == AF_INET) {
                            val on = alloc<IntVar>()
                            on.value = 1
                            setsockopt(fd, SOL_SOCKET, SO_BROADCAST, on.ptr, sizeOf<IntVar>().convert())
                        }
                        val sent = payload.usePinned { pinned ->
                            sendto(fd, pinned.addressOf(0), payload.size.convert(), 0, addr.ai_addr, addr.ai_addrlen)
                        }
                        if (sent >= 0) return
                        lastErrno = errno
                    } finally {
                        close(fd)
                    }
                } else {
                    lastErrno = errno
                }
                info = addr.ai_next
            }
            throw IllegalStateException("send failed: $lastErrno")
        } finally {
            freeaddrinfo(head)
        }
    }
}
