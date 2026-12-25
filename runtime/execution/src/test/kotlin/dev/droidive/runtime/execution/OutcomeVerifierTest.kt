package dev.droidive.runtime.execution

import dev.droidive.core.domain.ObservedNode
import dev.droidive.core.domain.PolicyEffect
import dev.droidive.core.domain.PolicyEffectKind
import dev.droidive.core.domain.SnapshotId
import dev.droidive.core.domain.SnapshotObservation
import org.junit.Assert.assertTrue
import org.junit.Test

class OutcomeVerifierTest {
    private fun snapshot(
        appPackage: String,
        nodes: List<ObservedNode> = emptyList(),
        fingerprint: String = "fp",
    ) = SnapshotObservation.Available(
        snapshotId = SnapshotId("snapshot-1"),
        generation = 1,
        appPackage = appPackage,
        windowId = 1,
        screenFingerprint = fingerprint,
        complete = true,
        nodes = nodes,
    )

    @Test
    fun appOpenedIsVerifiedByPackageChangeWhenAppLabelIsNotVisible() {
        val before = snapshot("com.google.android.apps.nexuslauncher")
        val after = snapshot("com.google.android.dialer")
        val effect = PolicyEffect(kind = PolicyEffectKind.APP_OPENED, description = "Phone")
        val outcome = OutcomeVerifier.verify("open_app", effect, before, after)
        assertTrue(outcome is VerificationOutcome.VerifiedSuccess)
        assertTrue((outcome as VerificationOutcome.VerifiedSuccess).evidence.contains("app_package_changed=true"))
    }

    @Test
    fun appOpenedIsVerifiedByVisibleLabelWhenPackageDoesNotChange() {
        val before = snapshot("com.google.android.dialer")
        val after = snapshot(
            "com.google.android.dialer",
            nodes = listOf(ObservedNode("n1", "text", "Phone", null, false, true, emptyList(), null, null)),
        )
        val effect = PolicyEffect(kind = PolicyEffectKind.APP_OPENED, description = "Phone")
        val outcome = OutcomeVerifier.verify("open_app", effect, before, after)
        assertTrue(outcome is VerificationOutcome.VerifiedSuccess)
        assertTrue((outcome as VerificationOutcome.VerifiedSuccess).evidence.contains("app_identity_matches=true"))
    }

    @Test
    fun appOpenedRemainsUncertainWithoutLabelOrPackageEvidence() {
        val before = snapshot("com.google.android.dialer")
        val after = snapshot("com.google.android.dialer")
        val effect = PolicyEffect(kind = PolicyEffectKind.APP_OPENED, description = "Phone")
        val outcome = OutcomeVerifier.verify("open_app", effect, before, after)
        assertTrue(outcome is VerificationOutcome.Uncertain)
    }

    @Test
    fun incompletePostActionSnapshotIsUncertain() {
        val before = snapshot("fixture", fingerprint = "fp-before")
        val after = snapshot("fixture", fingerprint = "fp-after").copy(complete = false)
        val outcome = OutcomeVerifier.verify("tap", PolicyEffect(kind = PolicyEffectKind.SCREEN_CHANGED), before, after)
        assertTrue(outcome is VerificationOutcome.Uncertain)
    }
}
