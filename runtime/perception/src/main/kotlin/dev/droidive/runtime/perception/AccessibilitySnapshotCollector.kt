package dev.droidive.runtime.perception

import android.os.Build
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import dev.droidive.core.domain.MonotonicClock
import dev.droidive.core.domain.ObservedNode
import dev.droidive.core.domain.ScreenObserver
import dev.droidive.core.domain.SnapshotId
import dev.droidive.core.domain.SnapshotObservation
import dev.droidive.core.domain.SystemMonotonicClock
import dev.droidive.core.protocol.AccessibleSnapshot
import dev.droidive.core.protocol.RawAccessibleNode
import dev.droidive.core.protocol.SnapshotDiagnostics
import dev.droidive.core.protocol.SnapshotLimits
import dev.droidive.core.protocol.SnapshotSanitizer
import dev.droidive.core.protocol.SnapshotWindow
import java.security.MessageDigest
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

data class AccessibilityCaptureMetrics(
    val snapshotId: String,
    val generation: Long,
    val diagnostics: SnapshotDiagnostics,
    val windowPackagePresent: Boolean,
)

/**
 * On-demand accessibility snapshot collector. Traversal occurs only when capture is called, is
 * bounded by node/depth/time limits, and returns only sanitized, compacted evidence.
 */
class AccessibilitySnapshotCollector(
    private val serviceProvider: () -> DroidiveAccessibilityService? = { DroidiveAccessibilityService.current() },
    private val deviceLocked: () -> Boolean = { false },
    private val screenInteractive: () -> Boolean = { true },
    private val monotonicClock: MonotonicClock = SystemMonotonicClock(),
    private val limits: SnapshotLimits = SnapshotLimits(),
) : ScreenObserver {
    private val snapshotCounter = AtomicLong(0)
    private val metricsState = MutableStateFlow<AccessibilityCaptureMetrics?>(null)
    val metrics: StateFlow<AccessibilityCaptureMetrics?> = metricsState

    override suspend fun capture(reason: String): SnapshotObservation {
        val service = serviceProvider()
            ?: return SnapshotObservation.Unavailable("The accessibility service is not enabled.")
        if (deviceLocked()) {
            return SnapshotObservation.Unavailable("The device is locked. Screen control is suspended.")
        }
        if (!screenInteractive()) {
            return SnapshotObservation.Unavailable("The screen is not interactive.")
        }
        val windows = try {
            service.windows
        } catch (_: Exception) {
            return SnapshotObservation.Unavailable("The active window could not be inspected.")
        }
        val appWindows = windows.filter { window ->
            window.type == AccessibilityWindowInfo.TYPE_APPLICATION && window.root != null
        }
        val window = appWindows.firstOrNull { it.isActive && it.isFocused }
            ?: appWindows.firstOrNull { it.isActive }
            ?: appWindows.firstOrNull { it.isFocused }
            ?: appWindows.singleOrNull()
            ?: return SnapshotObservation.Unavailable(
                if (appWindows.isEmpty()) "No accessible application window is currently active."
                else "The active application window is ambiguous."
            )
        val root: AccessibilityNodeInfo = window.root
            ?: return SnapshotObservation.Unavailable("The active window did not expose an accessible root.")
        val packageName = root.packageName?.toString().orEmpty()
        val rootPaneTitle = root.paneTitle?.toString()

        val startedAt = monotonicClock.elapsedMs()
        val visited = intArrayOf(0)
        var truncated = false
        var rawRoot: RawAccessibleNode? = null
        try {
            rawRoot = captureNode(root, 0, visited, startedAt, truncatedFlag = { truncated = true })
        } catch (_: Exception) {
            return SnapshotObservation.Unavailable("The active interface could not be read safely.")
        } finally {
            @Suppress("DEPRECATION")
            root.recycle()
        }
        val raw = rawRoot ?: return SnapshotObservation.Unavailable("The active interface did not expose readable content.")
        val windowTitle = window.title?.toString() ?: rootPaneTitle
        val screenHint = firstHeading(raw)
        val windowInfo = SnapshotWindow(
            id = window.id.toLong(),
            packageName = packageName,
            title = windowTitle,
            screenHint = screenHint,
            focused = window.isFocused,
            active = window.isActive,
        )
        val snapshotId = "snapshot-${snapshotCounter.incrementAndGet()}"
        val outcome = SnapshotSanitizer.sanitize(
            snapshotId = snapshotId,
            window = windowInfo,
            generation = service.currentGeneration(),
            roots = listOf(raw),
            limits = limits,
            elapsedMs = { monotonicClock.elapsedMs() },
        )
        val snapshot = outcome.snapshot
        metricsState.value = AccessibilityCaptureMetrics(
            snapshotId = snapshotId,
            generation = snapshot.generation,
            diagnostics = outcome.diagnostics,
            windowPackagePresent = packageName.isNotBlank(),
        )
        val observedNodes = snapshot.nodes.map { node ->
            ObservedNode(
                ref = node.ref,
                role = node.role,
                label = node.label,
                text = node.text,
                editable = node.editable,
                enabled = node.enabled,
                actions = node.actions,
                parentRef = node.parent,
                bounds = node.bounds,
            )
        }
        return SnapshotObservation.Available(
            snapshotId = SnapshotId(snapshotId),
            generation = snapshot.generation,
            appPackage = packageName,
            windowId = window.id.toLong(),
            screenFingerprint = semanticFingerprint(packageName, snapshot),
            complete = snapshot.complete,
            nodes = observedNodes,
        )
    }

    private fun captureNode(
        node: AccessibilityNodeInfo,
        depth: Int,
        visited: IntArray,
        startedAt: Long,
        truncatedFlag: () -> Unit,
    ): RawAccessibleNode? {
        if (visited[0] >= limits.maxVisitedNodes) {
            truncatedFlag()
            return null
        }
        if (depth > limits.maxDepth) {
            truncatedFlag()
            return null
        }
        if (monotonicClock.elapsedMs() - startedAt > limits.maxAcquisitionMs) {
            truncatedFlag()
            return null
        }
        visited[0] += 1
        val key = "raw-${visited[0]}"
        val className = node.className?.toString()
        val text = node.text?.toString()
        val contentDescription = node.contentDescription?.toString()
        val hintText = node.hintText?.toString()
        val viewId = node.viewIdResourceName
        val editable = node.isEditable
        val enabled = node.isEnabled
        val selected = node.isSelected
        val checked = if (node.isCheckable) node.isChecked else null
        val focused = node.isFocused
        val clickable = node.isClickable
        val longClickable = node.isLongClickable
        val scrollable = node.isScrollable
        val visible = node.isVisibleToUser
        val password = node.isPassword
        val sensitiveData = false
        val heading = node.isHeading
        val rect = android.graphics.Rect()
        node.getBoundsInScreen(rect)
        val boundsList = listOf(rect.left, rect.top, rect.right, rect.bottom)
        val actions = mapActions(node)
        val children = mutableListOf<RawAccessibleNode>()
        try {
            for (index in 0 until node.childCount) {
                val child = node.getChild(index) ?: continue
                try {
                    val captured = captureNode(child, depth + 1, visited, startedAt, truncatedFlag)
                    if (captured != null) children.add(captured)
                } finally {
                    @Suppress("DEPRECATION")
                    child.recycle()
                }
            }
        } catch (_: Exception) {
            // A partially readable node keeps only the attributes already obtained.
        }
        return RawAccessibleNode(
            key = key,
            className = className,
            text = text,
            contentDescription = contentDescription,
            hintText = hintText,
            viewId = viewId,
            editable = editable,
            enabled = enabled,
            selected = selected,
            checked = checked,
            focused = focused,
            clickable = clickable,
            longClickable = longClickable,
            scrollable = scrollable,
            visibleToUser = visible,
            isPassword = password,
            isSensitive = sensitiveData,
            actions = actions,
            bounds = boundsList,
            heading = heading,
            children = children,
        )
    }

    private fun mapActions(node: AccessibilityNodeInfo): List<String> {
        val result = mutableListOf<String>()
        val actionList = node.actionList
        for (action in actionList) {
            when (action.id) {
                AccessibilityNodeInfo.ACTION_CLICK -> result.add("click")
                AccessibilityNodeInfo.ACTION_LONG_CLICK -> result.add("long_click")
                AccessibilityNodeInfo.ACTION_SET_TEXT -> result.add("set_text")
                AccessibilityNodeInfo.ACTION_FOCUS -> result.add("focus")
                AccessibilityNodeInfo.ACTION_SCROLL_FORWARD -> result.add("scroll_forward")
                AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD -> result.add("scroll_backward")
                AccessibilityNodeInfo.ACTION_DISMISS -> result.add("dismiss")
            }
        }
        return result.distinct()
    }

    private fun firstHeading(node: RawAccessibleNode): String? {
        if (node.heading) {
            return (node.text ?: node.contentDescription)?.takeIf { it.isNotBlank() }?.take(120)
        }
        for (child in node.children) {
            val found = firstHeading(child)
            if (found != null) return found
        }
        return null
    }

    private fun semanticFingerprint(packageName: String, snapshot: AccessibleSnapshot): String {
        val builder = StringBuilder()
        builder.append(snapshot.window.packageName).append('|')
        builder.append(snapshot.window.title.orEmpty()).append('|')
        snapshot.nodes.forEach { node ->
            val semanticText = node.label.orEmpty()
            val isClockLike = node.role == "text" && node.actions.isEmpty() && CLOCK_PATTERN.matches(semanticText)
            if (!isClockLike) {
                builder.append(node.role).append(':')
                    .append(node.label.orEmpty()).append(':')
                    .append(node.text.orEmpty()).append(':')
                    .append(node.editable).append(':')
                    .append(node.enabled).append(':')
                    .append(node.actions.joinToString(","))
                    .append(';')
            }
        }
        val digest = MessageDigest.getInstance("SHA-256").digest(builder.toString().toByteArray(Charsets.UTF_8))
        return digest.take(16).joinToString("") { "%02x".format(it) }
    }

    companion object {
        private val CLOCK_PATTERN = Regex("^\\d{1,2}:\\d{2}(\\s?[AP]M)?$")
    }
}
