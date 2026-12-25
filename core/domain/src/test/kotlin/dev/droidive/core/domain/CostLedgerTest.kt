package dev.droidive.core.domain

import java.math.BigDecimal
import java.time.Instant
import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CostLedgerTest {
    private val catalog = PricingCatalogs.fictionalFixture()
    private val session = SessionId("session-01")
    private val connection = ConnectionId("connection-01")

    private fun cumulative(
        providerSession: String,
        rateClass: RateClass,
        seconds: Int,
        source: String,
        at: Instant,
        final: Boolean = false,
        model: String = "fixture-voice",
    ) = UsageObservation(
        sessionId = session,
        connectionId = connection,
        provider = "fixture",
        providerSessionId = providerSession,
        providerResponseId = null,
        sourceEventId = source,
        sourceEventType = "session.usage.updated",
        measurementMode = MeasurementMode.CUMULATIVE,
        category = UsageCategory.VOICE_DURATION,
        model = model,
        unit = UsageUnit.SECOND,
        quantity = BigDecimal(seconds),
        rateClass = rateClass,
        pricingVersion = PricingCatalogs.FICTIONAL_FIXTURE_VERSION,
        final = final,
        observedAtUtc = at,
    )

    private fun operation(
        providerResponseId: String,
        source: String,
        category: UsageCategory,
        model: String,
        unit: UsageUnit,
        quantity: BigDecimal = BigDecimal.ZERO,
        rateClass: RateClass = RateClass.OTHER,
        tokenUsage: TokenUsage? = null,
        at: Instant,
    ) = UsageObservation(
        sessionId = session,
        connectionId = connection,
        provider = "fixture",
        providerSessionId = "session-$providerResponseId",
        providerResponseId = providerResponseId,
        sourceEventId = source,
        sourceEventType = "response.completed",
        measurementMode = MeasurementMode.PER_OPERATION,
        category = category,
        model = model,
        unit = unit,
        quantity = quantity,
        rateClass = rateClass,
        tokenUsage = tokenUsage,
        pricingVersion = PricingCatalogs.FICTIONAL_FIXTURE_VERSION,
        final = true,
        observedAtUtc = at,
    )

    @Test
    fun fictionalFixtureProducesExactlyPointTwoFourSixFiveWithDuplicatesIgnored() {
        val ledger = CostLedger(catalog)
        val at = Instant.parse("2026-12-25T10:00:00Z")
        // Session A cumulative active: 10, 30, duplicate 30, 60, final 60.
        ledger.reconcile(cumulative("A", RateClass.ACTIVE_AUDIO, 10, "a1", at))
        ledger.reconcile(cumulative("A", RateClass.ACTIVE_AUDIO, 30, "a2", at.plusSeconds(1)))
        ledger.reconcile(cumulative("A", RateClass.ACTIVE_AUDIO, 30, "a3", at.plusSeconds(2)))
        ledger.reconcile(cumulative("A", RateClass.ACTIVE_AUDIO, 60, "a4", at.plusSeconds(3)))
        val finalOutcome = ledger.reconcile(cumulative("A", RateClass.ACTIVE_AUDIO, 60, "a5", at.plusSeconds(4), final = true))
        assertTrue(finalOutcome is ReconcileOutcome.Ignored)
        // Out-of-order older snapshot is ignored without subtracting.
        val outOfOrder = ledger.reconcile(cumulative("A", RateClass.ACTIVE_AUDIO, 30, "a6", at.plusSeconds(5)))
        assertTrue(outOfOrder is ReconcileOutcome.Ignored)
        // Session B: 30 active seconds and 60 evidenced standby seconds.
        ledger.reconcile(cumulative("B", RateClass.ACTIVE_AUDIO, 30, "b1", at))
        ledger.reconcile(cumulative("B", RateClass.STANDBY_AUDIO, 60, "b2", at))
        // Separate transcription operation: 30 seconds.
        ledger.reconcile(
            operation("tr-1", "tr-src", UsageCategory.TRANSCRIPTION, "fixture-transcribe", UsageUnit.SECOND, BigDecimal(30), RateClass.TRANSCRIPTION_DURATION, at = at)
        )
        // Execution response: 1000 input tokens including 200 cached, 100 output.
        ledger.reconcile(
            operation("resp-1", "exec-src", UsageCategory.EXECUTION_REASONING, "fixture-exec", UsageUnit.TOKEN, tokenUsage = TokenUsage(1000, 200, 100), at = at)
        )
        // Same completed execution response delivered twice under another event identity.
        val duplicate = ledger.reconcile(
            operation("resp-1", "exec-src-dup", UsageCategory.EXECUTION_REASONING, "fixture-exec", UsageUnit.TOKEN, tokenUsage = TokenUsage(1000, 200, 100), at = at)
        )
        assertTrue(duplicate is ReconcileOutcome.Ignored)
        // One separately billed memory extraction request.
        ledger.reconcile(
            operation("mem-1", "mem-src", UsageCategory.MEMORY_EXTRACTION, "fixture-memory", UsageUnit.REQUEST, BigDecimal.ONE, RateClass.REQUEST, at = at)
        )

        val summary = ledger.total()
        assertEquals(0, summary.totalUsd.compareTo(BigDecimal("0.2465")))
        assertEquals(CostCompleteness.REPORTED, summary.completeness)
        assertEquals("Estimated cost: $0.2465", summary.displayText())
    }

    @Test
    fun duplicatesFinalSnapshotsAndReconnectionsDoNotInflateTotals() {
        val ledger = CostLedger(catalog)
        val at = Instant.parse("2026-12-25T10:00:00Z")
        ledger.reconcile(cumulative("A", RateClass.ACTIVE_AUDIO, 10, "a1", at))
        ledger.reconcile(cumulative("A", RateClass.ACTIVE_AUDIO, 20, "a2", at, final = true))
        ledger.reconcile(cumulative("A", RateClass.ACTIVE_AUDIO, 20, "a3", at, final = true))
        assertTrue(ledger.reconcile(cumulative("A", RateClass.ACTIVE_AUDIO, 25, "a4", at)) is ReconcileOutcome.Ignored)
        // A reconnection creates a new provider session that is billed separately.
        ledger.reconcile(cumulative("B", RateClass.ACTIVE_AUDIO, 10, "b1", at))
        assertEquals(0, ledger.total().totalUsd.compareTo(BigDecimal("0.06")))
    }

    @Test
    fun unknownRatesInvalidCacheCountsAndProvisionalUsageAreVisibleNotSilentlyZero() {
        val ledger = CostLedger(catalog)
        val at = Instant.parse("2026-12-25T10:00:00Z")
        ledger.reconcile(
            operation("unknown-1", "u-src", UsageCategory.EXECUTION_REASONING, "unknown-model", UsageUnit.TOKEN, tokenUsage = TokenUsage(100, 0, 10), at = at)
        )
        val summary = ledger.total()
        assertEquals(0, summary.totalUsd.compareTo(BigDecimal.ZERO))
        assertEquals(CostCompleteness.UNKNOWN_RATE, summary.completeness)
        assertEquals(1, summary.unresolvedCount)
        assertTrue(summary.displayText().contains("unavailable"))
        assertFalse(summary.displayText().contains("$0.0000 — partial"))

        ledger.reconcile(
            operation("invalid-cache", "c-src", UsageCategory.EXECUTION_REASONING, "fixture-exec", UsageUnit.TOKEN, tokenUsage = TokenUsage(100, 200, 10), at = at)
        )
        val partial = ledger.total()
        assertEquals(CostCompleteness.PARTIAL, partial.completeness)
        assertTrue(partial.displayText().contains("partial usage available"))

        val provisionalLedger = CostLedger(catalog)
        provisionalLedger.reconcile(
            operation("prov-1", "p-src", UsageCategory.EXECUTION_REASONING, "fixture-exec", UsageUnit.TOKEN, tokenUsage = TokenUsage(1000, 0, 100), at = at)
                .copy(provisional = true)
        )
        assertEquals(CostCompleteness.PROVISIONAL, provisionalLedger.total().completeness)
    }

    @Test
    fun dailyAndMonthlyTotalsSplitAcrossBoundariesWithoutDoubleCounting() {
        val ledger = CostLedger(catalog, ZoneId.of("UTC"))
        ledger.reconcile(
            cumulative("A", RateClass.ACTIVE_AUDIO, 10, "d1", Instant.parse("2026-12-31T23:59:50Z"))
        )
        ledger.reconcile(
            cumulative("A", RateClass.ACTIVE_AUDIO, 30, "d2", Instant.parse("2027-01-01T00:00:10Z"))
        )
        val byDay = ledger.totalsByDay(ZoneId.of("UTC"))
        assertEquals(0, byDay[java.time.LocalDate.parse("2026-12-31")]!!.compareTo(BigDecimal("0.02")))
        assertEquals(0, byDay[java.time.LocalDate.parse("2027-01-01")]!!.compareTo(BigDecimal("0.04")))
        val byMonth = ledger.totalsByMonth(ZoneId.of("UTC"))
        assertEquals(0, byMonth[java.time.YearMonth.parse("2026-12")]!!.compareTo(BigDecimal("0.02")))
        assertEquals(0, byMonth[java.time.YearMonth.parse("2027-01")]!!.compareTo(BigDecimal("0.04")))
        val total = byDay.values.fold(BigDecimal.ZERO, BigDecimal::add)
        assertEquals(0, total.compareTo(ledger.total().totalUsd))
        val shifted = ledger.totalsByDay(ZoneId.of("Asia/Tokyo"))
        assertEquals(0, shifted[java.time.LocalDate.parse("2027-01-01")]!!.compareTo(BigDecimal("0.06")))
    }

    @Test
    fun publishedCatalogIncludesReviewedReferenceRatesWithoutFabricatingMemoryRate() {
        val published = PricingCatalogs.published()
        val live = published.find("openai", "gpt-live-1.2", UsageCategory.VOICE_DURATION, RateClass.ACTIVE_AUDIO, PricingCatalogs.PUBLISHED_VERSION)
        assertEquals(0, live!!.rateUsd.compareTo(BigDecimal("0.05")))
        val memory = published.find("openai", "gpt-5.4-mini", UsageCategory.MEMORY_EXTRACTION, RateClass.REQUEST, null)
        assertEquals(null, memory)
    }

    @Test
    fun openRouterPublishedRatesReconcileExecutionAndMemoryUsageUnderProviderVersion() {
        val published = PricingCatalogs.published()
        val version = PricingCatalogs.OPENROUTER_PUBLISHED_VERSION
        val activeVoice = published.find("openrouter", "openai/gpt-live-1.2", UsageCategory.VOICE_DURATION, RateClass.ACTIVE_AUDIO, version)
        assertEquals(0, activeVoice!!.rateUsd.compareTo(BigDecimal("0.05")))
        val inputRate = published.find("openrouter", "openai/gpt-5.4-mini", UsageCategory.EXECUTION_REASONING, RateClass.TEXT_INPUT, version)
        assertEquals(0, inputRate!!.rateUsd.compareTo(BigDecimal("0.75")))
        val outputRate = published.find("openrouter", "openai/gpt-5.4-mini", UsageCategory.MEMORY_EXTRACTION, RateClass.TEXT_OUTPUT, version)
        assertEquals(0, outputRate!!.rateUsd.compareTo(BigDecimal("4.50")))

        val ledger = CostLedger(published)
        val usage = UsageObservation(
            sessionId = session,
            connectionId = connection,
            provider = "openrouter",
            providerSessionId = null,
            providerResponseId = "resp-or-synthetic",
            sourceEventId = "source-or-synthetic",
            sourceEventType = "response.completed",
            measurementMode = MeasurementMode.PER_OPERATION,
            category = UsageCategory.EXECUTION_REASONING,
            model = "openai/gpt-5.4-mini",
            unit = UsageUnit.TOKEN,
            tokenUsage = TokenUsage(1_000, 200, 100),
            pricingVersion = version,
            final = true,
            observedAtUtc = Instant.parse("2026-12-25T10:00:00Z"),
        )
        assertTrue(ledger.reconcile(usage) is ReconcileOutcome.Accepted)
        assertEquals(0, ledger.total().totalUsd.compareTo(BigDecimal("0.001065")))
    }
}
