package dev.droidive.app

import dev.droidive.core.domain.CostCompleteness
import dev.droidive.core.domain.CostLedger
import dev.droidive.core.domain.CostSummary
import dev.droidive.core.domain.PricingCatalog
import dev.droidive.core.domain.ReconcileOutcome
import dev.droidive.core.domain.UsageObservation
import dev.droidive.core.storage.RoomUsageRepository
import java.math.BigDecimal
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneId
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

class AppUsageManager(
    private val repository: RoomUsageRepository,
    private val catalog: PricingCatalog,
) {
    private val mutex = Mutex()
    private var ledger = CostLedger(catalog)
    private var loaded = false
    private val summaryState = MutableStateFlow(CostSummary(BigDecimal.ZERO, CostCompleteness.PROVISIONAL, 0, 0))
    val summary: StateFlow<CostSummary> = summaryState

    suspend fun ensureLoaded() {
        mutex.withLock {
            if (!loaded) {
                ledger = CostLedger(catalog)
                repository.allObservations().forEach { ledger.reconcile(it) }
                loaded = true
                summaryState.value = ledger.total()
            }
        }
    }

    suspend fun record(observation: UsageObservation): ReconcileOutcome = mutex.withLock {
        if (!loaded) {
            ledger = CostLedger(catalog)
            repository.allObservations().forEach { ledger.reconcile(it) }
            loaded = true
        }
        val outcome = ledger.reconcile(observation)
        repository.saveObservation(observation)
        if (outcome is ReconcileOutcome.Accepted) {
            outcome.entry?.let { entry -> repository.saveCostEntry(entry) }
        }
        summaryState.value = ledger.total()
        outcome
    }

    suspend fun totalsByDay(zone: ZoneId = ZoneId.systemDefault()): Map<LocalDate, BigDecimal> {
        ensureLoaded()
        return mutex.withLock { ledger.totalsByDay(zone) }
    }

    suspend fun totalsByMonth(zone: ZoneId = ZoneId.systemDefault()): Map<YearMonth, BigDecimal> {
        ensureLoaded()
        return mutex.withLock { ledger.totalsByMonth(zone) }
    }

    suspend fun summaryFor(sessionId: dev.droidive.core.domain.SessionId): CostSummary {
        ensureLoaded()
        return mutex.withLock { ledger.totalForSession(sessionId) }
    }
}
