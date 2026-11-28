package com.stereopara.network

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress

class UdpTransport(
    private val bindPort: Int,
    private val targetIp: String? = null,
    private val targetPort: Int? = null,
    private val soTimeoutMs: Int = 0
) {
    private var socket: DatagramSocket? = null
    private val buffer = ByteArray(2048)

    fun open() {
        socket = DatagramSocket(null).apply {
            reuseAddress = true
            bind(InetSocketAddress(bindPort))
            soTimeout = soTimeoutMs
        }
    }

    fun close() {
        socket?.close()
        socket = null
    }

    fun send(data: ByteArray, ip: String = targetIp!!, port: Int = targetPort!!) {
        val s = socket ?: return
        val addr = InetAddress.getByName(ip)
        val pkt = DatagramPacket(data, data.size, addr, port)
        s.send(pkt)
    }

    /**
     * Blocking receive. Caller should run in IO dispatcher.
     * Returns (data, length, senderIp) or null on error.
     */
    fun receive(): Triple<ByteArray, Int, String>? {
        val s = socket ?: return null
        return try {
            val pkt = DatagramPacket(buffer, buffer.size)
            s.receive(pkt)
            Triple(buffer.copyOf(pkt.length), pkt.length, pkt.address.hostAddress ?: "")
        } catch (e: Exception) {
            null
        }
    }

    suspend fun receiveSuspending(): Triple<ByteArray, Int, String>? = withContext(Dispatchers.IO) {
        receive()
    }
}
