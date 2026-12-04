package com.nagaviewer.client

import java.io.IOException
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.SocketTimeoutException
import java.nio.ByteBuffer
import java.nio.ByteOrder

internal class UdpH264StreamReader(
    private val host: String,
    private val udpPort: Int,
    private val tokenHex: String
) {
    private val assemblies = HashMap<Long, NalAssembly>()
    private var heartbeatCounter = 0
    @Volatile
    private var socket: DatagramSocket? = null

    @Throws(IOException::class)
    fun read(onAccessUnit: (ByteArray) -> Unit) {
        val token = tokenHex.chunked(2).map { it.toInt(16).toByte() }.toByteArray()
        DatagramSocket().use { socket ->
            this.socket = socket
            socket.soTimeout = HEARTBEAT_INTERVAL_MS
            val serverAddress = InetAddress.getByName(host)
            sendControl(socket, serverAddress, 1, token)

            while (true) {
                val packet = DatagramPacket(ByteArray(MAX_DATAGRAM), MAX_DATAGRAM)
                try {
                    socket.receive(packet)
                } catch (_: SocketTimeoutException) {
                    sendControl(socket, serverAddress, 2, token)
                    continue
                }
                val buffer = packet.data
                if (packet.length < 13) continue
                if (!buffer.copyOfRange(0, 4).contentEquals(MAGIC)) continue

                val view = ByteBuffer.wrap(buffer, 0, packet.length).order(ByteOrder.LITTLE_ENDIAN)
                view.position(4)
                val sequence = view.int.toLong() and 0xffffffffL
                val partIndex = view.short.toInt() and 0xffff
                val partCount = view.short.toInt() and 0xffff
                view.position(13)
                if (partCount == 0 || partIndex >= partCount || partCount > MAX_PARTS) continue

                if (!assemblies.containsKey(sequence) && assemblies.size >= MAX_PENDING_ACCESS_UNITS) {
                    assemblies.keys.minOrNull()?.let(assemblies::remove)
                }
                val assembly = assemblies.getOrPut(sequence) { NalAssembly(partCount) }
                if (assembly.parts.size != partCount) {
                    assemblies.remove(sequence)
                    continue
                }
                if (assembly.parts[partIndex] != null) continue
                val payloadLength = packet.length - 13
                val payload = ByteArray(payloadLength)
                view.get(payload)
                assembly.parts[partIndex] = payload
                assembly.receivedParts++

                if (assembly.receivedParts == assembly.parts.size) {
                    val parts = assembly.parts.filterNotNull()
                    val accessUnit = ByteArray(parts.sumOf { it.size })
                    var offset = 0
                    parts.forEach { part ->
                        part.copyInto(accessUnit, offset)
                        offset += part.size
                    }
                    assemblies.remove(sequence)
                    onAccessUnit(accessUnit)

                    heartbeatCounter++
                    if (heartbeatCounter >= 10) {
                        sendControl(socket, serverAddress, 2, token)
                        heartbeatCounter = 0
                    }
                }
            }
        }
    }

    fun leave() {
        val activeSocket = socket ?: return
        try {
            val token = tokenHex.chunked(2).map { it.toInt(16).toByte() }.toByteArray()
            val packet = ByteArray(17)
            packet[0] = 3
            token.copyInto(packet, 1)
            activeSocket.send(DatagramPacket(packet, packet.size, InetAddress.getByName(host), udpPort))
        } catch (_: Exception) {
        } finally {
            activeSocket.close()
            socket = null
        }
    }

    private fun sendControl(socket: DatagramSocket, address: InetAddress, kind: Int, token: ByteArray) {
        val packet = ByteArray(17)
        packet[0] = kind.toByte()
        token.copyInto(packet, 1)
        socket.send(DatagramPacket(packet, packet.size, address, udpPort))
    }

    private class NalAssembly(val partCount: Int) {
        val parts = arrayOfNulls<ByteArray>(partCount)
        var receivedParts = 0
    }

    private companion object {
        val MAGIC = "NAVA".toByteArray(Charsets.US_ASCII)
        const val MAX_DATAGRAM = 4096
        const val MAX_PARTS = 2048
        const val MAX_PENDING_ACCESS_UNITS = 8
        const val HEARTBEAT_INTERVAL_MS = 1000
    }
}
