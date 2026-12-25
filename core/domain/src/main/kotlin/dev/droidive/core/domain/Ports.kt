package dev.droidive.core.domain

import java.time.Instant
import kotlinx.coroutines.flow.Flow

interface CredentialVault {
    suspend fun store(apiKey: String, provider: ApiProvider = ApiProvider.OPENAI)
    suspend fun load(): String?
    suspend fun delete()
    suspend fun view(): CredentialView
    suspend fun markVerified(verified: Boolean, failureCategory: String? = null)
}

interface ConsentRepository {
    fun observe(): Flow<NoticeAcceptance>
    suspend fun accept(version: Int, atUtc: Instant)
    suspend fun decline()
    suspend fun current(): NoticeAcceptance
}

sealed interface CredentialValidation {
    data class Valid(val normalized: String) : CredentialValidation
    data class Invalid(val reason: String) : CredentialValidation
}

object LocalCredentialValidator {
    const val MAX_LENGTH = 512

    fun validate(raw: String): CredentialValidation {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return CredentialValidation.Invalid("Enter a personal API key.")
        if (trimmed.length > MAX_LENGTH) return CredentialValidation.Invalid("The API key is too long.")
        if (trimmed.any { it.isWhitespace() || it.isISOControl() }) {
            return CredentialValidation.Invalid("The API key must not contain spaces or control characters.")
        }
        return CredentialValidation.Valid(trimmed)
    }
}

enum class ProviderValidationCategory {
    VALID,
    MALFORMED_CREDENTIAL,
    AUTHENTICATION_FAILED,
    PERMISSION_DENIED,
    MODEL_UNAVAILABLE,
    RATE_LIMITED,
    CONNECTIVITY_FAILURE,
}

data class ProviderValidationResult(
    val category: ProviderValidationCategory,
    val sanitizedMessage: String,
)

fun interface CredentialValidator {
    suspend fun validate(apiKey: String): ProviderValidationResult
}

interface ScreenObserver {
    suspend fun capture(reason: String): SnapshotObservation
}

sealed interface SnapshotObservation {
    data class Available(
        val snapshotId: SnapshotId,
        val generation: Long,
        val appPackage: String,
        val windowId: Long,
        val screenFingerprint: String,
        val complete: Boolean,
        val nodes: List<ObservedNode>,
    ) : SnapshotObservation

    data class Unavailable(val reason: String) : SnapshotObservation
}

data class ObservedNode(
    val ref: String,
    val role: String,
    val label: String?,
    val text: String?,
    val editable: Boolean,
    val enabled: Boolean,
    val actions: List<String>,
    val parentRef: String?,
    val bounds: List<Int>?,
)

sealed interface DispatchResult {
    data class Attempted(val apiAccepted: Boolean, val sanitizedDetail: String? = null) : DispatchResult
    data class Rejected(val reason: String) : DispatchResult
    data class NotAttempted(val reason: String) : DispatchResult
}

enum class JournalState {
    PROPOSED,
    AUTHORIZED,
    DISPATCHING,
    DISPATCH_REJECTED,
    VERIFYING,
    VERIFIED_SUCCESS,
    VERIFIED_FAILURE,
    CANCELLED_BEFORE_DISPATCH,
    OUTCOME_UNCERTAIN,
}

data class ActionJournalRecord(
    val actionId: ActionId,
    val taskId: TaskId,
    val revision: TaskRevision,
    val tool: GenericTool,
    val effectFingerprint: String,
    val state: JournalState,
    val beforeSnapshotId: String? = null,
    val afterSnapshotId: String? = null,
    val outcomeDetail: String? = null,
    val createdAtUtc: Instant,
    val updatedAtUtc: Instant,
)

interface TaskJournal {
    suspend fun record(record: ActionJournalRecord)
    suspend fun update(actionId: ActionId, state: JournalState, afterSnapshotId: String? = null, detail: String? = null, atUtc: Instant)
    suspend fun find(actionId: ActionId): ActionJournalRecord?
    suspend fun incomplete(): List<ActionJournalRecord>
    suspend fun all(): List<ActionJournalRecord>
}

interface ConfirmationPresenter {
    suspend fun present(prompt: String): Boolean
}

interface OutcomeReporter {
    suspend fun report(userFacingText: String, kind: String)
}

data class AuthorizationRequest(
    val context: PolicyContext,
    val proposal: PolicyProposal,
    val approvalId: ApprovalId? = null,
    val currentBinding: ApprovalBinding? = null,
    val nowMs: Long,
)

interface AuthorizationPolicyPort {
    fun evaluate(request: AuthorizationRequest): AuthorizationDecision
}

sealed interface AuthorizationDecision {
    data class Allowed(val authorization: SingleUseAuthorization) : AuthorizationDecision
    data class RequiresApproval(val risk: RiskClass, val prompt: String, val binding: ApprovalBinding) : AuthorizationDecision
    data class RequiresClarification(val reason: String) : AuthorizationDecision
    data class Prohibited(val reason: String) : AuthorizationDecision
    data class Rejected(val reason: String) : AuthorizationDecision
}

/**
 * Non-serializable, single-use authority to dispatch one exact action. It is never sent to a model.
 */
class SingleUseAuthorization internal constructor(
    val actionId: ActionId,
    val taskRevision: TaskRevision,
    val sessionGeneration: Long,
    val binding: ApprovalBinding,
    internal val consumedFlag: SingleUseFlag,
) {
    fun consume(): Boolean = consumedFlag.consume()
}

class SingleUseFlag {
    private var consumed = false
    fun consume(): Boolean {
        if (consumed) return false
        consumed = true
        return true
    }
}

data class MemoryFact(
    val id: MemoryId,
    val factKey: String,
    val subject: String,
    val predicate: String,
    val relationship: String? = null,
    val value: String,
    val sourceType: String,
    val confidence: Double,
    val status: String = "active",
    val firstObservedAtUtc: Instant,
    val lastConfirmedAtUtc: Instant,
    val evidenceTurnIds: List<String> = emptyList(),
    val evidenceSessionIds: List<String> = emptyList(),
    val supersedesId: MemoryId? = null,
)

interface MemoryRepository {
    suspend fun activeFacts(): List<MemoryFact>
    suspend fun save(fact: MemoryFact)
    suspend fun findById(id: MemoryId): MemoryFact?
}

data class SuppressionBoundary(
    val id: String,
    val factKey: String,
    val sourceSessionIds: Set<String>,
    val sourceTurnIds: Set<String>,
    val createdAtUtc: Instant,
)
