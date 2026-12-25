package dev.droidive.runtime.execution

import dev.droidive.core.domain.ObservedNode
import dev.droidive.core.domain.PolicyEffect
import dev.droidive.core.domain.PolicyEffectKind
import dev.droidive.core.domain.SnapshotObservation

/**
 * Deterministic post-action verification. A successful accessibility API return value is never
 * treated as proof of an application-level effect.
 */
object OutcomeVerifier {
    private val pendingWords = setOf("sending", "pending", "queued", "uploading")
    private val failureWords = setOf("failed", "not sent", "error sending", "couldn't send", "could not send")
    private val deliveredWords = setOf("sent", "delivered", "read")

    fun verify(
        toolWire: String,
        effect: PolicyEffect?,
        before: SnapshotObservation.Available,
        after: SnapshotObservation.Available,
    ): VerificationOutcome {
        if (!after.complete) {
            return VerificationOutcome.Uncertain("The post-action screen snapshot is incomplete, so the outcome cannot be confirmed.")
        }
        val beforeNodes = before.nodes
        val afterNodes = after.nodes
        val expectedText = effect?.text
        return when (effect?.kind ?: defaultKind(toolWire)) {
            PolicyEffectKind.FIELD_TEXT_EQUALS, PolicyEffectKind.DRAFT_PREPARED -> verifyFieldText(effect, expectedText, beforeNodes, afterNodes)
            PolicyEffectKind.OUTGOING_MESSAGE_CREATED -> verifyOutgoingMessage(effect, beforeNodes, afterNodes)
            PolicyEffectKind.APP_OPENED -> verifyAppOpened(effect, before, after)
            PolicyEffectKind.SCROLLED -> {
                if (after.screenFingerprint != before.screenFingerprint || contentChanged(beforeNodes, afterNodes)) {
                    VerificationOutcome.VerifiedSuccess("The visible content changed.", listOf("visible_content_changed=true"))
                } else {
                    VerificationOutcome.VerifiedFailure("The visible content did not change.", listOf("visible_content_changed=false"))
                }
            }
            PolicyEffectKind.SCREEN_CHANGED -> {
                if (after.screenFingerprint != before.screenFingerprint || contentChanged(beforeNodes, afterNodes)) {
                    VerificationOutcome.VerifiedSuccess("The screen changed as expected.", listOf("screen_changed=true"))
                } else {
                    VerificationOutcome.VerifiedFailure("The screen did not change as expected.", listOf("screen_changed=false"))
                }
            }
            PolicyEffectKind.DELIVERY_STATUS -> verifyDeliveryStatus(effect, afterNodes)
            PolicyEffectKind.TARGET_TAPPED, PolicyEffectKind.OTHER, PolicyEffectKind.NONE -> {
                if (after.screenFingerprint != before.screenFingerprint || contentChanged(beforeNodes, afterNodes)) {
                    VerificationOutcome.VerifiedSuccess("The interface changed after the action.", listOf("interface_changed=true"))
                } else {
                    VerificationOutcome.Uncertain("I couldn't confirm that the action changed the interface.")
                }
            }
        }
    }

    private fun defaultKind(toolWire: String): PolicyEffectKind = when (toolWire) {
        "type" -> PolicyEffectKind.FIELD_TEXT_EQUALS
        "tap" -> PolicyEffectKind.TARGET_TAPPED
        "scroll" -> PolicyEffectKind.SCROLLED
        "open_app" -> PolicyEffectKind.APP_OPENED
        "navigate_back", "go_home" -> PolicyEffectKind.SCREEN_CHANGED
        else -> PolicyEffectKind.NONE
    }

    private fun verifyFieldText(
        effect: PolicyEffect?,
        expectedText: String?,
        beforeNodes: List<ObservedNode>,
        afterNodes: List<ObservedNode>,
    ): VerificationOutcome {
        if (expectedText == null) {
            return VerificationOutcome.Uncertain("No exact text was available to verify.")
        }
        if (!recipientPresent(effect, afterNodes)) {
            return VerificationOutcome.VerifiedFailure("The conversation recipient is not visible in the resulting screen.", listOf("recipient_unchanged=false"))
        }
        val matches = afterNodes.filter { it.text == expectedText || it.label == expectedText }
        if (matches.isNotEmpty()) {
            val spoken = if (effect?.kind == PolicyEffectKind.DRAFT_PREPARED) {
                "The draft is ready. Nothing has been sent."
            } else {
                "The field contains the exact requested text."
            }
            return VerificationOutcome.VerifiedSuccess(
                spokenSummary = spoken,
                evidence = listOf("exact_content_present=true", "recipient_unchanged=true"),
            )
        }
        val wasPresent = beforeNodes.any { it.text == expectedText }
        return if (wasPresent) {
            VerificationOutcome.Uncertain("The expected text is no longer visible in the resulting screen.")
        } else {
            VerificationOutcome.VerifiedFailure("The field does not contain the expected text.", listOf("exact_content_present=false"))
        }
    }

    private fun verifyOutgoingMessage(
        effect: PolicyEffect?,
        beforeNodes: List<ObservedNode>,
        afterNodes: List<ObservedNode>,
    ): VerificationOutcome {
        val expectedText = effect?.text
            ?: return VerificationOutcome.Uncertain("No message content was available to verify.")
        if (!recipientPresent(effect, afterNodes)) {
            return VerificationOutcome.VerifiedFailure("The intended conversation is no longer visible.", listOf("recipient_unchanged=false"))
        }
        val nonMessageTexts = afterNodes.filterNot { it.text == expectedText || it.label == expectedText }
            .flatMap { listOfNotNull(it.label, it.text) }
        val statusWords = nonMessageTexts.flatMap { text ->
            text.lowercase().split(Regex("[^a-z0-9]+")).filter { it.isNotBlank() }
        }.toSet()
        val statusPhrases = nonMessageTexts.map { it.lowercase().trim() }
        val failed = statusWords.any { it in failureWords } || statusPhrases.any { phrase -> phrase in failureWords }
        val pending = statusWords.any { it in pendingWords } || statusPhrases.any { phrase -> phrase in pendingWords }
        val delivered = statusWords.any { it in deliveredWords }
        val matchingMessage = afterNodes.any { !it.editable && (it.text == expectedText || it.label == expectedText) }
        val existedBefore = beforeNodes.any { !it.editable && (it.text == expectedText || it.label == expectedText) }

        if (failed) {
            return VerificationOutcome.VerifiedFailure("The app shows a sending failure.", listOf("failure_indicator=true"))
        }
        if (pending) {
            return VerificationOutcome.Uncertain("The app shows the message as pending. I can't confirm it was sent.")
        }
        if (matchingMessage && !existedBefore) {
            return if (delivered) {
                VerificationOutcome.VerifiedSuccess(
                    spokenSummary = "The app shows the message as sent.",
                    evidence = listOf("new_outgoing_item=true", "matches_expected_content=true", "visible_delivery_state=sent"),
                    deliveryStatus = "sent",
                )
            } else {
                VerificationOutcome.VerifiedSuccess(
                    spokenSummary = "The message appears in the conversation. I can't confirm delivery.",
                    evidence = listOf("new_outgoing_item=true", "matches_expected_content=true"),
                    deliveryStatus = null,
                )
            }
        }
        if (matchingMessage && existedBefore) {
            return VerificationOutcome.Uncertain("A matching message already existed before the action. I can't confirm a new effect.")
        }
        return VerificationOutcome.Uncertain("I couldn't confirm that the message was sent.")
    }

    private fun verifyAppOpened(
        effect: PolicyEffect?,
        before: SnapshotObservation.Available,
        after: SnapshotObservation.Available,
    ): VerificationOutcome {
        val expected = (effect?.value ?: effect?.description)?.trim()
        val labelFound = !expected.isNullOrEmpty() && after.nodes.any { node ->
            listOfNotNull(node.label, node.text).any { it.contains(expected, ignoreCase = true) }
        }
        if (labelFound) {
            return VerificationOutcome.VerifiedSuccess("The application is open.", listOf("app_identity_matches=true"))
        }
        val packageChanged = before.appPackage.isNotBlank() &&
            after.appPackage.isNotBlank() &&
            before.appPackage != after.appPackage
        if (packageChanged) {
            return VerificationOutcome.VerifiedSuccess(
                "The application is open.",
                listOf("app_package_changed=true"),
            )
        }
        if (expected.isNullOrEmpty()) {
            return VerificationOutcome.Uncertain("No application identity was specified for verification.")
        }
        return VerificationOutcome.Uncertain("I couldn't verify which application is open.")
    }

    private fun verifyDeliveryStatus(effect: PolicyEffect?, afterNodes: List<ObservedNode>): VerificationOutcome {
        val expected = effect?.value?.lowercase()?.trim()
            ?: return VerificationOutcome.Uncertain("No delivery state was specified for verification.")
        val texts = afterNodes.flatMap { listOfNotNull(it.label, it.text) }.map { it.lowercase().trim() }
        return if (texts.any { it == expected || it.contains(expected) }) {
            VerificationOutcome.VerifiedSuccess("The app shows the expected delivery state.", listOf("delivery_state=$expected"))
        } else {
            VerificationOutcome.VerifiedFailure("The expected delivery state is not visible.", listOf("delivery_state=$expected"))
        }
    }

    private fun recipientPresent(effect: PolicyEffect?, afterNodes: List<ObservedNode>): Boolean {
        val recipient = effect?.recipient?.trim()?.takeIf { it.isNotEmpty() } ?: return true
        return afterNodes.any { node ->
            listOfNotNull(node.label, node.text).any { it.contains(recipient, ignoreCase = true) }
        }
    }

    private fun contentChanged(before: List<ObservedNode>, after: List<ObservedNode>): Boolean {
        if (before.size != after.size) return true
        return before.zip(after).any { (left, right) ->
            left.role != right.role || left.label != right.label || left.text != right.text ||
                left.enabled != right.enabled || left.actions != right.actions || left.parentRef != right.parentRef
        }
    }
}
