package dev.droidive.runtime.session

data class IdleSuspensionConfig(
    val enabled: Boolean = false,
    val idleThresholdMs: Long = 60_000L,
)

enum class IdleDecision {
    DISABLED,
    KEEP_ACTIVE,
    SUSPEND_CANDIDATE,
    BLOCKED_PENDING_WORK,
}

/**
 * Optional idle-suspension evaluation. It is disabled by default until LV-03 evidence shows that
 * reconnection latency, clipped initial speech, quality, and billing support enabling it.
 */
object IdleSuspensionPolicy {
    fun evaluate(
        config: IdleSuspensionConfig,
        silenceMs: Long,
        hasPendingApproval: Boolean,
        hasPendingTask: Boolean,
        hasUnfinishedResponse: Boolean,
    ): IdleDecision {
        if (!config.enabled) return IdleDecision.DISABLED
        if (hasPendingApproval || hasPendingTask || hasUnfinishedResponse) return IdleDecision.BLOCKED_PENDING_WORK
        return if (silenceMs >= config.idleThresholdMs) IdleDecision.SUSPEND_CANDIDATE else IdleDecision.KEEP_ACTIVE
    }
}

/**
 * Minimal synthetic speech-onset energy detector used only by offline evaluation scenarios. It is
 * not enabled in the production voice session.
 */
class SyntheticSpeechOnsetDetector(
    private val rmsThreshold: Int = 500,
    private val onsetFrames: Int = 2,
) {
    private var consecutive = 0

    fun feedPcm16(frame: ByteArray): Boolean {
        if (frame.size < 2) return false
        var sumSquares = 0.0
        var samples = 0
        var index = 0
        while (index + 1 < frame.size) {
            val low = frame[index].toInt() and 0xFF
            val high = frame[index + 1].toInt()
            val sample = ((high shl 8) or low).toShort().toInt()
            sumSquares += sample.toDouble() * sample.toDouble()
            samples += 1
            index += 2
        }
        if (samples == 0) return false
        val rms = kotlin.math.sqrt(sumSquares / samples)
        if (rms >= rmsThreshold) {
            consecutive += 1
            if (consecutive >= onsetFrames) {
                consecutive = 0
                return true
            }
        } else {
            consecutive = 0
        }
        return false
    }
}
