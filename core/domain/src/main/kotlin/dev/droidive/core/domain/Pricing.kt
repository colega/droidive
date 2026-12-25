package dev.droidive.core.domain

import java.math.BigDecimal
import java.math.RoundingMode
import java.time.Instant
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneId

enum class UsageCategory {
    VOICE_DURATION,
    VOICE_AUDIO_TOKENS,
    VOICE_TEXT_TOKENS,
    TRANSCRIPTION,
    EXECUTION_REASONING,
    MEMORY_EXTRACTION,
    SPEECH_SYNTHESIS,
    OTHER_BILLABLE_USAGE,
}

enum class RateClass {
    ACTIVE_AUDIO,
    STANDBY_AUDIO,
    AUDIO_INPUT,
    AUDIO_CACHED_INPUT,
    AUDIO_OUTPUT,
    TEXT_INPUT,
    TEXT_CACHED_INPUT,
    TEXT_OUTPUT,
    TRANSCRIPTION_DURATION,
    REQUEST,
    OTHER,
}

enum class UsageUnit {
    SECOND,
    TOKEN,
    REQUEST,
}

enum class MeasurementMode {
    CUMULATIVE,
    PER_OPERATION,
}

enum class CostCompleteness {
    PROVISIONAL,
    REPORTED,
    PARTIAL,
    UNKNOWN_RATE,
}

data class TokenUsage(
    val inputTokens: Long,
    val cachedInputTokens: Long = 0,
    val outputTokens: Long = 0,
) {
    init {
        require(inputTokens >= 0 && cachedInputTokens >= 0 && outputTokens >= 0) {
            "Token usage quantities must not be negative."
        }
    }

    val cachedExceedsInput: Boolean
        get() = cachedInputTokens > inputTokens
}

data class UsageObservation(
    val schemaVersion: Int = 1,
    val sessionId: SessionId,
    val connectionId: ConnectionId,
    val provider: String,
    val providerSessionId: String?,
    val providerResponseId: String?,
    val sourceEventId: String,
    val sourceEventType: String,
    val measurementMode: MeasurementMode,
    val category: UsageCategory,
    val model: String,
    val unit: UsageUnit,
    val quantity: BigDecimal = BigDecimal.ZERO,
    val rateClass: RateClass = RateClass.OTHER,
    val tokenUsage: TokenUsage? = null,
    val pricingVersion: String? = null,
    val final: Boolean = false,
    val observedAtUtc: Instant,
    val provisional: Boolean = false,
)

data class PricingEntry(
    val provider: String,
    val model: String,
    val category: UsageCategory,
    val rateClass: RateClass,
    val unit: UsageUnit,
    val unitQuantity: BigDecimal,
    val rateUsd: BigDecimal,
    val pricingVersion: String,
    val effectiveDate: String,
    val reviewDate: String,
    val sourceUrl: String,
    val serviceTier: String = "standard",
)

class PricingCatalog(val entries: List<PricingEntry>) {
    fun find(
        provider: String,
        model: String,
        category: UsageCategory,
        rateClass: RateClass,
        pricingVersion: String?,
    ): PricingEntry? = entries.firstOrNull {
        it.provider == provider &&
            it.model == model &&
            it.category == category &&
            it.rateClass == rateClass &&
            (pricingVersion == null || it.pricingVersion == pricingVersion)
    }

    fun findTokenRate(
        provider: String,
        model: String,
        category: UsageCategory,
        rateClass: RateClass,
        pricingVersion: String?,
    ): PricingEntry? = find(provider, model, category, rateClass, pricingVersion)
}

/**
 * Reviewed catalog entries. These are provider reference rates captured on the catalog review date
 * and are never treated as permanent billing rules.
 */
object PricingCatalogs {
    const val PUBLISHED_VERSION = "openai-2026-12-25"
    const val OPENROUTER_PUBLISHED_VERSION = "openrouter-2026-12-25"
    const val FICTIONAL_FIXTURE_VERSION = "fictional-fixture-v1"

    fun published(): PricingCatalog {
        val entries = listOf(
            PricingEntry("openai", "gpt-live-1.2", UsageCategory.VOICE_DURATION, RateClass.ACTIVE_AUDIO, UsageUnit.SECOND, BigDecimal(60), BigDecimal("0.05"), PUBLISHED_VERSION, "2026-12-25", "2026-12-25", "https://developers.openai.com/api/docs/pricing"),
            PricingEntry("openai", "gpt-live-1.2", UsageCategory.VOICE_DURATION, RateClass.STANDBY_AUDIO, UsageUnit.SECOND, BigDecimal(60), BigDecimal("0.02"), PUBLISHED_VERSION, "2026-12-25", "2026-12-25", "https://developers.openai.com/api/docs/pricing"),
            PricingEntry("openai", "gpt-realtime-2", UsageCategory.VOICE_AUDIO_TOKENS, RateClass.AUDIO_INPUT, UsageUnit.TOKEN, BigDecimal(1_000_000), BigDecimal("32.00"), PUBLISHED_VERSION, "2026-12-25", "2026-12-25", "https://developers.openai.com/api/docs/pricing"),
            PricingEntry("openai", "gpt-realtime-2", UsageCategory.VOICE_AUDIO_TOKENS, RateClass.AUDIO_CACHED_INPUT, UsageUnit.TOKEN, BigDecimal(1_000_000), BigDecimal("0.40"), PUBLISHED_VERSION, "2026-12-25", "2026-12-25", "https://developers.openai.com/api/docs/pricing"),
            PricingEntry("openai", "gpt-realtime-2", UsageCategory.VOICE_AUDIO_TOKENS, RateClass.AUDIO_OUTPUT, UsageUnit.TOKEN, BigDecimal(1_000_000), BigDecimal("64.00"), PUBLISHED_VERSION, "2026-12-25", "2026-12-25", "https://developers.openai.com/api/docs/pricing"),
            PricingEntry("openai", "gpt-realtime-2", UsageCategory.VOICE_TEXT_TOKENS, RateClass.TEXT_INPUT, UsageUnit.TOKEN, BigDecimal(1_000_000), BigDecimal("4.00"), PUBLISHED_VERSION, "2026-12-25", "2026-12-25", "https://developers.openai.com/api/docs/pricing"),
            PricingEntry("openai", "gpt-realtime-2", UsageCategory.VOICE_TEXT_TOKENS, RateClass.TEXT_CACHED_INPUT, UsageUnit.TOKEN, BigDecimal(1_000_000), BigDecimal("0.40"), PUBLISHED_VERSION, "2026-12-25", "2026-12-25", "https://developers.openai.com/api/docs/pricing"),
            PricingEntry("openai", "gpt-realtime-2", UsageCategory.VOICE_TEXT_TOKENS, RateClass.TEXT_OUTPUT, UsageUnit.TOKEN, BigDecimal(1_000_000), BigDecimal("24.00"), PUBLISHED_VERSION, "2026-12-25", "2026-12-25", "https://developers.openai.com/api/docs/pricing"),
            PricingEntry("openai", "gpt-transcribe", UsageCategory.TRANSCRIPTION, RateClass.TRANSCRIPTION_DURATION, UsageUnit.SECOND, BigDecimal(60), BigDecimal("0.0045"), PUBLISHED_VERSION, "2026-12-25", "2026-12-25", "https://developers.openai.com/api/docs/pricing"),
            PricingEntry("openai", "gpt-5.4-mini", UsageCategory.EXECUTION_REASONING, RateClass.TEXT_INPUT, UsageUnit.TOKEN, BigDecimal(1_000_000), BigDecimal("0.75"), PUBLISHED_VERSION, "2026-12-25", "2026-12-25", "https://developers.openai.com/api/docs/pricing"),
            PricingEntry("openai", "gpt-5.4-mini", UsageCategory.EXECUTION_REASONING, RateClass.TEXT_CACHED_INPUT, UsageUnit.TOKEN, BigDecimal(1_000_000), BigDecimal("0.075"), PUBLISHED_VERSION, "2026-12-25", "2026-12-25", "https://developers.openai.com/api/docs/pricing"),
            PricingEntry("openai", "gpt-5.4-mini", UsageCategory.EXECUTION_REASONING, RateClass.TEXT_OUTPUT, UsageUnit.TOKEN, BigDecimal(1_000_000), BigDecimal("4.50"), PUBLISHED_VERSION, "2026-12-25", "2026-12-25", "https://developers.openai.com/api/docs/pricing"),
            PricingEntry("openai", "gpt-5.4-mini", UsageCategory.MEMORY_EXTRACTION, RateClass.TEXT_INPUT, UsageUnit.TOKEN, BigDecimal(1_000_000), BigDecimal("0.75"), PUBLISHED_VERSION, "2026-12-25", "2026-12-25", "https://developers.openai.com/api/docs/pricing"),
            PricingEntry("openai", "gpt-5.4-mini", UsageCategory.MEMORY_EXTRACTION, RateClass.TEXT_CACHED_INPUT, UsageUnit.TOKEN, BigDecimal(1_000_000), BigDecimal("0.075"), PUBLISHED_VERSION, "2026-12-25", "2026-12-25", "https://developers.openai.com/api/docs/pricing"),
            PricingEntry("openai", "gpt-5.4-mini", UsageCategory.MEMORY_EXTRACTION, RateClass.TEXT_OUTPUT, UsageUnit.TOKEN, BigDecimal(1_000_000), BigDecimal("4.50"), PUBLISHED_VERSION, "2026-12-25", "2026-12-25", "https://developers.openai.com/api/docs/pricing"),
            PricingEntry("openrouter", "openai/gpt-live-1.2", UsageCategory.VOICE_DURATION, RateClass.ACTIVE_AUDIO, UsageUnit.SECOND, BigDecimal(60), BigDecimal("0.05"), OPENROUTER_PUBLISHED_VERSION, "2026-12-25", "2026-12-25", "https://openrouter.ai/openai/gpt-live-1.2"),
            PricingEntry("openrouter", "openai/gpt-live-1.2", UsageCategory.VOICE_DURATION, RateClass.STANDBY_AUDIO, UsageUnit.SECOND, BigDecimal(60), BigDecimal("0.05"), OPENROUTER_PUBLISHED_VERSION, "2026-12-25", "2026-12-25", "https://openrouter.ai/openai/gpt-live-1.2"),
            PricingEntry("openrouter", "openai/gpt-5.4-mini", UsageCategory.EXECUTION_REASONING, RateClass.TEXT_INPUT, UsageUnit.TOKEN, BigDecimal(1_000_000), BigDecimal("0.75"), OPENROUTER_PUBLISHED_VERSION, "2026-12-25", "2026-12-25", "https://openrouter.ai/openai/gpt-5.4-mini"),
            PricingEntry("openrouter", "openai/gpt-5.4-mini", UsageCategory.EXECUTION_REASONING, RateClass.TEXT_CACHED_INPUT, UsageUnit.TOKEN, BigDecimal(1_000_000), BigDecimal("0.075"), OPENROUTER_PUBLISHED_VERSION, "2026-12-25", "2026-12-25", "https://openrouter.ai/openai/gpt-5.4-mini"),
            PricingEntry("openrouter", "openai/gpt-5.4-mini", UsageCategory.EXECUTION_REASONING, RateClass.TEXT_OUTPUT, UsageUnit.TOKEN, BigDecimal(1_000_000), BigDecimal("4.50"), OPENROUTER_PUBLISHED_VERSION, "2026-12-25", "2026-12-25", "https://openrouter.ai/openai/gpt-5.4-mini"),
            PricingEntry("openrouter", "openai/gpt-5.4-mini", UsageCategory.MEMORY_EXTRACTION, RateClass.TEXT_INPUT, UsageUnit.TOKEN, BigDecimal(1_000_000), BigDecimal("0.75"), OPENROUTER_PUBLISHED_VERSION, "2026-12-25", "2026-12-25", "https://openrouter.ai/openai/gpt-5.4-mini"),
            PricingEntry("openrouter", "openai/gpt-5.4-mini", UsageCategory.MEMORY_EXTRACTION, RateClass.TEXT_CACHED_INPUT, UsageUnit.TOKEN, BigDecimal(1_000_000), BigDecimal("0.075"), OPENROUTER_PUBLISHED_VERSION, "2026-12-25", "2026-12-25", "https://openrouter.ai/openai/gpt-5.4-mini"),
            PricingEntry("openrouter", "openai/gpt-5.4-mini", UsageCategory.MEMORY_EXTRACTION, RateClass.TEXT_OUTPUT, UsageUnit.TOKEN, BigDecimal(1_000_000), BigDecimal("4.50"), OPENROUTER_PUBLISHED_VERSION, "2026-12-25", "2026-12-25", "https://openrouter.ai/openai/gpt-5.4-mini"),
        )
        return PricingCatalog(entries)
    }

    /**
     * Intentionally fictional rates used only by deterministic offline fixtures.
     */
    fun fictionalFixture(): PricingCatalog {
        val entries = listOf(
            PricingEntry("fixture", "fixture-voice", UsageCategory.VOICE_DURATION, RateClass.ACTIVE_AUDIO, UsageUnit.SECOND, BigDecimal(60), BigDecimal("0.12"), FICTIONAL_FIXTURE_VERSION, "2026-01-01", "2026-01-01", "fixture://pricing"),
            PricingEntry("fixture", "fixture-voice", UsageCategory.VOICE_DURATION, RateClass.STANDBY_AUDIO, UsageUnit.SECOND, BigDecimal(60), BigDecimal("0.03"), FICTIONAL_FIXTURE_VERSION, "2026-01-01", "2026-01-01", "fixture://pricing"),
            PricingEntry("fixture", "fixture-transcribe", UsageCategory.TRANSCRIPTION, RateClass.TRANSCRIPTION_DURATION, UsageUnit.SECOND, BigDecimal(60), BigDecimal("0.06"), FICTIONAL_FIXTURE_VERSION, "2026-01-01", "2026-01-01", "fixture://pricing"),
            PricingEntry("fixture", "fixture-exec", UsageCategory.EXECUTION_REASONING, RateClass.TEXT_INPUT, UsageUnit.TOKEN, BigDecimal(1_000_000), BigDecimal("2.00"), FICTIONAL_FIXTURE_VERSION, "2026-01-01", "2026-01-01", "fixture://pricing"),
            PricingEntry("fixture", "fixture-exec", UsageCategory.EXECUTION_REASONING, RateClass.TEXT_CACHED_INPUT, UsageUnit.TOKEN, BigDecimal(1_000_000), BigDecimal("0.50"), FICTIONAL_FIXTURE_VERSION, "2026-01-01", "2026-01-01", "fixture://pricing"),
            PricingEntry("fixture", "fixture-exec", UsageCategory.EXECUTION_REASONING, RateClass.TEXT_OUTPUT, UsageUnit.TOKEN, BigDecimal(1_000_000), BigDecimal("8.00"), FICTIONAL_FIXTURE_VERSION, "2026-01-01", "2026-01-01", "fixture://pricing"),
            PricingEntry("fixture", "fixture-memory", UsageCategory.MEMORY_EXTRACTION, RateClass.REQUEST, UsageUnit.REQUEST, BigDecimal(1), BigDecimal("0.004"), FICTIONAL_FIXTURE_VERSION, "2026-01-01", "2026-01-01", "fixture://pricing"),
        )
        return PricingCatalog(entries)
    }
}

data class CostEntry(
    val idempotencyKey: String,
    val sessionId: SessionId,
    val category: UsageCategory,
    val amountUsd: BigDecimal,
    val completeness: CostCompleteness,
    val pricingVersion: String?,
    val occurredAtUtc: Instant,
    val description: String,
)

data class CostSummary(
    val totalUsd: BigDecimal,
    val completeness: CostCompleteness,
    val entryCount: Int,
    val unresolvedCount: Int,
) {
    fun formatUsd(): String = "$${totalUsd.setScale(4, RoundingMode.HALF_UP).toPlainString()}"

    fun displayText(): String = when (completeness) {
        CostCompleteness.REPORTED, CostCompleteness.PROVISIONAL -> "Estimated cost: ${formatUsd()}"
        CostCompleteness.PARTIAL -> "Estimated cost: ${formatUsd()} — partial usage available"
        CostCompleteness.UNKNOWN_RATE -> "Estimated cost: unavailable — usage recorded at an unknown rate (${formatUsd()} known)"
    }
}

sealed interface ReconcileOutcome {
    data class Accepted(val entry: CostEntry?) : ReconcileOutcome
    data class Ignored(val reason: String) : ReconcileOutcome
}

/**
 * Deterministic usage reconciliation and cost ledger. Cumulative duration snapshots are replaced
 * monotonically, while per-operation identities are deduplicated by provider operation identity.
 */
class CostLedger(
    private val catalog: PricingCatalog,
    private val zoneId: ZoneId = ZoneId.of("UTC"),
) {
    private data class CumulativeState(
        val quantity: BigDecimal,
        val final: Boolean,
        val pricingVersion: String?,
        val model: String,
        val sequence: Int,
    )

    private val cumulativeStates = mutableMapOf<String, CumulativeState>()
    private val operationKeys = mutableSetOf<String>()
    private val entries = mutableListOf<CostEntry>()
    private var cumulativeChunkCounter = 0

    fun entries(): List<CostEntry> = entries.toList()

    fun reconcile(observation: UsageObservation): ReconcileOutcome {
        require(observation.schemaVersion >= 1) { "Unsupported usage observation schema." }
        return when (observation.measurementMode) {
            MeasurementMode.CUMULATIVE -> reconcileCumulative(observation)
            MeasurementMode.PER_OPERATION -> reconcileOperation(observation)
        }
    }

    private fun reconcileCumulative(observation: UsageObservation): ReconcileOutcome {
        if (observation.quantity < BigDecimal.ZERO) {
            return ReconcileOutcome.Ignored("Negative cumulative quantity rejected.")
        }
        val scope = observation.providerSessionId ?: observation.connectionId.value
        val key = "duration:${observation.provider}:$scope:${observation.rateClass}"
        val previous = cumulativeStates[key]
        if (previous != null) {
            if (previous.final) return ReconcileOutcome.Ignored("Final cumulative usage was already reconciled.")
            if (observation.quantity < previous.quantity) return ReconcileOutcome.Ignored("Out-of-order older cumulative snapshot ignored.")
            if (observation.quantity == previous.quantity) {
                if (observation.final) {
                    cumulativeStates[key] = previous.copy(final = true)
                }
                return ReconcileOutcome.Ignored("Duplicate cumulative snapshot ignored.")
            }
        }
        val priorQuantity = previous?.quantity ?: BigDecimal.ZERO
        val delta = observation.quantity.subtract(priorQuantity)
        cumulativeStates[key] = CumulativeState(
            quantity = observation.quantity,
            final = observation.final,
            pricingVersion = observation.pricingVersion,
            model = observation.model,
            sequence = (previous?.sequence ?: 0) + 1,
        )
        cumulativeChunkCounter += 1
        val entry = priceDurationChunk(observation, delta, "$key:chunk:$cumulativeChunkCounter")
        entries.add(entry)
        return ReconcileOutcome.Accepted(entry)
    }

    private fun reconcileOperation(observation: UsageObservation): ReconcileOutcome {
        val operationIdentity = observation.providerResponseId ?: observation.sourceEventId
        val key = "op:${observation.provider}:$operationIdentity:${observation.category}:${observation.rateClass}"
        if (!operationKeys.add(key)) {
            return ReconcileOutcome.Ignored("Duplicate provider operation was already reconciled.")
        }
        val entry = if (observation.tokenUsage != null) {
            priceTokenOperation(observation, key)
        } else {
            priceScalarOperation(observation, key)
        }
        entries.add(entry)
        return ReconcileOutcome.Accepted(entry)
    }

    private fun priceTokenOperation(observation: UsageObservation, key: String): CostEntry {
        val usage = observation.tokenUsage!!
        if (usage.cachedExceedsInput) {
            return CostEntry(
                idempotencyKey = key,
                sessionId = observation.sessionId,
                category = observation.category,
                amountUsd = BigDecimal.ZERO,
                completeness = CostCompleteness.PARTIAL,
                pricingVersion = observation.pricingVersion,
                occurredAtUtc = observation.observedAtUtc,
                description = "Unresolved token usage: cached tokens exceed total input tokens.",
            )
        }
        val inputClass = when (observation.category) {
            UsageCategory.VOICE_AUDIO_TOKENS -> RateClass.AUDIO_INPUT
            UsageCategory.VOICE_TEXT_TOKENS -> RateClass.TEXT_INPUT
            else -> RateClass.TEXT_INPUT
        }
        val cachedClass = when (inputClass) {
            RateClass.AUDIO_INPUT -> RateClass.AUDIO_CACHED_INPUT
            else -> RateClass.TEXT_CACHED_INPUT
        }
        val outputClass = when (inputClass) {
            RateClass.AUDIO_INPUT -> RateClass.AUDIO_OUTPUT
            else -> RateClass.TEXT_OUTPUT
        }
        val inputRate = catalog.findTokenRate(observation.provider, observation.model, observation.category, inputClass, observation.pricingVersion)
        val cachedRate = catalog.findTokenRate(observation.provider, observation.model, observation.category, cachedClass, observation.pricingVersion)
        val outputRate = catalog.findTokenRate(observation.provider, observation.model, observation.category, outputClass, observation.pricingVersion)
        val missingRate = (usage.inputTokens > usage.cachedInputTokens && inputRate == null) ||
            (usage.cachedInputTokens > 0 && cachedRate == null) ||
            (usage.outputTokens > 0 && outputRate == null)
        if (missingRate) {
            return CostEntry(
                idempotencyKey = key,
                sessionId = observation.sessionId,
                category = observation.category,
                amountUsd = BigDecimal.ZERO,
                completeness = CostCompleteness.UNKNOWN_RATE,
                pricingVersion = observation.pricingVersion,
                occurredAtUtc = observation.observedAtUtc,
                description = "Usage recorded without an applicable pricing rate.",
            )
        }
        val uncachedInput = usage.inputTokens - usage.cachedInputTokens
        var amount = BigDecimal.ZERO
        if (uncachedInput > 0) {
            amount = amount.add(priceTokens(BigDecimal(uncachedInput), inputRate!!))
        }
        if (usage.cachedInputTokens > 0) {
            amount = amount.add(priceTokens(BigDecimal(usage.cachedInputTokens), cachedRate!!))
        }
        if (usage.outputTokens > 0) {
            amount = amount.add(priceTokens(BigDecimal(usage.outputTokens), outputRate!!))
        }
        return CostEntry(
            idempotencyKey = key,
            sessionId = observation.sessionId,
            category = observation.category,
            amountUsd = amount,
            completeness = if (observation.provisional) CostCompleteness.PROVISIONAL else CostCompleteness.REPORTED,
            pricingVersion = observation.pricingVersion ?: inputRate?.pricingVersion,
            occurredAtUtc = observation.observedAtUtc,
            description = "Token usage ${usage.inputTokens} input (${usage.cachedInputTokens} cached), ${usage.outputTokens} output.",
        )
    }

    private fun priceScalarOperation(observation: UsageObservation, key: String): CostEntry {
        val entry = catalog.find(observation.provider, observation.model, observation.category, observation.rateClass, observation.pricingVersion)
        if (entry == null) {
            return CostEntry(
                idempotencyKey = key,
                sessionId = observation.sessionId,
                category = observation.category,
                amountUsd = BigDecimal.ZERO,
                completeness = CostCompleteness.UNKNOWN_RATE,
                pricingVersion = observation.pricingVersion,
                occurredAtUtc = observation.observedAtUtc,
                description = "Usage recorded without an applicable pricing rate.",
            )
        }
        val amount = priceScaled(observation.quantity, entry.rateUsd, entry.unitQuantity)
        return CostEntry(
            idempotencyKey = key,
            sessionId = observation.sessionId,
            category = observation.category,
            amountUsd = amount,
            completeness = if (observation.provisional) CostCompleteness.PROVISIONAL else CostCompleteness.REPORTED,
            pricingVersion = entry.pricingVersion,
            occurredAtUtc = observation.observedAtUtc,
            description = "${observation.quantity.toPlainString()} ${observation.unit.name.lowercase()} at ${entry.rateUsd.toPlainString()} USD per ${entry.unitQuantity.toPlainString()}.",
        )
    }

    private fun priceDurationChunk(observation: UsageObservation, delta: BigDecimal, key: String): CostEntry {
        val entry = catalog.find(observation.provider, observation.model, observation.category, observation.rateClass, observation.pricingVersion)
        if (entry == null) {
            return CostEntry(
                idempotencyKey = key,
                sessionId = observation.sessionId,
                category = observation.category,
                amountUsd = BigDecimal.ZERO,
                completeness = CostCompleteness.UNKNOWN_RATE,
                pricingVersion = observation.pricingVersion,
                occurredAtUtc = observation.observedAtUtc,
                description = "Duration usage recorded without an applicable pricing rate.",
            )
        }
        val amount = priceScaled(delta, entry.rateUsd, entry.unitQuantity)
        return CostEntry(
            idempotencyKey = key,
            sessionId = observation.sessionId,
            category = observation.category,
            amountUsd = amount,
            completeness = if (observation.provisional) CostCompleteness.PROVISIONAL else CostCompleteness.REPORTED,
            pricingVersion = entry.pricingVersion,
            occurredAtUtc = observation.observedAtUtc,
            description = "${delta.toPlainString()} seconds of ${observation.rateClass.name.lowercase()} duration.",
        )
    }

    private fun priceTokens(tokens: BigDecimal, entry: PricingEntry): BigDecimal =
        priceScaled(tokens, entry.rateUsd, entry.unitQuantity)

    private fun priceScaled(quantity: BigDecimal, rateUsd: BigDecimal, unitQuantity: BigDecimal): BigDecimal =
        quantity.multiply(rateUsd).divide(unitQuantity, 12, RoundingMode.HALF_UP)

    fun total(): CostSummary = summarize(entries)

    fun totalForSession(sessionId: SessionId): CostSummary = summarize(entries.filter { it.sessionId == sessionId })

    private fun summarize(source: List<CostEntry>): CostSummary {
        val total = source.fold(BigDecimal.ZERO) { acc, entry -> acc.add(entry.amountUsd) }
        val unresolved = source.count { it.completeness == CostCompleteness.UNKNOWN_RATE || it.completeness == CostCompleteness.PARTIAL }
        val unknownRate = source.count { it.completeness == CostCompleteness.UNKNOWN_RATE }
        val completeness = when {
            source.isEmpty() -> CostCompleteness.PROVISIONAL
            unknownRate == source.size -> CostCompleteness.UNKNOWN_RATE
            unresolved > 0 -> CostCompleteness.PARTIAL
            source.any { it.completeness == CostCompleteness.PROVISIONAL } -> CostCompleteness.PROVISIONAL
            else -> CostCompleteness.REPORTED
        }
        return CostSummary(total, completeness, source.size, unresolved)
    }

    fun totalsByDay(zone: ZoneId = zoneId): Map<LocalDate, BigDecimal> {
        val grouped = entries.groupBy { it.occurredAtUtc.atZone(zone).toLocalDate() }
        return grouped.mapValues { (_, dayEntries) -> dayEntries.fold(BigDecimal.ZERO) { acc, e -> acc.add(e.amountUsd) } }
    }

    fun totalsByMonth(zone: ZoneId = zoneId): Map<YearMonth, BigDecimal> {
        val grouped = entries.groupBy { YearMonth.from(it.occurredAtUtc.atZone(zone)) }
        return grouped.mapValues { (_, monthEntries) -> monthEntries.fold(BigDecimal.ZERO) { acc, e -> acc.add(e.amountUsd) } }
    }
}
