package com.stereopara.audio

/**
 * Shared state between the Slave UI and the playback service.
 *
 * [targetDelayMs] is the amount of audio buffered before playback. Changing it
 * shifts the Slave earlier/later without changing the playback speed.
 */
object SyncState {
    const val MIN_DELAY_MS = 20
    const val MAX_DELAY_MS = 400
    const val DEFAULT_DELAY_MS = 100

    @Volatile
    var targetDelayMs: Int = DEFAULT_DELAY_MS

    /** Current buffer level in ms, updated by the service for the UI. */
    @Volatile
    var bufferMs: Int = 0
}
