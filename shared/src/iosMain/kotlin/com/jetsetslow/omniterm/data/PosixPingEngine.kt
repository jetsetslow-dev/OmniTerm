package com.jetsetslow.omniterm.data

import kotlinx.cinterop.CPointer
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.IntVar
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.alloc
import kotlinx.cinterop.allocPointerTo
import kotlinx.cinterop.convert
import kotlinx.cinterop.get
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.pointed
import kotlinx.cinterop.ptr
import kotlinx.cinterop.reinterpret
import kotlinx.cinterop.sizeOf
import kotlinx.cinterop.usePinned
import kotlinx.cinterop.value
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import platform.posix.AF_INET
import platform.posix.AF_INET6
import platform.posix.AF_UNSPEC
import platform.posix.EINTR
import platform.posix.IPPROTO_ICMP
import platform.posix.IPPROTO_ICMPV6
import platform.posix.IPPROTO_IP
import platform.posix.IPPROTO_IPV6
import platform.posix.IP_TTL
import platform.posix.IPV6_UNICAST_HOPS
import platform.posix.POLLIN
import platform.posix.SOCK_DGRAM
import platform.posix.addrinfo
import platform.posix.close
import platform.posix.errno
import platform.posix.freeaddrinfo
import platform.posix.getaddrinfo
import platform.posix.memcpy
import platform.posix.memset
import platform.posix.poll
import platform.posix.pollfd
import platform.posix.recvfrom
import platform.posix.sendto
import platform.posix.setsockopt
import platform.posix.sockaddr
import platform.posix.sockaddr_storage
import platform.posix.socket
import platform.posix.socklen_tVar
import kotlin.time.TimeSource

@OptIn(ExperimentalForeignApi::class)
class PosixPingEngine : PingEngine {

    override fun echo(target: String, count: Int, timeoutMs: Int, ttl: Int?): Flow<PingEvent> = callbackFlow {
        val host = normalizePingHost(target)
        if (host == null) {
            trySend(PingEvent.Failed("not a host or address"))
            close()
            awaitClose {}
            return@callbackFlow
        }
        val resolved = resolveHost(host)
        if (resolved == null) {
            trySend(PingEvent.Failed("unknown host"))
            close()
            awaitClose {}
            return@callbackFlow
        }
        trySend(PingEvent.Started(host, resolved.addressText))
        val fd = openSocket(resolved, ttl)
        if (fd < 0) {
            trySend(PingEvent.Failed("ping could not run"))
            close()
            awaitClose {}
            return@callbackFlow
        }
        val job = launch(Dispatchers.IO) {
            val identifier = fd and 0xFFFF
            var seq = 1
            while (count == 0 || seq <= count) {
                val request = icmpEchoRequest(resolved.isIpv6, identifier, seq)
                val sentAt = TimeSource.Monotonic.markNow()
                val sent = sendPacket(fd, request, resolved)
                if (sent < 0) {
                    trySend(PingEvent.Lost(seq, "send failed"))
                } else {
                    val event = waitForReply(fd, resolved, identifier, seq, timeoutMs, sentAt)
                    trySend(event ?: PingEvent.Lost(seq))
                }
                if (count != 0 && seq == count) break
                val elapsed = sentAt.elapsedNow().inWholeMilliseconds
                val sleepMs = 1000L - elapsed
                if (sleepMs > 0) delay(sleepMs)
                seq++
            }
            close()
        }
        awaitClose {
            close(fd)
            job.cancel()
        }
    }.flowOn(Dispatchers.Default)

    override suspend fun reachable(target: String, timeoutMs: Int): Boolean = withContext(Dispatchers.IO) {
        val host = normalizePingHost(target) ?: return@withContext false
        val resolved = resolveHost(host) ?: return@withContext false
        val fd = openSocket(resolved, null)
        if (fd < 0) return@withContext false
        try {
            val identifier = fd and 0xFFFF
            val request = icmpEchoRequest(resolved.isIpv6, identifier, 1)
            val sentAt = TimeSource.Monotonic.markNow()
            if (sendPacket(fd, request, resolved) < 0) return@withContext false
            val event = waitForReply(fd, resolved, identifier, 1, timeoutMs, sentAt)
            event is PingEvent.Reply
        } finally {
            close(fd)
        }
    }

    private fun resolveHost(host: String): ResolvedAddress? = memScoped {
        val hints = alloc<addrinfo>()
        memset(hints.ptr, 0, sizeOf<addrinfo>().convert())
        hints.ai_socktype = SOCK_DGRAM
        hints.ai_family = AF_UNSPEC
        val res = allocPointerTo<addrinfo>()
        if (getaddrinfo(host, null, hints.ptr, res.ptr) != 0) return@memScoped null
        val head = res.value ?: return@memScoped null
        try {
            var info: CPointer<addrinfo>? = head
            while (info != null) {
                val addr = info.pointed
                val isIpv6 = addr.ai_family == AF_INET6
                val isIpv4 = addr.ai_family == AF_INET
                if ((isIpv4 || isIpv6) && addr.ai_addr != null) {
                    val bytes = ByteArray(addr.ai_addrlen.toInt())
                    bytes.usePinned { pinned ->
                        memcpy(pinned.addressOf(0), addr.ai_addr, addr.ai_addrlen.convert())
                    }
                    return@memScoped ResolvedAddress(bytes, addr.ai_addrlen.convert(), isIpv6, host)
                }
                info = addr.ai_next
            }
            null
        } finally {
            freeaddrinfo(head)
        }
    }

    private fun openSocket(resolved: ResolvedAddress, ttl: Int?): Int {
        val family = if (resolved.isIpv6) AF_INET6 else AF_INET
        val proto = if (resolved.isIpv6) IPPROTO_ICMPV6 else IPPROTO_ICMP
        val fd = socket(family, SOCK_DGRAM, proto)
        if (fd < 0) return -1
        if (ttl != null) {
            memScoped {
                val value = alloc<IntVar>()
                value.value = ttl
                if (resolved.isIpv6) {
                    setsockopt(fd, IPPROTO_IPV6, IPV6_UNICAST_HOPS, value.ptr, sizeOf<IntVar>().convert())
                } else {
                    setsockopt(fd, IPPROTO_IP, IP_TTL, value.ptr, sizeOf<IntVar>().convert())
                }
            }
        }
        return fd
    }

    private fun sendPacket(fd: Int, request: ByteArray, resolved: ResolvedAddress): Int {
        return memScoped {
            val addr = alloc<sockaddr_storage>()
            memset(addr.ptr, 0, sizeOf<sockaddr_storage>().convert())
            resolved.addressBytes.usePinned { pinned ->
                memcpy(addr.ptr, pinned.addressOf(0), resolved.addrLen.convert())
            }
            request.usePinned { pinned ->
                sendto(
                    fd,
                    pinned.addressOf(0),
                    request.size.convert(),
                    0,
                    addr.ptr.reinterpret<sockaddr>(),
                    resolved.addrLen,
                )
            }.toInt()
        }
    }

    private fun waitForReply(
        fd: Int,
        resolved: ResolvedAddress,
        identifier: Int,
        sequence: Int,
        timeoutMs: Int,
        sentAt: TimeSource.Monotonic.ValueTimeMark,
    ): PingEvent? {
        memScoped {
            val pfd = alloc<pollfd>()
            val from = alloc<sockaddr_storage>()
            val fromLen = alloc<socklen_tVar>()
            val buffer = ByteArray(1500)
            while (true) {
                val remaining = (timeoutMs.toLong() - sentAt.elapsedNow().inWholeMilliseconds).toInt()
                if (remaining <= 0) return null
                pfd.fd = fd
                pfd.events = POLLIN.convert()
                pfd.revents = 0
                val pr = poll(pfd.ptr, 1u.convert(), remaining)
                if (pr < 0) {
                    if (errno == EINTR) continue
                    return PingEvent.Lost(sequence, "poll failed")
                }
                if (pr == 0) return null
                fromLen.value = sizeOf<sockaddr_storage>().convert()
                val n = buffer.usePinned { pinned ->
                    recvfrom(fd, pinned.addressOf(0), buffer.size.convert(), 0, from.ptr.reinterpret(), fromLen.ptr)
                }.toInt()
                if (n <= 0) {
                    if (errno == EINTR) continue
                    return PingEvent.Lost(sequence, "recv failed")
                }
                val message = readIcmpMessage(buffer.copyOf(n), resolved.isIpv6) ?: continue
                when (message) {
                    is IcmpMessage.EchoReply -> {
                        if (message.echo.identifier == identifier && message.echo.sequence == sequence) {
                            val ms = sentAt.elapsedNow().inWholeMilliseconds.toFloat()
                            return PingEvent.Reply(sequence, resolved.addressText, ms, bytes = n)
                        }
                    }
                    is IcmpMessage.TimeExceeded -> {
                        val echo = message.echo
                        if (echo != null && echo.identifier == identifier && echo.sequence == sequence) {
                            return PingEvent.Expired(sequence, resolved.addressText)
                        }
                    }
                    is IcmpMessage.DestinationUnreachable -> {
                        val echo = message.echo
                        if (echo != null && echo.identifier == identifier && echo.sequence == sequence) {
                            return PingEvent.Lost(sequence, "Destination unreachable from ${resolved.addressText}")
                        }
                    }
                }
            }
        }
    }

    private data class ResolvedAddress(
        val addressBytes: ByteArray,
        val addrLen: UInt,
        val isIpv6: Boolean,
        val addressText: String,
    )
}
