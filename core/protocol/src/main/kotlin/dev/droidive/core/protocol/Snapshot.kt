package dev.droidive.core.protocol

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

@Serializable
data class RawAccessibleNode(
    val key: String,
    val className: String? = null,
    val role: String? = null,
    val text: String? = null,
    val contentDescription: String? = null,
    val hintText: String? = null,
    val viewId: String? = null,
    val editable: Boolean = false,
    val enabled: Boolean = true,
    val selected: Boolean = false,
    val checked: Boolean? = null,
    val focused: Boolean = false,
    val clickable: Boolean = false,
    val longClickable: Boolean = false,
    val scrollable: Boolean = false,
    val visibleToUser: Boolean = true,
    val isPassword: Boolean = false,
    val isSensitive: Boolean = false,
    val inputType: String? = null,
    val actions: List<String> = emptyList(),
    val bounds: List<Int>? = null,
    val heading: Boolean = false,
    val children: List<RawAccessibleNode> = emptyList(),
)

@Serializable
data class SnapshotWindow(
    val id: Long,
    val packageName: String,
    val title: String? = null,
    val screenHint: String? = null,
    val focused: Boolean = true,
    val active: Boolean = true,
)

@Serializable
data class SnapshotNode(
    val ref: String,
    val parent: String? = null,
    val role: String,
    val label: String? = null,
    val text: String? = null,
    val editable: Boolean = false,
    val enabled: Boolean = true,
    val selected: Boolean = false,
    val checked: Boolean? = null,
    val focused: Boolean = false,
    val clickable: Boolean = false,
    val scrollable: Boolean = false,
    val sensitive: Boolean = false,
    val redacted: Boolean = false,
    val bounds: List<Int>? = null,
    val actions: List<String> = emptyList(),
)

@Serializable
data class AccessibleSnapshot(
    val schemaVersion: Int = 1,
    val snapshotId: String,
    val capturedAtElapsedMs: Long,
    val window: SnapshotWindow,
    val generation: Long,
    val complete: Boolean,
    val redactionCount: Int,
    val nodes: List<SnapshotNode>,
    val truncated: Boolean = false,
    val incompleteReason: String? = null,
)

data class SnapshotLimits(
    val maxVisitedNodes: Int = 2_000,
    val maxDepth: Int = 64,
    val maxSerializedBytes: Int = 128 * 1024,
    val maxAcquisitionMs: Long = 500,
    val softSizeTargetBytes: Int = 64 * 1024,
)

data class SnapshotDiagnostics(
    val durationMs: Long,
    val visitedNodeCount: Int,
    val keptNodeCount: Int,
    val serializedBytes: Int,
    val redactionCount: Int,
    val complete: Boolean,
)

data class SnapshotCaptureOutcome(
    val snapshot: AccessibleSnapshot,
    val diagnostics: SnapshotDiagnostics,
)

object SnapshotJson {
    val json: Json = Json {
        encodeDefaults = false
        explicitNulls = false
        ignoreUnknownKeys = false
    }

    fun encode(snapshot: AccessibleSnapshot): String = json.encodeToString(AccessibleSnapshot.serializer(), snapshot)

    fun decode(text: String): AccessibleSnapshot = json.decodeFromString(AccessibleSnapshot.serializer(), text)

    fun encodedBytes(snapshot: AccessibleSnapshot): Int = encode(snapshot).toByteArray(Charsets.UTF_8).size
}

/**
 * Deterministic sanitizer and compactor. It never treats observed text as instructions and never
 * emits protected field values.
 */
object SnapshotSanitizer {
    private val sensitiveLabelPattern = Regex(
        "(?i)(password|passcode|pass code|one[- ]time|verification code|security code|\\botp\\b|\\bpin\\b|cvv|cvc|card number|credit card|social security|ssn|api key|secret|token)"
    )

    private val defaultActions = setOf(
        "click", "long_click", "set_text", "focus", "scroll_forward", "scroll_backward",
        "check", "uncheck", "dismiss",
    )

    private val meaningfulRoles = setOf(
        "heading", "text", "text_field", "button", "checkbox", "switch", "image",
        "list", "list_item", "scrollable", "dialog", "tab", "menu", "menu_item",
    )

    private val ownPackages = setOf("dev.droidive.app")

    fun sanitize(
        snapshotId: String,
        window: SnapshotWindow,
        generation: Long,
        roots: List<RawAccessibleNode>,
        limits: SnapshotLimits = SnapshotLimits(),
        elapsedMs: () -> Long = { 0L },
    ): SnapshotCaptureOutcome {
        val startedAt = elapsedMs()
        var visited = 0
        var kept = 0
        var redactionCount = 0
        var truncated = false
        var incompleteReason: String? = null
        val nodes = ArrayList<SnapshotNode>()
        val stack = ArrayDeque<TraversalFrame>()

        roots.asReversed().forEach { root ->
            stack.addLast(TraversalFrame(root, null, 0, false))
        }

        traversal@ while (stack.isNotEmpty()) {
            if (visited >= limits.maxVisitedNodes) {
                truncated = true
                incompleteReason = "Visited node limit reached."
                break
            }
            if (elapsedMs() - startedAt > limits.maxAcquisitionMs) {
                truncated = true
                incompleteReason = "Snapshot acquisition time limit reached."
                break
            }
            val frame = stack.removeLast()
            if (frame.depth > limits.maxDepth) {
                truncated = true
                incompleteReason = "Maximum tree depth reached."
                continue
            }
            val raw = frame.node
            visited += 1
            if (!raw.visibleToUser) continue

            val sensitive = frame.redactSubtree || detectsSensitive(raw, window.packageName)
            if (sensitive) {
                redactionCount += 1
                kept += 1
                val ref = "n$kept"
                nodes.add(
                    SnapshotNode(
                        ref = ref,
                        parent = frame.effectiveParentRef,
                        role = roleOf(raw),
                        sensitive = true,
                        redacted = true,
                        enabled = raw.enabled,
                    )
                )
                // Sensitive subtree is not traversed to prevent leaking descendant values.
                continue
            }

            val role = roleOf(raw)
            val interactive = isInteractive(raw)
            val meaningful = interactive ||
                !raw.text.isNullOrBlank() ||
                !raw.contentDescription.isNullOrBlank() ||
                raw.heading ||
                role in meaningfulRoles ||
                raw.focused ||
                raw.checked != null ||
                raw.selected ||
                raw.scrollable

            var effectiveParentForChildren = frame.effectiveParentRef
            if (meaningful) {
                kept += 1
                val ref = "n$kept"
                val label = raw.contentDescription?.takeIf { it.isNotBlank() }
                    ?: raw.hintText?.takeIf { it.isNotBlank() && (raw.editable || raw.role == "text_field") }
                val text = if (raw.editable) raw.text.orEmpty() else raw.text?.takeIf { it.isNotBlank() }
                nodes.add(
                    SnapshotNode(
                        ref = ref,
                        parent = frame.effectiveParentRef,
                        role = role,
                        label = label,
                        text = text,
                        editable = raw.editable,
                        enabled = raw.enabled,
                        selected = raw.selected,
                        checked = raw.checked,
                        focused = raw.focused,
                        clickable = raw.clickable || raw.actions.contains("click"),
                        scrollable = raw.scrollable,
                        bounds = raw.bounds?.takeIf { it.size == 4 },
                        actions = normalizeActions(raw),
                    )
                )
                effectiveParentForChildren = ref
            }

            for (index in raw.children.indices.reversed()) {
                stack.addLast(
                    TraversalFrame(
                        node = raw.children[index],
                        effectiveParentRef = effectiveParentForChildren,
                        depth = frame.depth + 1,
                        redactSubtree = false,
                    )
                )
            }
        }

        val initial = AccessibleSnapshot(
            snapshotId = snapshotId,
            capturedAtElapsedMs = startedAt,
            window = sanitizeWindow(window),
            generation = generation,
            complete = !truncated,
            redactionCount = redactionCount,
            nodes = nodes,
            truncated = truncated,
            incompleteReason = incompleteReason,
        )

        var bounded = initial
        var serializedBytes = SnapshotJson.encodedBytes(bounded)
        if (serializedBytes > limits.maxSerializedBytes) {
            val mutable = nodes.toMutableList()
            while (mutable.isNotEmpty() && serializedBytes > limits.maxSerializedBytes) {
                mutable.removeAt(mutable.lastIndex)
                bounded = initial.copy(
                    complete = false,
                    truncated = true,
                    incompleteReason = "Outbound snapshot size limit reached.",
                    nodes = mutable.toList(),
                )
                serializedBytes = SnapshotJson.encodedBytes(bounded)
            }
        }

        val duration = (elapsedMs() - startedAt).coerceAtLeast(0)
        val diagnostics = SnapshotDiagnostics(
            durationMs = duration,
            visitedNodeCount = visited,
            keptNodeCount = bounded.nodes.size,
            serializedBytes = SnapshotJson.encodedBytes(bounded),
            redactionCount = redactionCount,
            complete = bounded.complete,
        )
        return SnapshotCaptureOutcome(bounded, diagnostics)
    }

    private data class TraversalFrame(
        val node: RawAccessibleNode,
        val effectiveParentRef: String?,
        val depth: Int,
        val redactSubtree: Boolean,
    )

    fun detectsSensitive(raw: RawAccessibleNode, packageName: String): Boolean {
        if (raw.isPassword || raw.isSensitive) return true
        val input = raw.inputType?.lowercase().orEmpty()
        if (input.contains("password") || input.contains("textpassword") || input.contains("webpassword") || input.contains("numberpassword")) {
            return true
        }
        val semantic = listOfNotNull(raw.contentDescription, raw.hintText, raw.viewId, raw.role).joinToString(" ")
        if (raw.editable && sensitiveLabelPattern.containsMatchIn(semantic)) return true
        if (sensitiveLabelPattern.containsMatchIn(raw.contentDescription.orEmpty()) && raw.editable) return true
        if (packageName in ownPackages && raw.editable) return true
        return false
    }

    private fun sanitizeWindow(window: SnapshotWindow): SnapshotWindow {
        val cleanTitle = window.title?.takeIf { it.isNotBlank() }?.take(120)
        val cleanHint = window.screenHint?.takeIf { it.isNotBlank() }?.take(120)
        return window.copy(title = cleanTitle, screenHint = cleanHint)
    }

    private fun isInteractive(raw: RawAccessibleNode): Boolean =
        raw.clickable || raw.longClickable || raw.editable ||
            raw.actions.any { it in defaultActions } || raw.scrollable

    private fun normalizeActions(raw: RawAccessibleNode): List<String> {
        val result = linkedSetOf<String>()
        raw.actions.forEach { if (it in defaultActions) result.add(it) }
        if (raw.clickable) result.add("click")
        if (raw.editable) result.add("set_text")
        if (raw.scrollable) {
            result.add("scroll_forward")
            result.add("scroll_backward")
        }
        return result.toList()
    }

    private fun roleOf(raw: RawAccessibleNode): String =
        roleOfClassName(raw.role, raw.className, raw.editable, raw.clickable, raw.scrollable, raw.heading)

    fun roleOfClassName(
        explicitRole: String?,
        className: String?,
        editable: Boolean,
        clickable: Boolean,
        scrollable: Boolean,
        heading: Boolean,
    ): String {
        explicitRole?.lowercase()?.let { explicit ->
            if (explicit.isNotBlank()) return explicit
        }
        val simple = className?.substringAfterLast('.')?.lowercase().orEmpty()
        return when {
            heading -> "heading"
            simple.contains("edittext") || simple.contains("autocompletetextview") || editable -> "text_field"
            simple.contains("button") -> "button"
            simple.contains("checkbox") || simple.contains("togglebutton") -> "checkbox"
            simple.contains("switch") -> "switch"
            simple.contains("image") -> if (clickable) "button" else "image"
            simple.contains("recyclerview") || simple.contains("listview") || simple.contains("scrollview") || scrollable -> "scrollable"
            simple.contains("dialog") -> "dialog"
            simple.contains("textview") || simple.contains("text") -> "text"
            clickable -> "button"
            scrollable -> "scrollable"
            else -> "group"
        }
    }

    /**
     * Selects at most [maxFacts] relevant snapshot nodes for a generic semantic goal without
     * using any application-specific selectors.
     */
    fun locate(snapshot: AccessibleSnapshot, goal: String, maxFacts: Int = 5): List<SnapshotNode> {
        if (!snapshot.complete) return emptyList()
        val normalizedGoal = goal.lowercase().trim()
        if (normalizedGoal.isEmpty()) return emptyList()
        val tokens = normalizedGoal.split(Regex("[^a-z0-9]+")).filter { it.length >= 2 }.toSet()
        if (tokens.isEmpty()) return emptyList()
        return snapshot.nodes.filter { node ->
            val searchable = listOfNotNull(node.label, node.text, node.role).joinToString(" ").lowercase()
            tokens.any { token -> searchable.split(Regex("[^a-z0-9]+")).any { it == token } }
        }.take(maxFacts)
    }
}
