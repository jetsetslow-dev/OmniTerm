package com.jetsetslow.omniterm.data

expect suspend fun sendWakeOnLanPacket(broadcastIp: String, port: Int, payload: ByteArray)
