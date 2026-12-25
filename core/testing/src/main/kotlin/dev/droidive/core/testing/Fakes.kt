package dev.droidive.core.testing

import dev.droidive.core.domain.ApiProvider
import dev.droidive.core.domain.ConsentRepository
import dev.droidive.core.domain.CredentialValidator
import dev.droidive.core.domain.CredentialVault
import dev.droidive.core.domain.CredentialView
import dev.droidive.core.domain.CredentialStatus
import dev.droidive.core.domain.MonotonicClock
import dev.droidive.core.domain.NoticeAcceptance
import dev.droidive.core.domain.ProviderValidationCategory
import dev.droidive.core.domain.ProviderValidationResult
import dev.droidive.core.domain.ScreenObserver
import dev.droidive.core.domain.SnapshotObservation
import dev.droidive.core.domain.TaskJournal
import dev.droidive.core.domain.ActionId
import dev.droidive.core.domain.ActionJournalRecord
import dev.droidive.core.domain.JournalState
import dev.droidive.core.domain.WallClock
import dev.droidive.core.protocol.ConnectionResult
import dev.droidive.core.protocol.PcmFrame
import dev.droidive.core.protocol.VoiceContextUpdate
import dev.droidive.core.protocol.VoiceEvent
import dev.droidive.core.protocol.VoiceSessionConfig
import dev.droidive.core.protocol.VoiceTransport
import java.time.Instant
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.receiveAsFlow

class VirtualClock(
    private val startUtc: Instant = Instant.parse("2026-12-25T10:00:00Z"),
) : WallClock, MonotonicClock {
    private var elapsed: Long = 0

    override fun nowUtc(): Instant = startUtc.plusMillis(elapsed)

    override fun elapsedMs(): Long = elapsed

    fun advance(ms: Long) {
        require(ms >= 0) { "Virtual time must not move backwards." }
        elapsed += ms
    }
}

class FakeCredentialVault(initial: String? = null, initialProvider: ApiProvider = ApiProvider.OPENAI) : CredentialVault {
    private var stored: String? = initial
    private var view = CredentialView(
        if (initial == null) CredentialStatus.NOT_CONFIGURED else CredentialStatus.SAVED_NOT_VERIFIED,
        provider = initialProvider,
    )

    override suspend fun store(apiKey: String, provider: ApiProvider) {
        stored = apiKey
        view = CredentialView(CredentialStatus.SAVED_NOT_VERIFIED, provider = provider)
    }

    override suspend fun load(): String? = stored

    override suspend fun delete() {
        stored = null
        view = CredentialView(CredentialStatus.NOT_CONFIGURED, provider = view.provider)
    }

    override suspend fun view(): CredentialView = view

    override suspend fun markVerified(verified: Boolean, failureCategory: String?) {
        view = view.copy(
            status = if (verified) CredentialStatus.VERIFIED else CredentialStatus.REJECTED,
            lastValidatedAtUtc = null,
            failureCategory = failureCategory,
        )
    }
}

class FakeConsentRepository(initial: NoticeAcceptance = NoticeAcceptance()) : ConsentRepository {
    private val state = MutableStateFlow(initial)

    override fun observe(): Flow<NoticeAcceptance> = state

    override suspend fun accept(version: Int, atUtc: Instant) {
        state.value = NoticeAcceptance(noticeVersion = state.value.noticeVersion, acceptedVersion = version, acceptedAtUtc = atUtc)
    }

    override suspend fun decline() {
        state.value = state.value.copy(acceptedVersion = null, acceptedAtUtc = null)
    }

    override suspend fun current(): NoticeAcceptance = state.value
}

class FakeCredentialValidator(
    private val result: ProviderValidationResult = ProviderValidationResult(ProviderValidationCategory.VALID, "Credential verified."),
) : CredentialValidator {
    val calls = mutableListOf<String>()

    override suspend fun validate(apiKey: String): ProviderValidationResult {
        calls.add(apiKey.length.toString())
        return result
    }
}

class FakeTaskJournal : TaskJournal {
    private val records = LinkedHashMap<ActionId, ActionJournalRecord>()

    override suspend fun record(record: ActionJournalRecord) {
        records[record.actionId] = record
    }

    override suspend fun update(
        actionId: ActionId,
        state: JournalState,
        afterSnapshotId: String?,
        detail: String?,
        atUtc: Instant,
    ) {
        val existing = records[actionId] ?: return
        records[actionId] = existing.copy(
            state = state,
            afterSnapshotId = afterSnapshotId ?: existing.afterSnapshotId,
            outcomeDetail = detail ?: existing.outcomeDetail,
            updatedAtUtc = atUtc,
        )
    }

    override suspend fun find(actionId: ActionId): ActionJournalRecord? = records[actionId]

    override suspend fun incomplete(): List<ActionJournalRecord> = records.values.filter {
        it.state == JournalState.DISPATCHING || it.state == JournalState.VERIFYING || it.state == JournalState.OUTCOME_UNCERTAIN
    }

    override suspend fun all(): List<ActionJournalRecord> = records.values.toList()
}

class SimulatedVoiceTransport : VoiceTransport {
    private val channel = Channel<VoiceEvent>(Channel.UNLIMITED)
    override val events: Flow<VoiceEvent> = channel.receiveAsFlow()

    val submittedFrames = mutableListOf<PcmFrame>()
    val submittedContexts = mutableListOf<VoiceContextUpdate>()
    var interruptCalls = 0
    var closeCalls = mutableListOf<Boolean>()
    var connectResult: ConnectionResult = ConnectionResult.Connected("sim-connection", "provider-session-sim")
    var finalUsageSeconds: Long? = null
    var closed = false

    override suspend fun connect(config: VoiceSessionConfig, connectionId: String): ConnectionResult = connectResult

    override suspend fun submitAudio(frame: PcmFrame) {
        submittedFrames.add(frame)
    }

    override suspend fun submitContext(update: VoiceContextUpdate) {
        submittedContexts.add(update)
    }

    override suspend fun interruptOutput() {
        interruptCalls += 1
    }

    override suspend fun close(graceful: Boolean): Long? {
        closeCalls.add(graceful)
        closed = true
        return finalUsageSeconds
    }

    suspend fun emit(event: VoiceEvent) {
        channel.send(event)
    }

    fun closeEvents() {
        channel.close()
    }
}

class ScriptedScreenObserver(
    private val script: MutableList<SnapshotObservation> = mutableListOf(),
) : ScreenObserver {
    val reasons = mutableListOf<String>()

    fun enqueue(observation: SnapshotObservation) {
        script.add(observation)
    }

    override suspend fun capture(reason: String): SnapshotObservation {
        reasons.add(reason)
        return if (script.isNotEmpty()) script.removeAt(0) else SnapshotObservation.Unavailable("No synthetic snapshot is available.")
    }
}

class FakeScreenObserver(var next: SnapshotObservation) : ScreenObserver {
    var calls = 0
    override suspend fun capture(reason: String): SnapshotObservation {
        calls += 1
        return next
    }
}
