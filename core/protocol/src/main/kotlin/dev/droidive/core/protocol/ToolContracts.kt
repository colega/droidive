package dev.droidive.core.protocol

import dev.droidive.core.domain.TaskId
import dev.droidive.core.domain.TaskRevision
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import kotlinx.serialization.json.Json

enum class SemanticTool(val wire: String) {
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

    companion object {
        fun fromWire(value: String): SemanticTool? = entries.firstOrNull { it.wire == value }
    }
}

enum class ProposedRisk(val wire: String) {
    NAVIGATION("navigation"),
    REVERSIBLE_EDITING("reversible_editing"),
    SENSITIVE_ACTION("sensitive_action"),
    UNKNOWN_ACTION("unknown_action");

    companion object {
        fun fromWire(value: String): ProposedRisk? = entries.firstOrNull { it.wire == value }
    }
}

enum class EffectKind(val wire: String) {
    FIELD_TEXT_EQUALS("field_text_equals"),
    SCREEN_CHANGED("screen_changed"),
    TARGET_TAPPED("target_tapped"),
    OUTGOING_MESSAGE_CREATED("outgoing_message_created"),
    APP_OPENED("app_opened"),
    SCROLLED("scrolled"),
    DRAFT_PREPARED("draft_prepared"),
    DELIVERY_STATUS("delivery_status"),
    NONE("none"),
    OTHER("other");

    companion object {
        fun fromWire(value: String): EffectKind? = entries.firstOrNull { it.wire == value }
    }
}

data class ExpectedEffect(
    val kind: EffectKind,
    val recipient: String? = null,
    val channel: String? = null,
    val text: String? = null,
    val description: String? = null,
    val value: String? = null,
)

data class ActionArguments(
    val nodeRef: String? = null,
    val text: String? = null,
    val mode: String? = null,
    val direction: String? = null,
    val appLabel: String? = null,
    val query: String? = null,
    val reason: String? = null,
    val question: String? = null,
    val actionId: String? = null,
) {
    fun toJson(): JsonObject = buildJsonObject {
        nodeRef?.let { put("nodeRef", it) }
        text?.let { put("text", it) }
        mode?.let { put("mode", it) }
        direction?.let { put("direction", it) }
        appLabel?.let { put("appLabel", it) }
        query?.let { put("query", it) }
        reason?.let { put("reason", it) }
        question?.let { put("question", it) }
        actionId?.let { put("actionId", it) }
    }

    companion object {
        fun fromJson(obj: JsonObject): ActionArguments = ActionArguments(
            nodeRef = obj["nodeRef"]?.jsonPrimitive?.contentOrNull(),
            text = obj["text"]?.jsonPrimitive?.contentOrNull(),
            mode = obj["mode"]?.jsonPrimitive?.contentOrNull(),
            direction = obj["direction"]?.jsonPrimitive?.contentOrNull(),
            appLabel = obj["appLabel"]?.jsonPrimitive?.contentOrNull(),
            query = obj["query"]?.jsonPrimitive?.contentOrNull(),
            reason = obj["reason"]?.jsonPrimitive?.contentOrNull(),
            question = obj["question"]?.jsonPrimitive?.contentOrNull(),
            actionId = obj["actionId"]?.jsonPrimitive?.contentOrNull(),
        )
    }
}

private fun JsonElement.jsonPrimitiveOrNull(): JsonPrimitive? = this as? JsonPrimitive

private fun JsonPrimitive.contentOrNull(): String? = if (this is JsonNull) null else this.content

data class ExecutionProposal(
    val schemaVersion: Int,
    val taskId: TaskId,
    val revision: TaskRevision,
    val proposedActionId: String?,
    val snapshotId: String?,
    val tool: SemanticTool,
    val arguments: ActionArguments,
    val proposedRisk: ProposedRisk,
    val expectedEffect: ExpectedEffect?,
    val evidenceRefs: List<String>,
    val narration: String? = null,
)

sealed interface ProposalParseResult {
    data class Valid(val proposal: ExecutionProposal) : ProposalParseResult
    data class Rejected(val reason: String) : ProposalParseResult
}

/**
 * Strict wire-schema parser for execution proposals. Unknown properties are rejected, including
 * attempts to supply client-owned authorization such as an "approved" field.
 */
object ExecutionProposalParser {
    const val MAX_PROPOSAL_BYTES = 16 * 1024
    private const val MAX_TEXT_LENGTH = 4_096
    private const val MAX_SHORT_LENGTH = 500
    private const val MAX_EVIDENCE_REFS = 64
    private val nodeRefPattern = Regex("^n[0-9]+$")
    private val snapshotPattern = Regex("^snapshot-[A-Za-z0-9_-]{1,80}$")
    private val qualifiedNodeRefPattern = Regex("^snapshot-[A-Za-z0-9_-]{1,80}:n[0-9]+$")

    private val topLevelKeys = setOf(
        "schemaVersion", "taskId", "revision", "actionId", "snapshotId", "tool",
        "arguments", "proposedRisk", "expectedEffect", "evidenceRefs", "narration",
    )

    private val effectKeys = setOf("kind", "recipient", "channel", "text", "description", "value")

    private val toolArgumentKeys = mapOf(
        SemanticTool.INSPECT_SCREEN to setOf("reason"),
        SemanticTool.LOCATE to setOf("query"),
        SemanticTool.OPEN_APP to setOf("appLabel"),
        SemanticTool.TAP to setOf("nodeRef"),
        SemanticTool.TYPE to setOf("nodeRef", "text", "mode"),
        SemanticTool.SCROLL to setOf("nodeRef", "direction"),
        SemanticTool.NAVIGATE_BACK to emptySet(),
        SemanticTool.GO_HOME to emptySet(),
        SemanticTool.VERIFY to setOf("actionId"),
        SemanticTool.REQUEST_CLARIFICATION to setOf("question"),
        SemanticTool.DEFER to setOf("reason"),
    )

    fun parse(raw: String): ProposalParseResult {
        if (raw.toByteArray(Charsets.UTF_8).size > MAX_PROPOSAL_BYTES) {
            return ProposalParseResult.Rejected("Proposal exceeds the maximum allowed size.")
        }
        val element = try {
            Json.parseToJsonElement(raw)
        } catch (_: Exception) {
            return ProposalParseResult.Rejected("Proposal is not valid JSON.")
        }
        val obj = element as? JsonObject ?: return ProposalParseResult.Rejected("Proposal must be a single JSON object.")
        return parseObject(obj)
    }

    fun parseObject(obj: JsonObject): ProposalParseResult {
        val unknownTop = obj.keys - topLevelKeys
        if (unknownTop.isNotEmpty()) {
            return ProposalParseResult.Rejected("Unsupported proposal properties: ${unknownTop.sorted().joinToString(", ")}.")
        }
        val version = obj["schemaVersion"]?.jsonPrimitiveOrNull()?.contentOrNull()?.toIntOrNull()
            ?: return ProposalParseResult.Rejected("Missing or invalid schemaVersion.")
        if (version != 1) return ProposalParseResult.Rejected("Unsupported proposal schemaVersion.")
        val taskId = obj["taskId"]?.jsonPrimitiveOrNull()?.contentOrNull()?.takeIf { it.isNotBlank() }
            ?: return ProposalParseResult.Rejected("Missing taskId.")
        val revisionValue = obj["revision"]?.jsonPrimitiveOrNull()?.contentOrNull()?.toLongOrNull()
            ?: return ProposalParseResult.Rejected("Missing or invalid revision.")
        if (revisionValue < 0) return ProposalParseResult.Rejected("Revision must not be negative.")
        val toolName = obj["tool"]?.jsonPrimitiveOrNull()?.contentOrNull()
            ?: return ProposalParseResult.Rejected("Missing tool.")
        val tool = SemanticTool.fromWire(toolName)
            ?: return ProposalParseResult.Rejected("Unsupported tool: $toolName.")
        val argsElement = obj["arguments"] ?: JsonObject(emptyMap())
        val argsObj = argsElement as? JsonObject ?: return ProposalParseResult.Rejected("Arguments must be an object.")
        val argKeys = toolArgumentKeys.getValue(tool)
        val unknownArgs = argsObj.keys - argKeys
        if (unknownArgs.isNotEmpty()) {
            val allowed = argKeys.sorted().joinToString(", ").ifEmpty { "(none)" }
            return ProposalParseResult.Rejected(
                "Unsupported arguments for $toolName: ${unknownArgs.sorted().joinToString(", ")}. Allowed arguments: $allowed. " +
                    "Use the snapshot field 'ref' as argument 'nodeRef' for node-targeting tools."
            )
        }
        val argumentError = validateArguments(tool, argsObj)
        if (argumentError != null) return ProposalParseResult.Rejected(argumentError)
        val args = ActionArguments.fromJson(argsObj)
        val nodeRef = args.nodeRef
        if (nodeRef != null && !nodeRefPattern.matches(nodeRef)) {
            return ProposalParseResult.Rejected("Invalid node reference.")
        }

        val proposedRisk = obj["proposedRisk"]?.let { riskElement ->
            val riskName = riskElement.jsonPrimitiveOrNull()?.contentOrNull()
                ?: return ProposalParseResult.Rejected("Invalid proposedRisk.")
            ProposedRisk.fromWire(riskName) ?: return ProposalParseResult.Rejected("Unsupported proposedRisk.")
        } ?: ProposedRisk.UNKNOWN_ACTION

        val snapshotId = obj["snapshotId"]?.let { element ->
            if (element is JsonNull) null else {
                val value = element.jsonPrimitiveOrNull()?.contentOrNull()
                    ?: return ProposalParseResult.Rejected("Invalid snapshotId.")
                if (!snapshotPattern.matches(value)) return ProposalParseResult.Rejected("Invalid snapshotId format.")
                value
            }
        }

        val requiresSnapshot = tool in setOf(
            SemanticTool.LOCATE, SemanticTool.TAP, SemanticTool.TYPE, SemanticTool.SCROLL, SemanticTool.VERIFY,
        )
        if (requiresSnapshot && snapshotId == null) {
            return ProposalParseResult.Rejected("Tool $toolName requires a snapshot reference.")
        }

        val effect = obj["expectedEffect"]?.let { effectElement ->
            if (effectElement is JsonNull) null else {
                val effectObj = effectElement as? JsonObject ?: return ProposalParseResult.Rejected("expectedEffect must be an object.")
                val unknownEffect = effectObj.keys - effectKeys
                if (unknownEffect.isNotEmpty()) {
                    return ProposalParseResult.Rejected("Unsupported expectedEffect properties.")
                }
                val kindName = effectObj["kind"]?.jsonPrimitiveOrNull()?.contentOrNull()
                    ?: return ProposalParseResult.Rejected("expectedEffect.kind is required.")
                val kind = EffectKind.fromWire(kindName) ?: return ProposalParseResult.Rejected("Unsupported expectedEffect.kind.")
                val recipient = safeString(effectObj, "recipient", 200)
                val channel = safeString(effectObj, "channel", 100)
                val text = safeString(effectObj, "text", MAX_TEXT_LENGTH)
                val description = safeString(effectObj, "description", MAX_SHORT_LENGTH)
                val value = safeString(effectObj, "value", MAX_SHORT_LENGTH)
                ExpectedEffect(kind, recipient, channel, text, description, value)
            }
        }

        val evidenceRefs = obj["evidenceRefs"]?.let { refsElement ->
            val array = refsElement as? JsonArray ?: return ProposalParseResult.Rejected("evidenceRefs must be an array.")
            if (array.size > MAX_EVIDENCE_REFS) return ProposalParseResult.Rejected("Too many evidence references.")
            val refs = array.map { element ->
                val value = element.jsonPrimitiveOrNull()?.contentOrNull()
                    ?: return ProposalParseResult.Rejected("Invalid evidence reference: non-string value.")
                val valid = nodeRefPattern.matches(value) ||
                    snapshotPattern.matches(value) ||
                    qualifiedNodeRefPattern.matches(value)
                if (!valid) {
                    return ProposalParseResult.Rejected(
                        "Invalid evidence reference '${value.replace('\n', ' ').take(80)}'."
                    )
                }
                value
            }
            refs
        } ?: emptyList()

        val actionId = obj["actionId"]?.jsonPrimitiveOrNull()?.contentOrNull()?.takeIf { it.length <= 120 }
        val narration = safeString(obj, "narration", 300)?.trim()?.takeIf { it.isNotBlank() }

        return ProposalParseResult.Valid(
            ExecutionProposal(
                schemaVersion = version,
                taskId = TaskId(taskId),
                revision = TaskRevision(revisionValue),
                proposedActionId = actionId,
                snapshotId = snapshotId,
                tool = tool,
                arguments = args,
                proposedRisk = proposedRisk,
                expectedEffect = effect,
                evidenceRefs = evidenceRefs,
                narration = narration,
            )
        )
    }

    private fun validateArguments(tool: SemanticTool, args: JsonObject): String? {
        fun str(key: String): String? {
            val element = args[key] ?: return null
            if (element is JsonNull) return null
            val primitive = element as? JsonPrimitive ?: return ""
            return primitive.content
        }
        fun requireNonBlank(key: String, max: Int): String? {
            val value = str(key) ?: return "Missing required argument $key."
            if (!args.containsKey(key)) return "Missing required argument $key."
            if (value.isBlank()) return "Argument $key must not be blank."
            if (value.length > max) return "Argument $key is too long."
            return null
        }
        return when (tool) {
            SemanticTool.TAP -> requireNonBlank("nodeRef", 20)
            SemanticTool.TYPE -> requireNonBlank("nodeRef", 20)
                ?: requireNonBlank("text", MAX_TEXT_LENGTH)
                ?: str("mode")?.let { if (it !in setOf("replace", "append")) "Unsupported type mode." else null }
            SemanticTool.SCROLL -> requireNonBlank("nodeRef", 20)
                ?: str("direction")?.let {
                    if (it !in setOf("forward", "backward", "up", "down")) "Unsupported scroll direction." else null
                } ?: "Missing required argument direction."
            SemanticTool.OPEN_APP -> requireNonBlank("appLabel", 100)
            SemanticTool.LOCATE -> requireNonBlank("query", 200)
            SemanticTool.INSPECT_SCREEN -> str("reason")?.let { if (it.length > MAX_SHORT_LENGTH) "Argument reason is too long." else null }
            SemanticTool.REQUEST_CLARIFICATION -> requireNonBlank("question", MAX_SHORT_LENGTH)
            SemanticTool.DEFER -> requireNonBlank("reason", MAX_SHORT_LENGTH)
            SemanticTool.VERIFY -> str("actionId")?.let { if (it.length > 120) "Argument actionId is too long." else null }
            SemanticTool.NAVIGATE_BACK, SemanticTool.GO_HOME -> null
        }
    }

    private fun safeString(obj: JsonObject, key: String, max: Int): String? {
        val element = obj[key] ?: return null
        if (element is JsonNull) return null
        val primitive = element as? JsonPrimitive ?: return null
        val value = primitive.content
        if (value.length > max) return null
        return value
    }
}

