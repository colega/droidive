package dev.droidive.runtime.perception

import android.accessibilityservice.AccessibilityService
import android.os.Bundle
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import dev.droidive.core.domain.DispatchResult
import dev.droidive.core.domain.GenericTool
import dev.droidive.core.domain.ObservedNode
import dev.droidive.core.protocol.SnapshotSanitizer
import dev.droidive.runtime.execution.ActionDispatchRequest
import kotlinx.coroutines.delay

/**
 * Generic accessibility action executor. It resolves targets by semantics from the live tree and
 * performs only supported accessibility actions. A true return value is reported as an attempt,
 * never as verified application success.
 */
class AccessibilityActionExecutor(
    private val serviceProvider: () -> DroidiveAccessibilityService? = { DroidiveAccessibilityService.current() },
    private val deviceLocked: () -> Boolean = { false },
) {
    suspend fun dispatch(request: ActionDispatchRequest): DispatchResult {
        val service = serviceProvider()
            ?: return DispatchResult.NotAttempted("The accessibility service is not enabled.")
        if (deviceLocked()) return DispatchResult.NotAttempted("The device is locked.")
        val tool = when (request.proposal.tool.wire) {
            "tap" -> GenericTool.TAP
            "type" -> GenericTool.TYPE
            "scroll" -> GenericTool.SCROLL
            "navigate_back" -> GenericTool.NAVIGATE_BACK
            "go_home" -> GenericTool.GO_HOME
            "open_app" -> GenericTool.OPEN_APP
            else -> return DispatchResult.Rejected("Unsupported accessibility action.")
        }
        val result = when (tool) {
            GenericTool.TAP -> performTap(service, request)
            GenericTool.TYPE -> performType(service, request)
            GenericTool.SCROLL -> performScroll(service, request)
            GenericTool.NAVIGATE_BACK -> {
                val accepted = service.performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK)
                if (accepted) DispatchResult.Attempted(true) else DispatchResult.Rejected("The Back action was not supported.")
            }
            GenericTool.GO_HOME -> {
                val accepted = service.performGlobalAction(AccessibilityService.GLOBAL_ACTION_HOME)
                if (accepted) DispatchResult.Attempted(true) else DispatchResult.Rejected("The Home action was not supported.")
            }
            GenericTool.OPEN_APP -> launchViaLauncher(service, request.proposal.arguments.appLabel.orEmpty())
            else -> DispatchResult.Rejected("Unsupported accessibility action.")
        }
        service.incrementLocalGeneration()
        return result
    }

    private fun activeApplicationWindow(service: DroidiveAccessibilityService): AccessibilityWindowInfo? {
        return try {
            val windows = service.windows
            val appWindows = windows.filter { it.type == AccessibilityWindowInfo.TYPE_APPLICATION && it.root != null }
            appWindows.firstOrNull { it.isActive && it.isFocused }
                ?: appWindows.firstOrNull { it.isActive }
                ?: appWindows.firstOrNull { it.isFocused }
                ?: appWindows.singleOrNull()
        } catch (_: Exception) {
            null
        }
    }

    private fun performTap(service: DroidiveAccessibilityService, request: ActionDispatchRequest): DispatchResult {
        val target = request.target ?: return DispatchResult.NotAttempted("The target control is missing.")
        val root = currentRoot(service, request.snapshot.windowId)
            ?: return DispatchResult.NotAttempted("The target window is no longer active.")
        try {
            val matches = findSemanticMatches(root, target, limit = 2)
            if (matches.isEmpty()) return DispatchResult.Rejected("The target control is no longer present.")
            if (matches.size > 1) {
                matches.forEach { recycle(it) }
                return DispatchResult.Rejected("The target control is ambiguous.")
            }
            val node = matches.single()
            try {
                if (!node.isEnabled) return DispatchResult.Rejected("The target control is disabled.")
                val clickable = if (node.isClickable) node else nearestClickable(node)
                if (clickable == null) return DispatchResult.Rejected("The target does not support the click action.")
                val accepted = clickable.performAction(AccessibilityNodeInfo.ACTION_CLICK)
                return if (accepted) DispatchResult.Attempted(true) else DispatchResult.Rejected("The control rejected the click action.")
            } finally {
                recycle(node)
            }
        } finally {
            recycle(root)
        }
    }

    private fun performType(service: DroidiveAccessibilityService, request: ActionDispatchRequest): DispatchResult {
        val target = request.target ?: return DispatchResult.NotAttempted("The target field is missing.")
        val text = request.proposal.arguments.text ?: return DispatchResult.Rejected("No text was supplied.")
        val mode = request.proposal.arguments.mode ?: "replace"
        val root = currentRoot(service, request.snapshot.windowId)
            ?: return DispatchResult.NotAttempted("The target window is no longer active.")
        try {
            val matches = findSemanticMatches(root, target, limit = 2)
            if (matches.isEmpty()) return DispatchResult.Rejected("The target field is no longer present.")
            if (matches.size > 1) {
                matches.forEach { recycle(it) }
                return DispatchResult.Rejected("The target field is ambiguous.")
            }
            val node = matches.single()
            try {
                if (!node.isEditable) return DispatchResult.Rejected("The target field is not editable.")
                val finalText = if (mode == "append") {
                    node.text?.toString().orEmpty() + text
                } else {
                    text
                }
                val arguments = Bundle().apply {
                    putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, finalText)
                }
                val accepted = node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, arguments)
                return if (accepted) DispatchResult.Attempted(true) else DispatchResult.Rejected("The field rejected text replacement.")
            } finally {
                recycle(node)
            }
        } finally {
            recycle(root)
        }
    }

    private fun performScroll(service: DroidiveAccessibilityService, request: ActionDispatchRequest): DispatchResult {
        val target = request.target ?: return DispatchResult.NotAttempted("The scrollable target is missing.")
        val direction = request.proposal.arguments.direction
            ?: return DispatchResult.Rejected("No scroll direction was supplied.")
        val action = when (direction) {
            "forward", "down" -> AccessibilityNodeInfo.ACTION_SCROLL_FORWARD
            "backward", "up" -> AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD
            else -> return DispatchResult.Rejected("Unsupported scroll direction.")
        }
        val root = currentRoot(service, request.snapshot.windowId)
            ?: return DispatchResult.NotAttempted("The target window is no longer active.")
        try {
            val matches = findSemanticMatches(root, target, limit = 2)
            if (matches.isEmpty()) return DispatchResult.Rejected("The scrollable area is no longer present.")
            if (matches.size > 1) {
                matches.forEach { recycle(it) }
                return DispatchResult.Rejected("The scrollable area is ambiguous.")
            }
            val node = matches.single()
            try {
                val accepted = node.performAction(action)
                return if (accepted) DispatchResult.Attempted(true) else DispatchResult.Rejected("The control rejected semantic scrolling.")
            } finally {
                recycle(node)
            }
        } finally {
            recycle(root)
        }
    }

    private suspend fun launchViaLauncher(service: DroidiveAccessibilityService, appLabel: String): DispatchResult {
        val label = appLabel.trim()
        if (label.isEmpty()) return DispatchResult.Rejected("No application label was supplied.")
        val homeAccepted = service.performGlobalAction(AccessibilityService.GLOBAL_ACTION_HOME)
        if (!homeAccepted) return DispatchResult.Rejected("The Home action was not supported.")
        delay(350)
        val windows = try {
            service.windows
        } catch (_: Exception) {
            return DispatchResult.NotAttempted("The launcher could not be inspected.")
        }
        val launcherWindow = windows.firstOrNull { it.type == AccessibilityWindowInfo.TYPE_APPLICATION && it.isActive && it.root != null }
            ?: windows.firstOrNull { it.type == AccessibilityWindowInfo.TYPE_APPLICATION && it.root != null && looksLikeLauncher(it.root) }
            ?: return DispatchResult.NotAttempted("The launcher window is not available.")
        val root = launcherWindow.root ?: return DispatchResult.NotAttempted("The launcher root is not available.")
        try {
            val matches = findLabelMatches(root, label, limit = 2)
            if (matches.isEmpty()) return DispatchResult.NotAttempted("I can't open that app from this launcher.")
            if (matches.size > 1) {
                matches.forEach { recycle(it) }
                return DispatchResult.NotAttempted("Multiple launcher entries match that application.")
            }
            val node = matches.single()
            try {
                val clickable = if (node.isClickable) node else nearestClickable(node)
                if (clickable == null) return DispatchResult.NotAttempted("The launcher entry does not support opening.")
                val accepted = clickable.performAction(AccessibilityNodeInfo.ACTION_CLICK)
                return if (accepted) DispatchResult.Attempted(true) else DispatchResult.Rejected("The launcher rejected the selection.")
            } finally {
                recycle(node)
            }
        } finally {
            recycle(root)
        }
    }

    private fun looksLikeLauncher(root: AccessibilityNodeInfo): Boolean {
        val packageName = root.packageName?.toString().orEmpty()
        return packageName.contains("launcher", ignoreCase = true) || packageName.contains("home", ignoreCase = true)
    }

    private fun currentRoot(service: DroidiveAccessibilityService, expectedWindowId: Long): AccessibilityNodeInfo? {
        val window = activeApplicationWindow(service) ?: return null
        if (window.id.toLong() != expectedWindowId) return null
        return window.root
    }

    private fun findSemanticMatches(root: AccessibilityNodeInfo, target: ObservedNode, limit: Int): List<AccessibilityNodeInfo> {
        val results = mutableListOf<AccessibilityNodeInfo>()
        val stack = ArrayDeque<Pair<AccessibilityNodeInfo, Int>>()
        stack.addLast(root to 0)
        var visited = 0
        while (stack.isNotEmpty() && visited < 2_000 && results.size < limit) {
            val (node, depth) = stack.removeLast()
            visited += 1
            if (depth > 64) continue
            val role = SnapshotSanitizer.roleOfClassName(
                explicitRole = null,
                className = node.className?.toString(),
                editable = node.isEditable,
                clickable = node.isClickable,
                scrollable = node.isScrollable,
                heading = node.isHeading,
            )
            val label = node.contentDescription?.toString()?.takeIf { it.isNotBlank() }
                ?: node.hintText?.toString()?.takeIf { it.isNotBlank() && (node.isEditable || role == "text_field") }
            val text = node.text?.toString()?.takeIf { it.isNotBlank() }
            val actions = mapNodeActions(node)
            val matches = role == target.role && label == target.label && text == target.text &&
                actions.toSet() == target.actions.toSet() && node.isEditable == target.editable
            if (matches) {
                results.add(AccessibilityNodeInfo.obtain(node))
            }
            try {
                for (index in 0 until node.childCount) {
                    val child = node.getChild(index) ?: continue
                    stack.addLast(child to depth + 1)
                }
            } catch (_: Exception) {
                // Ignore children that cannot be read.
            }
        }
        return results
    }

    private fun findLabelMatches(root: AccessibilityNodeInfo, label: String, limit: Int): List<AccessibilityNodeInfo> {
        val results = mutableListOf<AccessibilityNodeInfo>()
        val stack = ArrayDeque<Pair<AccessibilityNodeInfo, Int>>()
        stack.addLast(root to 0)
        var visited = 0
        while (stack.isNotEmpty() && visited < 1_000 && results.size < limit) {
            val (node, depth) = stack.removeLast()
            visited += 1
            if (depth > 32) continue
            val displayText = node.text?.toString() ?: node.contentDescription?.toString()
            if (!displayText.isNullOrBlank() && displayText.trim().equals(label, ignoreCase = true)) {
                results.add(AccessibilityNodeInfo.obtain(node))
                continue
            }
            try {
                for (index in 0 until node.childCount) {
                    val child = node.getChild(index) ?: continue
                    stack.addLast(child to depth + 1)
                }
            } catch (_: Exception) {
                // Ignore unreadable children.
            }
        }
        return results
    }

    private fun nearestClickable(node: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        var current: AccessibilityNodeInfo? = node.parent
        var depth = 0
        while (current != null && depth < 6) {
            if (current.isClickable) return current
            current = current.parent
            depth += 1
        }
        return null
    }

    private fun mapNodeActions(node: AccessibilityNodeInfo): List<String> {
        val result = linkedSetOf<String>()
        for (action in node.actionList) {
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
        if (node.isClickable) result.add("click")
        if (node.isEditable) result.add("set_text")
        if (node.isScrollable) {
            result.add("scroll_forward")
            result.add("scroll_backward")
        }
        return result.toList()
    }

    private fun recycle(node: AccessibilityNodeInfo) {
        try {
            @Suppress("DEPRECATION")
            node.recycle()
        } catch (_: Exception) {
            // Already recycled or a no-op on newer Android versions.
        }
    }
}
