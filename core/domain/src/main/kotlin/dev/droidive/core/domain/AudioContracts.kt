package dev.droidive.core.domain

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow

data class AudioConfig(
    val providerSampleRateHz: Int = 24_000,
    val channels: Int = 1,
    val frameDurationMs: Int = 20,
    val targetPlaybackQueueMs: Int = 240,
    val maxPlaybackQueueMs: Int = 1_500,
) {
    val samplesPerFrame: Int get() = providerSampleRateHz * frameDurationMs / 1_000
    val bytesPerFrame: Int get() = samplesPerFrame * 2 * channels
}

data class AudioChunk(
    val bytes: ByteArray,
    val sampleRateHz: Int,
    val sequence: Long,
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is AudioChunk) return false
        return bytes.contentEquals(other.bytes) && sampleRateHz == other.sampleRateHz && sequence == other.sequence
    }

    override fun hashCode(): Int {
        var result = bytes.contentHashCode()
        result = 31 * result + sampleRateHz
        result = 31 * result + sequence.hashCode()
        return result
    }
}

sealed interface AudioEvent {
    data object SpeechOnset : AudioEvent
    data object PlaybackUnderrun : AudioEvent
    data class PlaybackExpired(val expiredMs: Int) : AudioEvent
    data class RouteChanged(val route: AudioRoute) : AudioEvent
    data class FocusLost(val permanent: Boolean) : AudioEvent
    data object CaptureSilenced : AudioEvent
    data class CaptureError(val sanitizedCategory: String) : AudioEvent
}

interface AudioEngine {
    val route: StateFlow<AudioRoute>
    val events: Flow<AudioEvent>
    val capture: Flow<AudioChunk>
    suspend fun start(config: AudioConfig)
    suspend fun stop()
    suspend fun interruptPlayback()
    suspend fun submitPlayback(pcm: ByteArray): Boolean
}
