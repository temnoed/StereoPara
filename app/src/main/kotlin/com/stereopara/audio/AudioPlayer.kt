package com.stereopara.audio

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.util.Log
import android.media.AudioTrack.Builder as TrackBuilder

class AudioPlayer(
    private val sampleRate: Int = 44100,
    private val channelConfig: Int = AudioFormat.CHANNEL_OUT_MONO,
    private val audioFormat: Int = AudioFormat.ENCODING_PCM_16BIT
) {
    private var track: AudioTrack? = null
    private var bufferBytes = 0

    fun start() {
        val minBuf = AudioTrack.getMinBufferSize(sampleRate, channelConfig, audioFormat)
        bufferBytes = minBuf
        Log.d("StereoPara", "AudioTrack minBuf=$minBuf bytes (${minBuf * 1000 / (sampleRate * 2)} ms)")
        track = TrackBuilder()
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                    .build()
            )
            .setAudioFormat(
                AudioFormat.Builder()
                    .setSampleRate(sampleRate)
                    .setChannelMask(channelConfig)
                    .setEncoding(audioFormat)
                    .build()
            )
            .setBufferSizeInBytes(minBuf)
            .setTransferMode(AudioTrack.MODE_STREAM)
            .setPerformanceMode(AudioTrack.PERFORMANCE_MODE_LOW_LATENCY)
            .build()
        track?.play()
    }

    /**
     * Queue one full output buffer of silence. After this the software
     * prebuffer is no longer drained into AudioTrack at startup, so the
     * configured delay stays exact and every slider step has an effect.
     */
    fun primeWithSilence() {
        val n = bufferBytes
        if (n > 0) track?.write(ByteArray(n), 0, n)
    }

    fun write(data: ByteArray) {
        track?.write(data, 0, data.size)
    }

    fun stop() {
        try {
            track?.stop()
            track?.release()
        } catch (_: Exception) {}
        track = null
    }
}
