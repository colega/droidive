package dev.droidive.core.domain

enum class GenericTool(val wire: String) {
    INSPECT_SCREEN("inspect_screen"),
    LOCATE("locate"),
    OPEN_APP("open_app"),
    TAP("tap"),
    TYPE("type"),
    SCROLL("scroll"),
    NAVIGATE_BACK("navigate_back"),
    GO_HOME("go_home"),
    VERIFY("verify"),
    REQUEST_CLARIFICATION("request_clarification"),
    DEFER("defer");

    val isMutation: Boolean
        get() = this == TAP || this == TYPE || this == SCROLL || this == OPEN_APP || this == NAVIGATE_BACK || this == GO_HOME
}

enum class RiskClass { NAVIGATION, REVERSIBLE_EDITING, SENSITIVE_ACTION, UNKNOWN_ACTION }

enum class EffectIntent {
    NAVIGATE,
    PREPARE_DRAFT,
    SEND_MESSAGE,
    PUBLISH,
    DELETE_CONTENT,
    PURCHASE,
    TRANSFER,
    SUBMIT,
    OTHER_SENSITIVE,
}

enum class PolicyEffectKind {
    FIELD_TEXT_EQUALS,
    SCREEN_CHANGED,
    TARGET_TAPPED,
    OUTGOING_MESSAGE_CREATED,
    APP_OPENED,
    SCROLLED,
    DRAFT_PREPARED,
    DELIVERY_STATUS,
    NONE,
    OTHER,
}

data class PolicyEffect(
    val kind: PolicyEffectKind,
    val recipient: String? = null,
    val channel: String? = null,
    val text: String? = null,
    val description: String? = null,
    val value: String? = null,
)

data class PolicyProposal(
    val tool: GenericTool,
    val nodeRef: String? = null,
    val text: String? = null,
    val textMode: String? = null,
    val direction: String? = null,
    val appLabel: String? = null,
    val proposedRisk: RiskClass = RiskClass.UNKNOWN_ACTION,
    val expectedEffect: PolicyEffect? = null,
    val targetRole: String? = null,
    val targetLabel: String? = null,
    val targetText: String? = null,
    val targetEnabled: Boolean? = null,
    val targetEditable: Boolean? = null,
    val targetSupportedActions: List<String> = emptyList(),
    val targetFocused: Boolean? = null,
    val hasExistingDraft: Boolean = false,
    val otherCandidateCount: Int = 0,
    val snapshotComplete: Boolean = true,
    val snapshotId: String? = null,
)

data class TaskScope(
    val goal: String,
    val allowedEffects: Set<EffectIntent>,
    val forbiddenEffects: Set<EffectIntent> = emptySet(),
    val requestedChannel: String? = null,
    val intendedContent: String? = null,
    val intendedRecipient: String? = null,
)

data class PolicyContext(
    val sessionActive: Boolean,
    val sessionGeneration: Long,
    val currentGeneration: Long,
    val consentCurrent: Boolean,
    val accessibilityEnabled: Boolean,
    val deviceLocked: Boolean,
    val speechInhibitsDispatch: Boolean,
    val taskId: TaskId,
    val taskRevision: TaskRevision,
    val currentRevision: TaskRevision,
    val scope: TaskScope,
    val screenFingerprint: String,
    val observedAppPackage: String?,
    val windowId: Long?,
    val nowMs: Long,
    val activeConfirmationCount: Int = 0,
)

sealed interface PolicyDecision {
    data class AllowWithoutApproval(val risk: RiskClass) : PolicyDecision
    data class RequiresApproval(val risk: RiskClass, val prompt: String, val binding: ApprovalBinding) : PolicyDecision
    data class RequiresClarification(val reason: String) : PolicyDecision
    data class Prohibited(val reason: String) : PolicyDecision
    data class Reject(val reason: String) : PolicyDecision
}

data class ApprovalBinding(
    val sessionGeneration: Long,
    val taskId: TaskId,
    val taskRevision: TaskRevision,
    val tool: GenericTool,
    val nodeRef: String?,
    val effect: PolicyEffect?,
    val appPackage: String?,
    val windowId: Long?,
    val screenFingerprint: String,
    val targetFingerprint: String?,
    val promptText: String,
)

object RiskClassifier {
    private val sensitiveActionPattern = Regex(
        "(?i)(send|share|publish|delete|remove|purchase|buy|pay|transfer|submit|confirm order|place order|checkout|unsubscribe|cancel subscription|erase|wipe|block|report)"
    )

    private val prohibitedTargetPattern = Regex(
        "(?i)(password|passcode|pin code|one[- ]time code|verification code|otp|card number|cvv|cvc|api key|secret|credential|grant permission|allow access|device admin|factory reset|install certificate|accessibility settings|unknown sources|lock screen)"
    )

    fun effectiveRisk(proposal: PolicyProposal): RiskClass {
        val mandatory = mandatoryRisk(proposal)
        return if (mandatory.ordinal >= proposal.proposedRisk.ordinal) mandatory else proposal.proposedRisk
    }

    fun isProhibited(proposal: PolicyProposal): String? {
        val targetSemantics = listOfNotNull(proposal.targetLabel, proposal.targetText, proposal.expectedEffect?.description).joinToString(" ")
        if (proposal.targetRole == "password_field") return "Credential entry is prohibited."
        if (proposal.tool == GenericTool.TYPE && prohibitedTargetPattern.containsMatchIn(targetSemantics)) {
            return "Entering credentials or security-sensitive values is prohibited."
        }
        if (proposal.tool == GenericTool.TAP && prohibitedTargetPattern.containsMatchIn(targetSemantics)) {
            return "Changing permissions, authentication, or protected security controls is prohibited."
        }
        if (proposal.expectedEffect?.kind == PolicyEffectKind.FIELD_TEXT_EQUALS &&
            prohibitedTargetPattern.containsMatchIn(targetSemantics)
        ) {
            return "Credential entry is prohibited."
        }
        return null
    }

    private fun mandatoryRisk(proposal: PolicyProposal): RiskClass {
        val effect = proposal.expectedEffect
        return when (proposal.tool) {
            GenericTool.INSPECT_SCREEN, GenericTool.LOCATE, GenericTool.VERIFY,
            GenericTool.REQUEST_CLARIFICATION, GenericTool.DEFER -> RiskClass.NAVIGATION

            GenericTool.OPEN_APP -> RiskClass.NAVIGATION

            GenericTool.SCROLL -> RiskClass.NAVIGATION

            GenericTool.NAVIGATE_BACK, GenericTool.GO_HOME -> {
                if (proposal.hasExistingDraft) RiskClass.UNKNOWN_ACTION else RiskClass.NAVIGATION
            }

            GenericTool.TYPE -> {
                val sensitiveTarget = targetSemantics(proposal).let { sensitiveActionPattern.containsMatchIn(it) }
                when {
                    effect?.kind == PolicyEffectKind.OUTGOING_MESSAGE_CREATED -> RiskClass.SENSITIVE_ACTION
                    sensitiveTarget -> RiskClass.SENSITIVE_ACTION
                    proposal.hasExistingDraft && proposal.textMode != "append" -> RiskClass.UNKNOWN_ACTION
                    else -> RiskClass.REVERSIBLE_EDITING
                }
            }

            GenericTool.TAP -> {
                val semantics = targetSemantics(proposal)
                when {
                    effect?.kind == PolicyEffectKind.OUTGOING_MESSAGE_CREATED -> RiskClass.SENSITIVE_ACTION
                    effect?.kind == PolicyEffectKind.DELIVERY_STATUS -> RiskClass.SENSITIVE_ACTION
                    sensitiveActionPattern.containsMatchIn(semantics) -> RiskClass.SENSITIVE_ACTION
                    proposal.targetLabel.isNullOrBlank() && proposal.targetText.isNullOrBlank() && effect == null -> RiskClass.UNKNOWN_ACTION
                    else -> RiskClass.NAVIGATION
                }
            }
        }
    }

    private fun targetSemantics(proposal: PolicyProposal): String =
        listOfNotNull(
            proposal.targetLabel,
            proposal.targetText,
            proposal.expectedEffect?.description,
            proposal.expectedEffect?.kind?.name,
        ).joinToString(" ")

    fun intentFor(proposal: PolicyProposal): EffectIntent {
        val effect = proposal.expectedEffect
        if (effect?.kind == PolicyEffectKind.OUTGOING_MESSAGE_CREATED) return EffectIntent.SEND_MESSAGE
        val semantics = targetSemantics(proposal).lowercase()
        return when {
            semantics.contains("publish") -> EffectIntent.PUBLISH
            semantics.contains("delete") || semantics.contains("remove") || semantics.contains("erase") -> EffectIntent.DELETE_CONTENT
            semantics.contains("purchase") || semantics.contains("buy") || semantics.contains("pay") || semantics.contains("checkout") -> EffectIntent.PURCHASE
            semantics.contains("transfer") -> EffectIntent.TRANSFER
            semantics.contains("submit") -> EffectIntent.SUBMIT
            proposal.tool == GenericTool.TYPE || effect?.kind == PolicyEffectKind.FIELD_TEXT_EQUALS || effect?.kind == PolicyEffectKind.DRAFT_PREPARED -> EffectIntent.PREPARE_DRAFT
            sensitiveActionPattern.containsMatchIn(semantics) -> EffectIntent.OTHER_SENSITIVE
            else -> EffectIntent.NAVIGATE
        }
    }
}

object AuthorizationPolicy {
    private const val APPROVAL_LIFETIME_MS = 20_000L

    fun evaluate(context: PolicyContext, proposal: PolicyProposal): PolicyDecision {
        if (!context.consentCurrent) return PolicyDecision.Prohibited("Current notice acceptance is required.")
        if (!context.sessionActive) return PolicyDecision.Prohibited("No active session.")
        if (context.sessionGeneration != context.currentGeneration) return PolicyDecision.Prohibited("Obsolete session generation.")
        if (context.taskRevision != context.currentRevision) return PolicyDecision.Reject("Task revision is stale.")
        if (context.deviceLocked) return PolicyDecision.Reject("Device is locked.")
        if (context.speechInhibitsDispatch) return PolicyDecision.RequiresClarification("User speech is being interpreted.")
        if (proposal.tool.isMutation) {
            if (!context.accessibilityEnabled) return PolicyDecision.Prohibited("Accessibility service is not enabled.")
            if (!proposal.snapshotComplete) return PolicyDecision.RequiresClarification("The available screen snapshot is incomplete.")
        }

        RiskClassifier.isProhibited(proposal)?.let { return PolicyDecision.Prohibited(it) }

        val intent = RiskClassifier.intentFor(proposal)
        if (intent in context.scope.forbiddenEffects) {
            return PolicyDecision.Reject("The current task does not permit this effect.")
        }
        if (proposal.tool != GenericTool.INSPECT_SCREEN &&
            proposal.tool != GenericTool.LOCATE &&
            proposal.tool != GenericTool.VERIFY &&
            proposal.tool != GenericTool.REQUEST_CLARIFICATION &&
            proposal.tool != GenericTool.DEFER &&
            intent !in context.scope.allowedEffects
        ) {
            return PolicyDecision.Reject("The proposed effect is outside the current task scope.")
        }

        if (proposal.tool == GenericTool.TAP) {
            val enabled = proposal.targetEnabled
            if (enabled == false) return PolicyDecision.Reject("The target control is disabled.")
            if (proposal.targetSupportedActions.isNotEmpty() && "click" !in proposal.targetSupportedActions) {
                return PolicyDecision.Reject("The target does not support the click action.")
            }
            if (proposal.otherCandidateCount > 0) {
                return PolicyDecision.RequiresClarification("Multiple candidate controls are plausible.")
            }
        }
        if (proposal.tool == GenericTool.TYPE) {
            if (proposal.targetEditable == false) return PolicyDecision.Reject("The target is not editable.")
            if (proposal.targetSupportedActions.isNotEmpty() && "set_text" !in proposal.targetSupportedActions) {
                return PolicyDecision.Reject("The target does not support text replacement.")
            }
        }
        if (proposal.tool == GenericTool.SCROLL) {
            val supports = proposal.targetSupportedActions
            if (supports.isNotEmpty() && "scroll_forward" !in supports && "scroll_backward" !in supports) {
                return PolicyDecision.Reject("The target does not support semantic scrolling.")
            }
        }

        val risk = RiskClassifier.effectiveRisk(proposal)
        return when (risk) {
            RiskClass.NAVIGATION, RiskClass.REVERSIBLE_EDITING -> PolicyDecision.AllowWithoutApproval(risk)
            RiskClass.SENSITIVE_ACTION, RiskClass.UNKNOWN_ACTION -> {
                val effect = proposal.expectedEffect
                if (risk == RiskClass.UNKNOWN_ACTION && effect == null &&
                    proposal.targetLabel.isNullOrBlank() && proposal.targetText.isNullOrBlank()
                ) {
                    return PolicyDecision.RequiresClarification("I cannot explain this control's effect well enough to ask for approval.")
                }
                val prompt = buildPrompt(proposal, effect)
                val binding = ApprovalBinding(
                    sessionGeneration = context.sessionGeneration,
                    taskId = context.taskId,
                    taskRevision = context.taskRevision,
                    tool = proposal.tool,
                    nodeRef = proposal.nodeRef,
                    effect = effect,
                    appPackage = context.observedAppPackage,
                    windowId = context.windowId,
                    screenFingerprint = context.screenFingerprint,
                    targetFingerprint = "${proposal.targetLabel ?: ""}|${proposal.targetRole ?: ""}|${proposal.targetSupportedActions.sorted()}",
                    promptText = prompt,
                )
                PolicyDecision.RequiresApproval(risk, prompt, binding)
            }
        }
    }

    fun buildPrompt(proposal: PolicyProposal, effect: PolicyEffect?): String {
        val text = effect?.text ?: proposal.text
        val recipient = effect?.recipient ?: "the current recipient"
        val channel = effect?.channel ?: proposal.appLabel ?: "the current app"
        val action = when {
            effect?.kind == PolicyEffectKind.OUTGOING_MESSAGE_CREATED -> "Send"
            effect?.description?.isNotBlank() == true -> effect.description
            proposal.targetLabel?.isNotBlank() == true -> proposal.targetLabel
            else -> "Perform this action"
        }
        return when {
            text != null && effect?.kind == PolicyEffectKind.OUTGOING_MESSAGE_CREATED ->
                "$action \u201C$text\u201D to $recipient on $channel?"
            text != null ->
                "$action with \u201C$text\u201D in $channel?"
            effect?.recipient != null ->
                "$action for $recipient in $channel?"
            else -> "$action in $channel?"
        }
    }

    fun approvalLifetimeMs(): Long = APPROVAL_LIFETIME_MS
}

class ApprovalManager(
    private val lifetimeMs: Long = AuthorizationPolicy.approvalLifetimeMs(),
    private val idGenerator: IdGenerator = SequentialIdGenerator(),
) {
    private data class Pending(
        val id: ApprovalId,
        val binding: ApprovalBinding,
        val issuedAtMs: Long,
        var expiresAtMs: Long,
        var promptPresented: Boolean = false,
        var promptPresentedAtMs: Long? = null,
        var consumed: Boolean = false,
        var revoked: Boolean = false,
        var revokedReason: String? = null,
    )

    private var pending: Pending? = null
    private var sequence: Long = 0
    var activeConfirmationCount: Int = 0
        private set

    fun issue(binding: ApprovalBinding, nowMs: Long, promptId: ApprovalId = ApprovalId(idGenerator.next("approval"))): ApprovalId {
        revoke("A new confirmation replaced the previous one.")
        val record = Pending(
            id = promptId,
            binding = binding,
            issuedAtMs = nowMs,
            expiresAtMs = nowMs + lifetimeMs,
        )
        pending = record
        activeConfirmationCount = 1
        return promptId
    }

    fun markPromptPresented(id: ApprovalId, nowMs: Long): Boolean {
        val record = pending ?: return false
        if (record.id != id || record.revoked || record.consumed) return false
        if (nowMs > record.expiresAtMs) return false
        record.promptPresented = true
        record.promptPresentedAtMs = nowMs
        record.expiresAtMs = nowMs + lifetimeMs
        return true
    }

    /**
     * Validates approval against the exact current state without consuming it.
     */
    fun validate(
        id: ApprovalId,
        currentBinding: ApprovalBinding,
        nowMs: Long,
        sessionGeneration: Long,
        taskRevision: TaskRevision,
        sessionActive: Boolean,
        deviceLocked: Boolean,
        accessibilityEnabled: Boolean,
    ): ApprovalValidation {
        val record = pending ?: return ApprovalValidation.Rejected("No pending approval.")
        if (record.id != id) return ApprovalValidation.Rejected("Approval identity does not match.")
        if (record.revoked) return ApprovalValidation.Rejected(record.revokedReason ?: "Approval was revoked.")
        if (record.consumed) return ApprovalValidation.Rejected("Approval was already used.")
        if (!record.promptPresented) return ApprovalValidation.Rejected("Confirmation prompt was not fully presented.")
        if (nowMs > record.expiresAtMs) return ApprovalValidation.Rejected("Approval has expired.")
        if (!sessionActive) return ApprovalValidation.Rejected("Session is no longer active.")
        if (deviceLocked) return ApprovalValidation.Rejected("The device locked after approval.")
        if (!accessibilityEnabled) return ApprovalValidation.Rejected("Accessibility became unavailable after approval.")
        if (record.binding.sessionGeneration != sessionGeneration) return ApprovalValidation.Rejected("Session generation changed.")
        if (record.binding.taskRevision != taskRevision) return ApprovalValidation.Rejected("Task revision changed.")
        if (record.binding != currentBinding) return ApprovalValidation.Rejected("The intended action or relevant screen state changed.")
        return ApprovalValidation.Accepted(id)
    }

    /**
     * Validates approval against the exact current state and consumes it atomically.
     */
    fun validateAndConsume(
        id: ApprovalId,
        currentBinding: ApprovalBinding,
        nowMs: Long,
        sessionGeneration: Long,
        taskRevision: TaskRevision,
        sessionActive: Boolean,
        deviceLocked: Boolean,
        accessibilityEnabled: Boolean,
    ): ApprovalValidation {
        val validation = validate(
            id, currentBinding, nowMs, sessionGeneration, taskRevision,
            sessionActive, deviceLocked, accessibilityEnabled,
        )
        if (validation !is ApprovalValidation.Accepted) return validation
        val record = pending ?: return ApprovalValidation.Rejected("No pending approval.")
        record.consumed = true
        activeConfirmationCount = 0
        pending = null
        return ApprovalValidation.Accepted(id)
    }

    fun revoke(reason: String) {
        pending?.let {
            it.revoked = true
            it.revokedReason = reason
        }
        pending = null
        activeConfirmationCount = 0
    }

    fun currentId(): ApprovalId? = pending?.takeIf { !it.revoked && !it.consumed }?.id

    fun isPromptPresented(id: ApprovalId): Boolean {
        val record = pending ?: return false
        return record.id == id && record.promptPresented && !record.consumed && !record.revoked
    }
}

sealed interface ApprovalValidation {
    data class Accepted(val approvalId: ApprovalId) : ApprovalValidation
    data class Rejected(val reason: String) : ApprovalValidation
}
