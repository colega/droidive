package dev.droidive.core.domain

enum class VoiceCommand {
    STOP_SESSION,
    CANCEL_TASK,
    AFFIRM_APPROVAL,
    REFUSE_APPROVAL,
    NONE,
}

/**
 * Deterministic recognition of clear user control phrases from trusted user transcript text.
 * Recognition is intentionally conservative and only supplements the execution model.
 */
object VoiceCommandParser {
    private val stopSessionPhrases = setOf(
        "stop listening",
        "end the session",
        "end session",
        "stop the session",
    )

    private val cancelTaskPhrases = setOf(
        "stop",
        "cancel",
        "cancel that",
        "cancel it",
        "stop that",
        "stop it",
        "never mind",
        "nevermind",
        "forget it",
    )

    private val refusals = setOf(
        "no",
        "no thanks",
        "dont",
        "do not",
        "dont send it",
        "do not send it",
        "cancel that",
        "stop",
    )

    private val ambiguousTokens = setOf(
        "but", "wait", "actually", "no", "not", "maybe", "unless", "except", "however",
    )

    fun parseFinalUserUtterance(text: String): VoiceCommand {
        val normalized = normalize(text)
        if (normalized.isEmpty()) return VoiceCommand.NONE
        if (normalized in stopSessionPhrases) return VoiceCommand.STOP_SESSION
        if (normalized in cancelTaskPhrases) return VoiceCommand.CANCEL_TASK
        if (normalized in refusals) return VoiceCommand.REFUSE_APPROVAL
        if (isUnambiguousAffirmation(normalized)) return VoiceCommand.AFFIRM_APPROVAL
        return VoiceCommand.NONE
    }

    fun isUnambiguousAffirmation(text: String): Boolean {
        val normalized = normalize(text)
        if (normalized.isEmpty()) return false
        val tokens = normalized.split(' ').filter { it.isNotEmpty() }
        if (tokens.any { it in ambiguousTokens }) return false
        if (normalized in setOf(
                "yes",
                "yes send it",
                "yes send",
                "send it",
                "send now",
                "yes please send it",
                "confirm",
                "i confirm",
                "yes do it",
            )
        ) {
            return true
        }
        return false
    }

    fun normalize(text: String): String =
        text.lowercase()
            .replace(Regex("[’']"), "")
            .replace(Regex("[^a-z0-9\\s]"), " ")
            .replace(Regex("\\s+"), " ")
            .trim()

    fun requiresApprovalPhrase(normalized: String): Boolean = normalized.startsWith("i confirm") || normalized.startsWith("yes send")
}

/**
 * Validates that an approval utterance is fresh, follows the exact presented prompt, and is not
 * ambiguous. Voice is evidence of a spoken response, not biometric authentication.
 */
object ApprovalSpeechValidator {
    enum class Result { ACCEPTED, NOT_AFFIRMATIVE, AMBIGUOUS, EARLY, PROMPT_NOT_PRESENTED, EXPIRED, WRONG_TURN }

    fun validate(
        utterance: String,
        promptTurnId: TurnId,
        utteranceTurnId: TurnId,
        utteranceSequence: Int,
        promptSequence: Int,
        promptFullyPresented: Boolean,
        elapsedSincePromptMs: Long,
        approvalLifetimeMs: Long,
        activeConfirmationCount: Int,
    ): Result {
        if (!promptFullyPresented) return Result.PROMPT_NOT_PRESENTED
        if (utteranceTurnId == promptTurnId || utteranceSequence <= promptSequence) return Result.WRONG_TURN
        if (elapsedSincePromptMs > approvalLifetimeMs) return Result.EXPIRED
        val normalized = VoiceCommandParser.normalize(utterance)
        if (normalized in setOf("yes", "yes please", "do it", "ok", "okay")) {
            if (activeConfirmationCount != 1) return Result.AMBIGUOUS
        }
        if (normalized in setOf("no", "no thanks", "dont", "do not")) return Result.NOT_AFFIRMATIVE
        return if (VoiceCommandParser.isUnambiguousAffirmation(utterance)) Result.ACCEPTED else Result.NOT_AFFIRMATIVE
    }
}
