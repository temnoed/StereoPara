package com.stereopara.audio

import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/**
 * Thread-safe circular buffer of 16-bit PCM samples (Shorts).
 * Network thread calls write(); audio thread calls read().
 *
 * Playback always runs at 1.0x here. Phase changes are performed by the
 * service with a short crossfade (skip ahead) or a short silence insert
 * (delay), so the music tempo never changes.
 */
class JitterBuffer(
    private val capacitySamples: Int
) {
    private val buf = ShortArray(capacitySamples)
    private var writePos = 0
    private var readPos = 0
    private var available = 0
    private val lock = ReentrantLock()

    val level: Int get() = lock.withLock { available }

    fun write(samples: ShortArray) {
        lock.withLock {
            for (s in samples) {
                if (available < capacitySamples) {
                    buf[writePos] = s
                    writePos = (writePos + 1) % capacitySamples
                    available++
                } else {
                    // Overflow: drop oldest. With a 2s buffer this is rare.
                    readPos = (readPos + 1) % capacitySamples
                    buf[writePos] = s
                    writePos = (writePos + 1) % capacitySamples
                }
            }
        }
    }

    /**
     * Read [count] samples into a byte array (little-endian 16-bit).
     * Samples are copied verbatim; under-runs are filled with silence.
     */
    fun read(count: Int): ByteArray {
        val out = ByteArray(count * 2)
        lock.withLock {
            var i = 0
            while (i < count) {
                if (available > 0) {
                    val s = buf[readPos]
                    readPos = (readPos + 1) % capacitySamples
                    available--
                    out[i * 2] = (s.toInt() and 0xFF).toByte()
                    out[i * 2 + 1] = ((s.toInt() shr 8) and 0xFF).toByte()
                } else {
                    out[i * 2] = 0
                    out[i * 2 + 1] = 0
                }
                i++
            }
        }
        return out
    }

    /** Advance the read pointer by up to [count] samples; returns how many were skipped. */
    fun skip(count: Int): Int {
        if (count <= 0) return 0
        return lock.withLock {
            val n = minOf(count, available)
            if (n > 0) {
                readPos = (readPos + n) % capacitySamples
                available -= n
            }
            n
        }
    }

    fun clear() {
        lock.withLock {
            writePos = 0
            readPos = 0
            available = 0
        }
    }
}
