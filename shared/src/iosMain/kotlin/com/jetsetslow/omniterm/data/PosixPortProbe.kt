package com.jetsetslow.omniterm.data

import kotlinx.cinterop.CPointer
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.IntVar
import kotlinx.cinterop.alloc
import kotlinx.cinterop.allocPointerTo
import kotlinx.cinterop.convert
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.pointed
import kotlinx.cinterop.ptr
import kotlinx.cinterop.sizeOf
import kotlinx.cinterop.value
import platform.posix.AF_UNSPEC
import platform.posix.EINPROGRESS
import platform.posix.EINTR
import platform.posix.F_GETFL
import platform.posix.F_SETFL
import platform.posix.IPPROTO_TCP
import platform.posix.O_NONBLOCK
import platform.posix.POLLOUT
import platform.posix.SOCK_STREAM
import platform.posix.SOL_SOCKET
import platform.posix.SO_ERROR
import platform.posix.addrinfo
import platform.posix.close
import platform.posix.connect
import platform.posix.errno
import platform.posix.fcntl
import platform.posix.freeaddrinfo
import platform.posix.getaddrinfo
import platform.posix.getsockopt
import platform.posix.memset
import platform.posix.poll
import platform.posix.pollfd
import platform.posix.socket
import platform.posix.socklen_tVar
import kotlin.time.TimeSource

@OptIn(ExperimentalForeignApi::class)
object PosixPortProbe : PortProbe {
    override fun open(host: String, port: Int, timeoutMs: Int): Boolean {
        if (host.isBlank() || port !in 1..65535 || timeoutMs <= 0) return false
        val mark = TimeSource.Monotonic.markNow()
        val deadlineMs = timeoutMs.toLong()
        return memScoped {
            val hints = alloc<addrinfo>()
            memset(hints.ptr, 0, sizeOf<addrinfo>().convert())
            hints.ai_socktype = SOCK_STREAM
            hints.ai_family = AF_UNSPEC
            hints.ai_protocol = IPPROTO_TCP
            val res = allocPointerTo<addrinfo>()
            if (getaddrinfo(host, port.toString(), hints.ptr, res.ptr) != 0) return@memScoped false
            val head = res.value ?: return@memScoped false
            try {
                var info: CPointer<addrinfo>? = head
                while (info != null) {
                    val remaining = (deadlineMs - mark.elapsedNow().inWholeMilliseconds).toInt()
                    if (remaining <= 0) break
                    if (connectWithDeadline(info.pointed, mark, deadlineMs)) return@memScoped true
                    info = info.pointed.ai_next
                }
                false
            } finally {
                freeaddrinfo(head)
            }
        }
    }

    private fun connectWithDeadline(addr: addrinfo, mark: TimeSource.Monotonic.ValueTimeMark, deadlineMs: Long): Boolean {
        val fd = socket(addr.ai_family, addr.ai_socktype, addr.ai_protocol)
        if (fd < 0) return false
        try {
            val flags = fcntl(fd, F_GETFL)
            if (flags < 0) return false
            if (fcntl(fd, F_SETFL, flags or O_NONBLOCK) < 0) return false
            val rc = connect(fd, addr.ai_addr, addr.ai_addrlen)
            if (rc == 0) return true
            if (errno != EINPROGRESS) return false
            return waitForConnect(fd, mark, deadlineMs)
        } finally {
            close(fd)
        }
    }

    private fun waitForConnect(fd: Int, mark: TimeSource.Monotonic.ValueTimeMark, deadlineMs: Long): Boolean {
        memScoped {
            val pfd = alloc<pollfd>()
            val err = alloc<IntVar>()
            val len = alloc<socklen_tVar>()
            while (true) {
                val remaining = (deadlineMs - mark.elapsedNow().inWholeMilliseconds).toInt()
                if (remaining <= 0) return false
                pfd.fd = fd
                pfd.events = POLLOUT.convert()
                pfd.revents = 0
                val pr = poll(pfd.ptr, 1u.convert(), remaining)
                if (pr < 0) {
                    if (errno == EINTR) continue
                    return false
                }
                if (pr == 0) return false
                err.value = 0
                len.value = sizeOf<IntVar>().convert()
                if (getsockopt(fd, SOL_SOCKET, SO_ERROR, err.ptr, len.ptr) != 0) return false
                return err.value == 0
            }
        }
    }
}
