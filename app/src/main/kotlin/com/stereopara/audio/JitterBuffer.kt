package com.stereopara.audio

import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/**
 * Thread-safe circular buffer of 16-bit PCM samples (Shorts).
 * Network thread calls write(); audio thread calls read().
 * Includes simple drift correction: drops/duplicates a sample when the
 * buffer level drifts too far from the target.
 */
class JitterBuffer(
    private val capacitySamples: Int,
    private val targetSamples: Int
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
                    // overflow: drop oldest
                    readPos = (readPos + 1) % capacitySamples
                    buf[writePos] = s
                    writePos = (writePos + 1) % capacitySamples
                }
            }
        }
    }

    /**
     * Read [count] samples into a byte array (little-endian 16-bit).
     * Applies drift correction: if buffer too full, skip one sample;
     * if too empty, duplicate last sample.
     */
    fun read(count: Int): ByteArray {
        val out = ByteArray(count * 2)
        lock.withLock {
            var i = 0
            var lastSample: Short = 0
            while (i < count) {
                if (available > 0) {
                    val s = buf[readPos]
                    lastSample = s
                    readPos = (readPos + 1) % capacitySamples
                    available--
                    // drift correction: if too full, skip an extra sample
                    if (available > targetSamples + targetSamples / 4 && i < count - 1) {
                        if (available > 0) {
                            readPos = (readPos + 1) % capacitySamples
                            available--
                        }
                    }
                    out[i * 2] = (s.toInt() and 0xFF).toByte()
                    out[i * 2 + 1] = ((s.toInt() shr 8) and 0xFF).toByte()
                    i++
                } else {
                    // underrun: duplicate last sample
                    out[i * 2] = (lastSample.toInt() and 0xFF).toByte()
                    out[i * 2 + 1] = ((lastSample.toInt() shr 8) and 0xFF).toByte()
                    i++
                }
            }
        }
        return out
    }

    fun clear() {
        lock.withLock {
            writePos = 0
            readPos = 0
            available = 0
        }
    }
}
