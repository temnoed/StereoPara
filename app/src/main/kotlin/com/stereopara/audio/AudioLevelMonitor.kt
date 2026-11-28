package com.stereopara.audio

import kotlin.math.log10
import kotlin.math.sqrt

/**
 * Shared, lock-free audio level meter.
 *
 * The service (master capture loop / slave receive loop) pushes PCM chunks here,
 * and the UI polls [level] a few times per second to draw the indicator.
 */
object AudioLevelMonitor {

    /** True while the stereo link is running (started, not stopped). */
    @Volatile
    var running: Boolean = false

    /** Smoothed level in the 0..1 range (0 = silence, 1 = full scale). */
    @Volatile
    var level: Float = 0f
        private set

    /** Number of PCM packets seen since start, useful for debugging. */
    @Volatile
    var packets: Long = 0L
        private set

    /** Human-readable status shown in the UI (e.g. gateway discovery result). */
    @Volatile
    var status: String = ""
        private set

    fun setStatus(text: String) {
        status = text
    }

    fun start() {
        running = true
        level = 0f
        packets = 0L
        status = ""
    }

    fun stop() {
        running = false
        level = 0f
    }

    /** Feed a chunk of 16-bit little-endian PCM (mono or interleaved stereo). */
    fun updateFromPcm16(data: ByteArray, offset: Int, length: Int) {
        val samples = length / 2
        if (samples <= 0) return
        var sum = 0.0
        var i = offset
        val end = offset + samples * 2
        while (i + 1 < end) {
            val s = (((data[i + 1].toInt() shl 8) or (data[i].toInt() and 0xFF)).toShort()).toInt()
            sum += (s.toDouble() * s.toDouble())
            i += 2
        }
        applyRms(sqrt(sum / samples))
    }

    /** Feed already-decoded 16-bit samples. */
    fun updateFromShorts(shorts: ShortArray) {
        if (shorts.isEmpty()) return
        var sum = 0.0
        for (s in shorts) {
            sum += (s.toDouble() * s.toDouble())
        }
        applyRms(sqrt(sum / shorts.size))
    }

    private fun applyRms(rms: Double) {
        // Map roughly -60 dB .. -6 dB to 0..1
        val db = 20.0 * log10(if (rms < 1e-7) 1e-7 else rms / 32768.0)
        val target = (((db + 60.0) / 54.0).coerceIn(0.0, 1.0)).toFloat()
        // Fast attack, slow decay for a pleasant VU-meter feel.
        val current = level
        level = if (target > current) {
            current + (target - current) * 0.7f
        } else {
            current * 0.85f + target * 0.15f
        }
        packets++
    }
}
