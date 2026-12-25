package dev.droidive.core.domain

import java.time.Instant

const val CURRENT_NOTICE_VERSION = 2

data class NoticeAcceptance(
    val noticeVersion: Int = CURRENT_NOTICE_VERSION,
    val acceptedVersion: Int? = null,
    val acceptedAtUtc: Instant? = null,
) {
    val isCurrent: Boolean
        get() = acceptedVersion == noticeVersion
}

enum class CredentialStatus {
    NOT_CONFIGURED,
    SAVED_NOT_VERIFIED,
    VERIFIED,
    REJECTED,
}

enum class ApiProvider {
    OPENAI,
    OPENROUTER,
}

data class CredentialView(
    val status: CredentialStatus,
    val lastValidatedAtUtc: Instant? = null,
    val failureCategory: String? = null,
    val provider: ApiProvider = ApiProvider.OPENAI,
)

data class PermissionSnapshot(
    val microphoneGranted: Boolean = false,
    val notificationGranted: Boolean = false,
    val accessibilityEnabled: Boolean = false,
    val deviceLocked: Boolean = false,
    val networkAvailable: Boolean = false,
    val sessionVisible: Boolean = false,
)

enum class AudioRoute {
    BUILT_IN_SPEAKER,
    BUILT_IN_EARPIECE,
    WIRED_HEADSET,
    BLUETOOTH,
    UNKNOWN,
}

enum class SessionPhase {
    IDLE,
    CHECKING,
    BLOCKED,
    CONNECTING,
    ACTIVE,
    RECONNECTING,
    SUSPENDED,
    STOPPING,
}

enum class VoicePhase {
    SILENT,
    LISTENING,
    SPEAKING,
    INTERRUPTING,
}

enum class TaskState {
    IDLE,
    RECEIVED,
    CLARIFYING,
    OBSERVING,
    DECIDING,
    AUTHORIZING,
    AWAITING_APPROVAL,
    PREFLIGHT,
    DISPATCHING,
    VERIFYING,
    SUCCEEDED,
    FAILED,
    CANCELLED,
    DEFERRED,
    UNCERTAIN,
}

enum class Speaker {
    USER,
    ASSISTANT,
    SYSTEM,
}

enum class TurnStatus {
    PARTIAL,
    FINALIZED,
    INTERRUPTED,
    GAP,
}

data class TranscriptTurn(
    val turnId: TurnId,
    val sessionId: SessionId,
    val speaker: Speaker,
    val text: String,
    val sequence: Int,
    val startElapsedMs: Long,
    val endElapsedMs: Long? = null,
    val status: TurnStatus = TurnStatus.PARTIAL,
    val providerFinalized: Boolean = false,
    val interruptionMarker: Boolean = false,
)

data class SessionRecord(
    val sessionId: SessionId,
    val startedAtUtc: Instant,
    val endedAtUtc: Instant? = null,
    val durationMs: Long = 0,
    val startZoneId: String = "UTC",
    val status: String = "INCOMPLETE",
    val voiceModel: String? = null,
    val executionModel: String? = null,
    val transport: String? = null,
    val costCompleteness: String = "PROVISIONAL",
)

data class CapabilityStatus(
    val consentCurrent: Boolean,
    val credentialStatus: CredentialStatus,
    val microphoneGranted: Boolean,
    val notificationGranted: Boolean,
    val accessibilityEnabled: Boolean,
    val deviceLocked: Boolean,
) {
    val canStartVoice: Boolean
        get() = consentCurrent &&
            credentialStatus != CredentialStatus.NOT_CONFIGURED &&
            microphoneGranted &&
            notificationGranted

    val canControlOtherApps: Boolean
        get() = consentCurrent && canStartVoice && accessibilityEnabled && !deviceLocked
}

enum class Gate {
    PRODUCT_NOTICE,
    ANDROID_PERMISSIONS,
    ACTION_APPROVAL,
}

sealed interface GateCheck {
    data object Allowed : GateCheck
    data class Denied(val gate: Gate, val reason: String) : GateCheck
}

object GateEvaluator {
    fun sessionStart(
        notice: NoticeAcceptance,
        credentialStatus: CredentialStatus,
        permission: PermissionSnapshot,
    ): GateCheck {
        if (!notice.isCurrent) {
            return GateCheck.Denied(Gate.PRODUCT_NOTICE, "Current notice acceptance is required.")
        }
        if (credentialStatus == CredentialStatus.NOT_CONFIGURED) {
            return GateCheck.Denied(Gate.ANDROID_PERMISSIONS, "Personal API key is not configured.")
        }
        if (!permission.microphoneGranted) {
            return GateCheck.Denied(Gate.ANDROID_PERMISSIONS, "Microphone permission is required.")
        }
        if (!permission.notificationGranted) {
            return GateCheck.Denied(Gate.ANDROID_PERMISSIONS, "Notification permission is required for visible background operation.")
        }
        if (!permission.sessionVisible) {
            return GateCheck.Denied(Gate.ANDROID_PERMISSIONS, "Start the session from the visible application.")
        }
        return GateCheck.Allowed
    }

    fun screenControl(
        notice: NoticeAcceptance,
        permission: PermissionSnapshot,
    ): GateCheck {
        if (!notice.isCurrent) {
            return GateCheck.Denied(Gate.PRODUCT_NOTICE, "Current notice acceptance is required.")
        }
        if (!permission.accessibilityEnabled) {
            return GateCheck.Denied(Gate.ANDROID_PERMISSIONS, "Accessibility service is not enabled.")
        }
        if (permission.deviceLocked) {
            return GateCheck.Denied(Gate.ANDROID_PERMISSIONS, "The device is locked. Screen control is suspended.")
        }
        return GateCheck.Allowed
    }
}
