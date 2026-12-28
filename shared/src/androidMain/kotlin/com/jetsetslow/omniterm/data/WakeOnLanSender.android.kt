package com.jetsetslow.omniterm.data

import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress

actual suspend fun sendWakeOnLanPacket(broadcastIp: String, port: Int, payload: ByteArray) {
    val address = InetAddress.getByName(broadcastIp)
    val packet = DatagramPacket(payload, payload.size, address, port)
    DatagramSocket().use { socket ->
        socket.broadcast = true
        socket.send(packet)
    }
}
