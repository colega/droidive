package dev.droidive.core.protocol

import dev.droidive.core.domain.TurnId

data class VoiceSessionConfig(
    val model: String = "gpt-live-1.2",
    val voice: String = "alloy",
    val sampleRateHz: Int = 24_000,
    val channels: Int = 1,
    val clientDelegation: Boolean = true,
    val enableInputTranscription: Boolean = true,
    val enableOutputTranscription: Boolean = true,
    val instructions: String = DEFAULT_INSTRUCTIONS,
) {
    companion object {
        const val DEFAULT_INSTRUCTIONS =
            "You are the conversational voice frontend for DroiDive. Be concise and hands-free friendly. " +
                "Never claim an external action succeeded unless the client reports a verified result. " +
                "You cannot authorize any action. When a task requires an Android operation in another app, " +
                "delegate it to the client as structured work. Do not invent application state."
    }
}

data class PcmFrame(
    val bytes: ByteArray,
    val sampleRateHz: Int,
    val sequence: Long,
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is PcmFrame) return false
        return bytes.contentEquals(other.bytes) && sampleRateHz == other.sampleRateHz && sequence == other.sequence
    }

    override fun hashCode(): Int {
        var result = bytes.contentHashCode()
        result = 31 * result + sampleRateHz
        result = 31 * result + sequence.hashCode()
        return result
    }
}

sealed interface VoiceEvent {
    val atMs: Long
    val connectionId: String

    data class SessionReady(
        override val connectionId: String,
        override val atMs: Long,
        val providerSessionId: String? = null,
        val resolvedModel: String? = null,
    ) : VoiceEvent

    data class UserSpeechStarted(
        override val connectionId: String,
        override val atMs: Long,
        val turnId: TurnId,
    ) : VoiceEvent

    data class UserTextDelta(
        override val connectionId: String,
        override val atMs: Long,
        val turnId: TurnId,
        val text: String,
    ) : VoiceEvent

    data class UserTurnComplete(
        override val connectionId: String,
        override val atMs: Long,
        val turnId: TurnId,
        val finalized: Boolean,
    ) : VoiceEvent

    data class AssistantOutputStarted(
        override val connectionId: String,
        override val atMs: Long,
        val turnId: TurnId,
    ) : VoiceEvent

    data class AssistantTextDelta(
        override val connectionId: String,
        override val atMs: Long,
        val turnId: TurnId,
        val text: String,
    ) : VoiceEvent

    data class AssistantAudioDelta(
        override val connectionId: String,
        override val atMs: Long,
        val turnId: TurnId?,
        val pcm: ByteArray,
    ) : VoiceEvent {
        override fun equals(other: Any?): Boolean {
            if (this === other) return true
            if (other !is AssistantAudioDelta) return false
            return pcm.contentEquals(other.pcm) && turnId == other.turnId && atMs == other.atMs && connectionId == other.connectionId
        }

        override fun hashCode(): Int {
            var result = pcm.contentHashCode()
            result = 31 * result + (turnId?.hashCode() ?: 0)
            result = 31 * result + atMs.hashCode()
            result = 31 * result + connectionId.hashCode()
            return result
        }
    }

    data class AssistantTurnComplete(
        override val connectionId: String,
        override val atMs: Long,
        val turnId: TurnId,
        val interrupted: Boolean = false,
    ) : VoiceEvent

    data class DelegationRequested(
        override val connectionId: String,
        override val atMs: Long,
        val delegationId: String,
        val associatedUserTurnId: TurnId? = null,
        val payload: String? = null,
    ) : VoiceEvent

    data class Commentary(
        override val connectionId: String,
        override val atMs: Long,
        val text: String,
    ) : VoiceEvent

    data class UsageUpdated(
        override val connectionId: String,
        override val atMs: Long,
        val providerSessionId: String?,
        val activeSeconds: Long?,
        val standbySeconds: Long? = null,
        val final: Boolean = false,
        val sourceEventId: String,
        val sourceEventType: String,
    ) : VoiceEvent

    data class ProviderError(
        override val connectionId: String,
        override val atMs: Long,
        val category: String,
        val message: String,
        val recoverable: Boolean,
    ) : VoiceEvent

    data class SessionClosed(
        override val connectionId: String,
        override val atMs: Long,
        val graceful: Boolean,
        val activeSeconds: Long? = null,
    ) : VoiceEvent
}

data class VoiceContextUpdate(
    val summary: String? = null,
    val pendingTaskSummary: String? = null,
    val verifiedResults: List<String> = emptyList(),
    val gapMarker: String? = null,
)

sealed interface ConnectionResult {
    data class Connected(val connectionId: String, val providerSessionId: String?) : ConnectionResult
    data class Failure(val category: FailureCategory, val sanitizedMessage: String, val retryable: Boolean) : ConnectionResult
}

enum class FailureCategory {
    AUTHENTICATION,
    PERMISSION,
    MODEL_UNAVAILABLE,
    RATE_LIMITED,
    CONNECTIVITY,
    PROTOCOL,
    MALFORMED_CREDENTIAL,
    UNKNOWN,
}

interface VoiceTransport {
    val events: kotlinx.coroutines.flow.Flow<VoiceEvent>
    suspend fun connect(config: VoiceSessionConfig, connectionId: String): ConnectionResult
    suspend fun submitAudio(frame: PcmFrame)
    suspend fun submitContext(update: VoiceContextUpdate)
    suspend fun interruptOutput()
    suspend fun close(graceful: Boolean): Long?
}
