package com.stereopara.audio

import android.media.AudioFormat
import android.media.AudioPlaybackCaptureConfiguration
import android.media.AudioRecord
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager

class AudioCapture(
    private val mediaProjection: MediaProjection,
    private val sampleRate: Int = 44100
) {
    private var recorder: AudioRecord? = null

    fun start(): Boolean {
        val config = AudioPlaybackCaptureConfiguration.Builder(mediaProjection)
            .addMatchingUsage(android.media.AudioAttributes.USAGE_MEDIA)
            .addMatchingUsage(android.media.AudioAttributes.USAGE_GAME)
            .addMatchingUsage(android.media.AudioAttributes.USAGE_UNKNOWN)
            .build()

        val minBuf = AudioRecord.getMinBufferSize(
            sampleRate,
            AudioFormat.CHANNEL_IN_STEREO,
            AudioFormat.ENCODING_PCM_16BIT
        )

        recorder = AudioRecord.Builder()
            .setAudioFormat(
                AudioFormat.Builder()
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .setSampleRate(sampleRate)
                    .setChannelMask(AudioFormat.CHANNEL_IN_STEREO)
                    .build()
            )
            .setBufferSizeInBytes(minBuf * 2)
            .setAudioPlaybackCaptureConfig(config)
            .build()

        val rec = recorder ?: return false
        if (rec.state != AudioRecord.STATE_INITIALIZED) {
            android.util.Log.e("StereoPara", "AudioRecord not initialized, state=${rec.state}")
            return false
        }
        return try {
            rec.startRecording()
            val ok = rec.recordingState == AudioRecord.RECORDSTATE_RECORDING
            android.util.Log.d("StereoPara", "AudioRecord.startRecording -> recording=$ok")
            ok
        } catch (e: Exception) {
            android.util.Log.e("StereoPara", "AudioRecord.startRecording failed", e)
            false
        }
    }

    fun read(buffer: ByteArray): Int {
        return recorder?.read(buffer, 0, buffer.size) ?: -1
    }

    fun stop() {
        try {
            recorder?.stop()
            recorder?.release()
        } catch (_: Exception) {}
        recorder = null
    }
}
