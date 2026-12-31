package com.airchat.bt.ble

import kotlin.math.ceil

object FrameType {
    const val HELLO: Byte = 0x01
    const val ENC_TEXT: Byte = 0x02
    const val ENC_ACK: Byte = 0x03
    const val ENC_FILE_META: Byte = 0x04
    const val ENC_FILE_CHUNK: Byte = 0x05
    const val ENC_PROFILE: Byte = 0x06
    const val PING: Byte = 0x07
    const val ENC_TYPING: Byte = 0x08
    const val ENC_FILE_DONE: Byte = 0x09
    const val ENC_REACTION: Byte = 0x0A
    const val ENC_EDIT: Byte = 0x0B
    const val ENC_DELETE: Byte = 0x0C
    const val ENC_PIN: Byte = 0x0D
    const val ENC_WAVE: Byte = 0x0E
    const val MESH_BROADCAST: Byte = 0x0F
}

data class DecodedFrame(val type: Byte, val payload: ByteArray)

object BleProtocol {
    const val HEADER_SIZE = 7

    fun splitIntoChunks(seq: Int, type: Byte, payload: ByteArray, maxPacketSize: Int): List<ByteArray> {
        val bodyMax = (maxPacketSize - HEADER_SIZE).coerceAtLeast(1)
        val total = if (payload.isEmpty()) 1 else ceil(payload.size.toDouble() / bodyMax).toInt()
        require(total in 1..65535) { "Frame too large: $total chunks" }

        val result = ArrayList<ByteArray>(total)
        val s = seq and 0xFFFF
        for (i in 0 until total) {
            val start = i * bodyMax
            val end = minOf(start + bodyMax, payload.size)
            val len = end - start
            val packet = ByteArray(HEADER_SIZE + len)
            packet[0] = ((s ushr 8) and 0xFF).toByte()
            packet[1] = (s and 0xFF).toByte()
            packet[2] = ((i ushr 8) and 0xFF).toByte()
            packet[3] = (i and 0xFF).toByte()
            packet[4] = ((total ushr 8) and 0xFF).toByte()
            packet[5] = (total and 0xFF).toByte()
            packet[6] = type
            if (len > 0) System.arraycopy(payload, start, packet, HEADER_SIZE, len)
            result.add(packet)
        }
        return result
    }
}

class FrameReassembler {
    private class Pending(
        val type: Byte,
        val total: Int,
        val createdAt: Long = System.currentTimeMillis(),
        val chunks: MutableMap<Int, ByteArray> = HashMap()
    )

    private val pendingMap = HashMap<Int, Pending>()

    @Synchronized
    fun onChunk(packet: ByteArray): DecodedFrame? {
        if (packet.size < BleProtocol.HEADER_SIZE) return null
        val now = System.currentTimeMillis()
        pendingMap.entries.removeAll { now - it.value.createdAt > 30_000L }

        val seq = ((packet[0].toInt() and 0xFF) shl 8) or (packet[1].toInt() and 0xFF)
        val idx = ((packet[2].toInt() and 0xFF) shl 8) or (packet[3].toInt() and 0xFF)
        val total = ((packet[4].toInt() and 0xFF) shl 8) or (packet[5].toInt() and 0xFF)
        val type = packet[6]
        if (total <= 0 || idx >= total) return null

        val body = packet.copyOfRange(BleProtocol.HEADER_SIZE, packet.size)
        val entry = pendingMap.getOrPut(seq) { Pending(type, total) }
        if (entry.total != total || entry.type != type) {
            pendingMap.remove(seq)
            return null
        }
        entry.chunks[idx] = body
        if (entry.chunks.size < total) return null

        pendingMap.remove(seq)
        var size = 0
        for (i in 0 until total) size += entry.chunks[i]?.size ?: return null
        val full = ByteArray(size)
        var offset = 0
        for (i in 0 until total) {
            val part = entry.chunks[i]!!
            System.arraycopy(part, 0, full, offset, part.size)
            offset += part.size
        }
        return DecodedFrame(type, full)
    }

    @Synchronized
    fun clear() = pendingMap.clear()
}
