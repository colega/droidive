package dev.droidive.runtime.session

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class IdleSuspensionPolicyTest {
    @Test
    fun idleSuspensionIsDisabledByDefaultIncludingForLongSilence() {
        val config = IdleSuspensionConfig()
        assertFalse(config.enabled)
        assertEquals(IdleDecision.DISABLED, IdleSuspensionPolicy.evaluate(config, 600_000, false, false, false))
    }

    @Test
    fun enabledPolicyNeverSuspendsWithPendingApprovalTaskOrResponse() {
        val config = IdleSuspensionConfig(enabled = true, idleThresholdMs = 60_000)
        assertEquals(IdleDecision.BLOCKED_PENDING_WORK, IdleSuspensionPolicy.evaluate(config, 120_000, true, false, false))
        assertEquals(IdleDecision.BLOCKED_PENDING_WORK, IdleSuspensionPolicy.evaluate(config, 120_000, false, true, false))
        assertEquals(IdleDecision.BLOCKED_PENDING_WORK, IdleSuspensionPolicy.evaluate(config, 120_000, false, false, true))
        assertEquals(IdleDecision.KEEP_ACTIVE, IdleSuspensionPolicy.evaluate(config, 30_000, false, false, false))
        assertEquals(IdleDecision.SUSPEND_CANDIDATE, IdleSuspensionPolicy.evaluate(config, 60_000, false, false, false))
    }

    @Test
    fun syntheticOnsetDetectorRequiresSustainedEnergyAndIgnoresSilence() {
        val detector = SyntheticSpeechOnsetDetector(rmsThreshold = 500, onsetFrames = 2)
        val silence = ByteArray(960)
        val loud = ByteArray(960) { index -> if (index % 2 == 0) 0x20.toByte() else 0x10.toByte() }
        assertFalse(detector.feedPcm16(silence))
        assertFalse(detector.feedPcm16(loud))
        assertTrue(detector.feedPcm16(loud))
        assertFalse(detector.feedPcm16(silence))
    }
}
