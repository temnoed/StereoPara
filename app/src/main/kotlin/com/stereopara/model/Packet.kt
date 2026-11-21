package com.stereopara.model

import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Binary layout of an audio UDP packet:
 *  [0..3]  seq: Int32 (sequence number)
 *  [4..7]  ts:  Int32 (timestamp ms since session start)
 *  [8..N]  pcm:  raw 16-bit little-endian mono samples
 */
object AudioPacket {
    const val HEADER_SIZE = 8

    fun encode(seq: Int, ts: Int, pcm: ByteArray): ByteArray {
        val buf = ByteBuffer.allocate(HEADER_SIZE + pcm.size).order(ByteOrder.LITTLE_ENDIAN)
        buf.putInt(seq)
        buf.putInt(ts)
        buf.put(pcm)
        return buf.array()
    }

    fun decode(data: ByteArray, length: Int): Triple<Int, Int, ByteArray>? {
        if (length < HEADER_SIZE) return null
        val buf = ByteBuffer.wrap(data, 0, length).order(ByteOrder.LITTLE_ENDIAN)
        val seq = buf.getInt()
        val ts = buf.getInt()
        val pcm = ByteArray(length - HEADER_SIZE)
        buf.get(pcm)
        return Triple(seq, ts, pcm)
    }
}

object ControlPacket {
    const val SLAVE_HELLO = "SLAVE_HELLO"
    const val MASTER_ACK = "MASTER_ACK"
    const val CHANNEL_CHANGED = "CHANNEL_CHANGED"

    fun slaveHello(channel: Channel): String = "$SLAVE_HELLO:${channel.name}"
    fun masterAck(slot: Int): String = "$MASTER_ACK:$slot"
    fun channelChanged(channel: Channel): String = "$CHANNEL_CHANGED:${channel.name}"

    fun parse(text: String): Pair<String, String>? {
        val idx = text.indexOf(':')
        return if (idx < 0) Pair(text, "") else Pair(text.substring(0, idx), text.substring(idx + 1))
    }
}
