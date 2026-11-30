package com.jetsetslow.omniterm.data.tunnel

import java.io.InputStream
import java.io.OutputStream
import java.net.Socket

/** For the tests' stand-ins for the Go library: a connection through the tunnel that is [socket], to a server on loopback. */
internal class SocketLink(val socket: Socket) : TunnelLink {
    override val input: InputStream get() = socket.getInputStream()
    override val output: OutputStream get() = socket.getOutputStream()
    override fun setReadTimeout(ms: Int) { socket.soTimeout = ms }
    override fun shutdownInput() = socket.shutdownInput()
    override fun shutdownOutput() = socket.shutdownOutput()
    override fun close() = socket.close()
}
