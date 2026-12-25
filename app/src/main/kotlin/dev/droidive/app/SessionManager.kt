package dev.droidive.app

import android.Manifest
import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.os.Build
import android.os.SystemClock
import androidx.core.content.ContextCompat
import dev.droidive.core.domain.ActionId
import dev.droidive.core.domain.ActionJournalRecord
import dev.droidive.core.domain.ApiProvider
import dev.droidive.core.domain.ApprovalId
import dev.droidive.core.domain.ApprovalManager
import dev.droidive.core.domain.AudioConfig
import dev.droidive.core.domain.AudioEvent
import dev.droidive.core.domain.ConnectionId
import dev.droidive.core.domain.CredentialStatus
import dev.droidive.core.domain.DelegationId
import dev.droidive.core.domain.DispatchResult
import dev.droidive.core.domain.EligibleTurn
import dev.droidive.core.domain.GenericTool
import dev.droidive.core.domain.IdGenerator
import dev.droidive.core.domain.JournalState
import dev.droidive.core.domain.SessionId
import dev.droidive.core.domain.SessionRecord
import dev.droidive.core.domain.SnapshotObservation
import dev.droidive.core.domain.Speaker
import dev.droidive.core.domain.TaskId
import dev.droidive.core.domain.TaskRevision
import dev.droidive.core.domain.TranscriptTurn
import dev.droidive.core.domain.TurnId
import dev.droidive.core.domain.TurnStatus
import dev.droidive.core.protocol.ConnectionResult
import dev.droidive.core.protocol.PcmFrame
import dev.droidive.core.protocol.VoiceContextUpdate
import dev.droidive.core.protocol.VoiceEvent
import dev.droidive.core.protocol.VoiceSessionConfig
import dev.droidive.feature.conversation.ConversationTurnUi
import dev.droidive.feature.conversation.ConversationUiState
import dev.droidive.runtime.execution.ActionDispatchRequest
import dev.droidive.runtime.execution.ConfirmationExchange
import dev.droidive.runtime.execution.InteractionResponse
import dev.droidive.runtime.execution.TaskConfig
import dev.droidive.runtime.execution.TaskCoordinator
import dev.droidive.runtime.execution.TaskEnvironment
import dev.droidive.runtime.execution.TaskGuard
import dev.droidive.runtime.execution.TaskInteraction
import dev.droidive.runtime.execution.TaskOutcome
import dev.droidive.runtime.execution.TaskRequest
import dev.droidive.runtime.execution.TaskIntentPlanner
import dev.droidive.runtime.execution.UserSpeechReply
import dev.droidive.runtime.memory.FactQuery
import dev.droidive.runtime.openai.OpenAiGptLiveTransport
import dev.droidive.runtime.openai.ProviderConfig
import dev.droidive.runtime.openai.ProviderConfigs
import dev.droidive.runtime.session.DelegationCapability
import dev.droidive.runtime.session.ExecutionResultDelivery
import dev.droidive.runtime.session.ReconnectContextBuilder
import dev.droidive.runtime.session.ReconnectDecision
import dev.droidive.runtime.session.ReconnectPlanner
import dev.droidive.runtime.session.SessionCommand
import dev.droidive.runtime.session.VoiceSessionProcessor
import java.io.File
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

private data class UserTurnInbox(
    val turnId: TurnId,
    val text: String,
    val sequence: Int,
    val atElapsedMs: Long,
)

private data class UiTurn(
    val turnId: String,
    val speaker: String,
    val text: String,
    val status: String,
)

class SessionManager(
    private val container: AppContainer,
    private val context: Context,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val debugFlagEnabled = (context.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0
    private val debugTrace = ArrayDeque<String>()
    private val debugTraceLock = Any()
    private var assistantTurnStartedAtMs = 0L
    private var lastAssistantMediaAtMs = 0L
    private var diagnosticCapturePeak = 0
    private var localSpeechStartedAtMs = 0L
    private var lastProviderInputAtMs = 0L
    private val _state = MutableStateFlow(
        ConversationUiState(
            sessionActive = false,
            phase = "IDLE",
            voiceState = "SILENT",
            taskState = "IDLE",
            audioRoute = "UNKNOWN",
            estimatedCost = "Estimated cost: $0.0000",
            costCompleteness = "PROVISIONAL",
            canStart = false,
            debugFlagEnabled = debugFlagEnabled,
        )
    )
    val state: StateFlow<ConversationUiState> = _state

    var onSessionFinished: (() -> Unit)? = null

    private val lock = Any()
    @Volatile private var running = false
    private var stopRequested: CompletableDeferred<Unit>? = null
    private var sessionId: SessionId? = null
    private var connectionId: ConnectionId? = null
    private var generation = 0L
    @Volatile private var active = false
    @Volatile private var consentCurrent = false
    private var processor: VoiceSessionProcessor? = null
    private var transport: OpenAiGptLiveTransport? = null
    private var currentGuard: TaskGuard? = null
    private var approvals = ApprovalManager()
    private var inbox = Channel<UserTurnInbox>(Channel.UNLIMITED)
    private var userTurnCounter = 0
    private var turnSequence = 0
    private val turnSequenceById = mutableMapOf<String, Int>()
    private var startedAtRealtime = 0L
    private var startedAtInstant: Instant? = null
    private var collectorsStarted = false
    private val collectorJobs = mutableListOf<Job>()
    private var taskJob: Job? = null
    private var reconnectJob: Job? = null
    @Volatile private var reconnecting = false
    private val reconnectPlanner = ReconnectPlanner()
    private val uiTurns = mutableListOf<UiTurn>()
    private val recentTurns = mutableListOf<TranscriptTurn>()
    private val userBuffers = mutableMapOf<String, StringBuilder>()
    private val assistantBuffers = mutableMapOf<String, StringBuilder>()
    private val turnStartElapsed = mutableMapOf<String, Long>()
    private val interruptedAssistantTurns = mutableSetOf<String>()
    private var currentAssistantTurnId: String? = null
    private var voiceConfig = VoiceSessionConfig()
    private var providerConfig: ProviderConfig = ProviderConfigs.forProvider(ApiProvider.OPENAI)
    private var captureFrames = 0L
    private var capturePeakWindow = 0
    private var lastCaptureUiUpdateAt = 0L
    private var outputAudioBytes = 0L
    private var outputPeakWindow = 0
    private var lastOutputUiUpdateAt = 0L

    private val ids = object : IdGenerator {
        override fun next(prefix: String): String = container.idGenerator(prefix)
    }

    fun updateEligibility(canStart: Boolean, blockedReason: String?, accessibilityNotice: String?) {
        _state.update {
            it.copy(
                canStart = canStart,
                startBlockedReason = blockedReason,
                accessibilityNotice = accessibilityNotice,
            )
        }
    }

    fun dismissError() {
        _state.update { it.copy(errorMessage = null) }
    }

    fun startSession() {
        synchronized(lock) {
            if (running) return
            running = true
            stopRequested = CompletableDeferred()
            inbox = Channel(Channel.UNLIMITED)
            userTurnCounter = 0
            turnSequence = 0
            turnSequenceById.clear()
            uiTurns.clear()
            recentTurns.clear()
            userBuffers.clear()
            assistantBuffers.clear()
            interruptedAssistantTurns.clear()
            currentAssistantTurnId = null
            reconnecting = false
            assistantTurnStartedAtMs = 0L
            lastAssistantMediaAtMs = 0L
            diagnosticCapturePeak = 0
            localSpeechStartedAtMs = 0L
            lastProviderInputAtMs = 0L
            collectorsStarted = false
            collectorJobs.clear()
            reconnectPlanner.reset()
            approvals = ApprovalManager()
            synchronized(debugTraceLock) { debugTrace.clear() }
            captureFrames = 0L
            capturePeakWindow = 0
            lastCaptureUiUpdateAt = 0L
            outputAudioBytes = 0L
            outputPeakWindow = 0
            lastOutputUiUpdateAt = 0L
            _state.update {
                it.copy(
                    sessionActive = true,
                    phase = "CHECKING",
                    voiceState = "SILENT",
                    taskState = "IDLE",
                    pendingPrompt = null,
                    statusMessage = null,
                    errorMessage = null,
                    transcript = emptyList(),
                    inputFrames = 0L,
                    inputLevel = 0,
                    outputAudioBytes = 0L,
                    outputAudioLevel = 0,
                    activity = emptyList(),
                )
            }
        }
        scope.launch { runSessionLifecycle() }
    }

    fun requestStop() {
        if (!running) return
        _state.update { it.copy(phase = "STOPPING", pendingPrompt = null) }
        // Stop microphone capture first; provider closure must never keep the microphone active.
        scope.launch { container.audioEngine.stop() }
        val stop = stopRequested
        if (stop != null && !stop.isCompleted) stop.complete(Unit)
    }

    suspend fun stopAndAwait(timeoutMs: Long = 2_500L): Boolean {
        if (!running) return true
        requestStop()
        val deadline = SystemClock.elapsedRealtime() + timeoutMs
        while (running && SystemClock.elapsedRealtime() < deadline) {
            delay(20)
        }
        return !running
    }

    suspend fun flagAndStop(): String? {
        appendActivity("FLAG pressed")
        if (running) {
            requestStop()
            stopAndAwait(4_000L)
            val deadline = SystemClock.elapsedRealtime() + 2_000L
            while (_state.value.sessionActive && SystemClock.elapsedRealtime() < deadline) {
                delay(20)
            }
        }
        val path = writeFlagReport()
        val message = if (path != null) "FLAG saved: $path" else "FLAG report could not be written."
        _state.update { it.copy(statusMessage = message) }
        return path
    }

    private suspend fun writeFlagReport(): String? {
        return try {
            val dir = File(context.filesDir, "debug_flags").apply { mkdirs() }
            val stamp = DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss")
                .withZone(ZoneId.systemDefault())
                .format(Instant.now())
            val state = _state.value
            val credential = container.credentialVault.view()
            val journal = runCatching { container.taskJournal.all() }.getOrDefault(emptyList())
            val report = buildString {
                appendLine("DroiDive debug flag report")
                appendLine("capturedAtUtc=${Instant.now()}")
                appendLine("debuggable=$debugFlagEnabled")
                appendLine("sessionActive=${state.sessionActive}")
                appendLine("phase=${state.phase}")
                appendLine("voiceState=${state.voiceState}")
                appendLine("taskState=${state.taskState}")
                appendLine("audioRoute=${state.audioRoute}")
                appendLine("estimatedCost=${state.estimatedCost}")
                appendLine("costCompleteness=${state.costCompleteness}")
                appendLine("statusMessage=${state.statusMessage}")
                appendLine("errorMessage=${state.errorMessage}")
                appendLine("startBlockedReason=${state.startBlockedReason}")
                appendLine("accessibilityNotice=${state.accessibilityNotice}")
                appendLine("inputFrames=${state.inputFrames}")
                appendLine("inputLevel=${state.inputLevel}")
                appendLine("outputAudioBytes=${state.outputAudioBytes}")
                appendLine("outputAudioLevel=${state.outputAudioLevel}")
                appendLine("credentialStatus=${credential.status}")
                appendLine("credentialProvider=${credential.provider}")
                appendLine("credentialFailureCategory=${credential.failureCategory}")
                appendLine("accessibilityConnected=${container.accessibilityConnected()}")
                appendLine("activeProvider=${providerConfig.usageProvider}")
                appendLine("pricingVersion=${providerConfig.pricingVersion}")
                appendLine("voiceEndpoint=${providerConfig.voiceEndpoint}")
                appendLine("voiceModel=${providerConfig.voiceModel}")
                appendLine("executionModel=${providerConfig.executionModel}")
                appendLine("memoryModel=${providerConfig.memoryModel}")
                appendLine("--- transcript ---")
                state.transcript.forEach { turn ->
                    appendLine("${turn.speaker}|${turn.status}|${turn.text.replace('\n', ' ')}")
                }
                appendLine("--- activity ---")
                state.activity.forEach { appendLine(it) }
                appendLine("--- diagnostics ---")
                synchronized(debugTraceLock) {
                    if (debugTrace.isEmpty()) appendLine("(none)") else debugTrace.forEach { appendLine(it) }
                }
                appendLine("--- action journal ---")
                if (journal.isEmpty()) {
                    appendLine("(none)")
                } else {
                    journal.takeLast(40).forEach { record ->
                        appendLine(
                            "${record.createdAtUtc} action=${record.actionId.value} task=${record.taskId.value} " +
                                "rev=${record.revision.value} tool=${record.tool.wire} state=${record.state} " +
                                "before=${record.beforeSnapshotId ?: "-"} after=${record.afterSnapshotId ?: "-"} " +
                                "detail=${record.outcomeDetail?.replace('\n', ' ')?.take(160) ?: "-"}"
                        )
                    }
                }
            }
            val file = File(dir, "flag-$stamp.txt")
            file.writeText(report)
            File(dir, "latest.txt").writeText(report)
            file.absolutePath
        } catch (_: Exception) {
            null
        }
    }

    private suspend fun runSessionLifecycle() {
        var created = false
        try {
            if (!checkGates()) return
            initSession()
            created = true
            val result = try {
                transport?.connect(voiceConfig, connectionId!!.value)
            } catch (_: Exception) {
                null
            }
            when (result) {
                is ConnectionResult.Connected -> {
                    activateSession(reconnect = false)
                    stopRequested?.await()
                }
                is ConnectionResult.Failure -> {
                    if (result.retryable) {
                        _state.update {
                            it.copy(phase = "RECONNECTING", statusMessage = result.sanitizedMessage)
                        }
                        reconnectJob = scope.launch { reconnectLoop(result.sanitizedMessage) }
                        stopRequested?.await()
                    } else {
                        failSession(result.sanitizedMessage)
                    }
                }
                null -> failSession("The voice provider connection could not be established.")
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            _state.update { it.copy(errorMessage = "The session stopped because of an unexpected error.") }
        } finally {
            cleanup(created)
        }
    }

    private suspend fun checkGates(): Boolean {
        val notice = container.consentRepository.current()
        if (!notice.isCurrent) {
            failSession("Accept the current notice before starting a conversation.")
            return false
        }
        val credential = container.credentialVault.view()
        if (credential.status == CredentialStatus.NOT_CONFIGURED) {
            failSession("Save a personal API key in Setup first.")
            return false
        }
        if (credential.status == CredentialStatus.REJECTED) {
            failSession("The saved API key was rejected. Replace it in Setup.")
            return false
        }
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            failSession("Microphone permission is required.")
            return false
        }
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            failSession("Notification permission is required for visible background operation.")
            return false
        }
        return true
    }

    private suspend fun initSession() {
        consentCurrent = true
        val id = SessionId(container.idGenerator("session"))
        sessionId = id
        generation += 1
        connectionId = ConnectionId(container.idGenerator("connection"))
        startedAtRealtime = SystemClock.elapsedRealtime()
        startedAtInstant = Instant.now()
        val credential = container.credentialVault.view()
        providerConfig = ProviderConfigs.forProvider(credential.provider)
        voiceConfig = VoiceSessionConfig(model = providerConfig.voiceModel)
        val capability = if (container.accessibilityConnected()) DelegationCapability.EXECUTION else DelegationCapability.NONE
        processor = VoiceSessionProcessor(
            sessionId = id,
            initialConnectionId = connectionId!!,
            generation = generation,
            config = voiceConfig,
            capability = capability,
            provider = providerConfig.usageProvider,
            usageModel = providerConfig.voicePricingModel,
            pricingVersion = providerConfig.pricingVersion,
        )
        transport = OpenAiGptLiveTransport(
            credentialProvider = { container.credentialVault.load() },
            endpoint = providerConfig.voiceEndpoint,
            diagnosticRecorder = { line -> appendDiagnostic("voice", line) },
        )
        container.usageManager.ensureLoaded()
        refreshCostState()
        container.historyRepository.saveSession(
            SessionRecord(
                sessionId = id,
                startedAtUtc = startedAtInstant!!,
                startZoneId = ZoneId.systemDefault().id,
                status = "INCOMPLETE",
                voiceModel = providerConfig.voicePricingModel,
                executionModel = providerConfig.executionModel,
                transport = "gpt-live-websocket",
                costCompleteness = container.usageManager.summary.value.completeness.name,
            )
        )
        _state.update {
            it.copy(
                sessionActive = true,
                phase = "CONNECTING",
                voiceState = "SILENT",
                taskState = "IDLE",
                canStart = false,
                startBlockedReason = null,
                accessibilityNotice = if (capability == DelegationCapability.NONE) {
                    "Accessibility is not enabled. You can still talk to DroiDive, but it cannot observe or act in other applications."
                } else null,
            )
        }
        appendActivity("Connecting to ${providerConfig.usageProvider} voice provider")
        appendActivity("Screen access capability: ${capability.name}")
    }

    private suspend fun activateSession(reconnect: Boolean) {
        if (!running || stopRequested?.isCompleted == true) return
        active = true
        reconnecting = false
        assistantTurnStartedAtMs = 0L
        lastAssistantMediaAtMs = 0L
        diagnosticsCaptureReset()
        reconnectPlanner.reset()
        _state.update {
            it.copy(
                sessionActive = true,
                phase = "ACTIVE",
                voiceState = "LISTENING",
                taskState = "IDLE",
                statusMessage = if (reconnect) "Connection restored." else null,
            )
        }
        if (!collectorsStarted) {
            collectorJobs += scope.launch { collectTransportEvents() }
            collectorJobs += scope.launch { collectCaptureAudio() }
            collectorJobs += scope.launch { collectAudioEvents() }
            collectorJobs += scope.launch { diagnosticsMonitorLoop() }
            collectorsStarted = true
        }
        container.audioEngine.start(AudioConfig())
        _state.update { it.copy(audioRoute = container.audioEngine.route.value.name) }
        if (reconnect) {
            transport?.submitContext(
                ReconnectContextBuilder.build(
                    finalizedTurns = recentTurns.toList(),
                    pendingTaskSummary = null,
                    verifiedResults = recentTurns.filter { it.speaker == Speaker.ASSISTANT }.takeLast(2).map { it.text },
                )
            )
        }
        appendActivity(if (reconnect) "Connection restored" else "Provider session active")
    }

    private suspend fun collectTransportEvents() {
        val currentTransport = transport ?: return
        currentTransport.events.collect { event ->
            if (!running) return@collect
            try {
                handleVoiceEvent(event)
            } catch (error: Exception) {
                appendActivity("Event processing error: ${error::class.simpleName}")
                _state.update { it.copy(statusMessage = "A conversation event could not be processed safely.") }
            }
        }
    }

    private suspend fun collectCaptureAudio() {
        container.audioEngine.capture.collect { chunk ->
            if (!active) return@collect
            transport?.submitAudio(PcmFrame(chunk.bytes, chunk.sampleRateHz, chunk.sequence))
            captureFrames += 1
            val peak = pcmPeak(chunk.bytes)
            capturePeakWindow = maxOf(capturePeakWindow, peak)
            diagnosticCapturePeak = maxOf(diagnosticCapturePeak, peak)
            val now = SystemClock.elapsedRealtime()
            if (now - lastCaptureUiUpdateAt >= 250L) {
                val level = levelPercent(capturePeakWindow)
                capturePeakWindow = 0
                lastCaptureUiUpdateAt = now
                _state.update { it.copy(inputFrames = captureFrames, inputLevel = level) }
            }
        }
    }

    private suspend fun collectAudioEvents() {
        container.audioEngine.events.collect { event ->
            if (!running) return@collect
            handleAudioEvent(event)
        }
    }

    private suspend fun handleAudioEvent(event: AudioEvent) {
        when (event) {
            is AudioEvent.RouteChanged -> {
                _state.update { it.copy(audioRoute = event.route.name) }
                appendActivity("Audio route: ${event.route.name}")
            }
            is AudioEvent.FocusLost -> {
                if (event.permanent) {
                    appendActivity("Audio focus permanently lost")
                    failSession("Audio focus was permanently lost.")
                    requestStop()
                } else {
                    appendActivity("Audio focus temporarily interrupted")
                    _state.update { it.copy(statusMessage = "Audio was temporarily interrupted.") }
                }
            }
            AudioEvent.CaptureSilenced -> {
                appendActivity("Microphone capture silenced by system")
                _state.update {
                    it.copy(statusMessage = "Microphone capture is temporarily silenced by the system.")
                }
            }
            is AudioEvent.CaptureError -> {
                appendActivity("Audio capture error: ${event.sanitizedCategory}")
                failSession("Audio capture is unavailable (${event.sanitizedCategory}).")
                requestStop()
            }
            is AudioEvent.PlaybackExpired -> appendDiagnostic("audio", "playback expired=${event.expiredMs}ms")
            AudioEvent.PlaybackUnderrun -> appendDiagnostic("audio", "playback underrun")
            AudioEvent.SpeechOnset -> Unit
        }
    }

    private suspend fun handleVoiceEvent(event: VoiceEvent) {
        if (connectionId != null && event.connectionId != connectionId?.value) return
        // Transcript bookkeeping is independent from provider wire formats.
        when (event) {
            is VoiceEvent.UserSpeechStarted -> {
                appendActivity("User speech detected")
                lastProviderInputAtMs = SystemClock.elapsedRealtime()
                localSpeechStartedAtMs = 0L
                startTurnBuffer(event.turnId, Speaker.USER)
                currentAssistantTurnId?.let { assistantTurnId ->
                    if (interruptedAssistantTurns.add(assistantTurnId)) {
                        val text = assistantBuffers[assistantTurnId]?.toString().orEmpty()
                        if (text.isNotEmpty()) {
                            upsertTurnForUi(assistantTurnId, Speaker.ASSISTANT, text, TurnStatus.INTERRUPTED)
                        }
                    }
                }
            }
            is VoiceEvent.UserTextDelta -> {
                lastProviderInputAtMs = SystemClock.elapsedRealtime()
                val key = event.turnId.value
                userBuffers.getOrPut(key) { StringBuilder() }.append(event.text)
                upsertTurnForUi(key, Speaker.USER, userBuffers[key]?.toString().orEmpty(), TurnStatus.PARTIAL)
            }
            is VoiceEvent.UserTurnComplete -> {
                lastProviderInputAtMs = SystemClock.elapsedRealtime()
                val key = event.turnId.value
                val text = userBuffers.remove(key)?.toString().orEmpty()
                if (text.isNotBlank()) {
                    upsertTurnForUi(key, Speaker.USER, text, TurnStatus.FINALIZED, providerFinalized = event.finalized)
                }
                appendActivity("User turn finalized: ${text.take(80)}")
            }
            is VoiceEvent.AssistantOutputStarted -> {
                appendActivity("Assistant responding")
                currentAssistantTurnId = event.turnId.value
                val now = SystemClock.elapsedRealtime()
                assistantTurnStartedAtMs = now
                lastAssistantMediaAtMs = now
                startTurnBuffer(event.turnId, Speaker.ASSISTANT)
            }
            is VoiceEvent.AssistantAudioDelta -> {
                if (outputAudioBytes == 0L) appendActivity("Assistant audio stream started")
                outputAudioBytes += event.pcm.size.toLong()
                outputPeakWindow = maxOf(outputPeakWindow, pcmPeak(event.pcm))
                val now = SystemClock.elapsedRealtime()
                lastAssistantMediaAtMs = now
                if (now - lastOutputUiUpdateAt >= 250L) {
                    val level = levelPercent(outputPeakWindow)
                    outputPeakWindow = 0
                    lastOutputUiUpdateAt = now
                    _state.update { it.copy(outputAudioBytes = outputAudioBytes, outputAudioLevel = level) }
                }
            }
            is VoiceEvent.AssistantTextDelta -> {
                val key = event.turnId.value
                if (key in interruptedAssistantTurns) return
                lastAssistantMediaAtMs = SystemClock.elapsedRealtime()
                assistantBuffers.getOrPut(key) { StringBuilder() }.append(event.text)
                upsertTurnForUi(key, Speaker.ASSISTANT, assistantBuffers[key]?.toString().orEmpty(), TurnStatus.PARTIAL)
            }
            is VoiceEvent.AssistantTurnComplete -> {
                val key = event.turnId.value
                if (key in interruptedAssistantTurns) {
                    if (currentAssistantTurnId == key) {
                        currentAssistantTurnId = null
                        assistantTurnStartedAtMs = 0L
                        lastAssistantMediaAtMs = 0L
                    }
                    return
                }
                if (currentAssistantTurnId == key || currentAssistantTurnId == null) {
                    currentAssistantTurnId = null
                    assistantTurnStartedAtMs = 0L
                    lastAssistantMediaAtMs = 0L
                }
                val text = assistantBuffers.remove(key)?.toString().orEmpty()
                if (text.isNotBlank()) {
                    upsertTurnForUi(key, Speaker.ASSISTANT, text, TurnStatus.FINALIZED)
                }
            }
            is VoiceEvent.SessionClosed -> {
                appendActivity("Provider closed the session")
                if (event.graceful && !stopRequested.isCompletedOrNull()) {
                    scheduleReconnect("The voice connection closed unexpectedly.")
                }
            }
            is VoiceEvent.DelegationRequested -> appendActivity("Delegation received: ${event.delegationId}")
            is VoiceEvent.Commentary -> appendActivity("Commentary: ${event.text.take(80)}")
            is VoiceEvent.ProviderError -> appendActivity("Provider error: ${event.category}")
            else -> Unit
        }
        val commands = processor?.onVoiceEvent(event) ?: emptyList()
        handleCommands(commands)
    }

    private fun CompletableDeferred<Unit>?.isCompletedOrNull(): Boolean = this != null && this.isCompleted

    private suspend fun handleCommands(commands: List<SessionCommand>) {
        for (command in commands) {
            when (command) {
                SessionCommand.FlushPlayback -> container.audioEngine.interruptPlayback()
                SessionCommand.InterruptProviderOutput -> transport?.interruptOutput()
                SessionCommand.InvalidateApprovals -> {
                    approvals.revoke("User speech interrupted pending confirmation.")
                }
                is SessionCommand.PlayAudio -> container.audioEngine.submitPlayback(command.pcm)
                SessionCommand.InhibitDispatch, SessionCommand.ClearDispatchInhibition -> Unit
                is SessionCommand.UserTurnFinalized -> {
                    userTurnCounter += 1
                    inbox.trySend(UserTurnInbox(command.turnId, command.text, userTurnCounter, SystemClock.elapsedRealtime()))
                }
                SessionCommand.StopSession -> {
                    deliverClientText("Stopped. Capture and playback are ending.", "stopped")
                    requestStop()
                }
                SessionCommand.CancelTask -> {
                    currentGuard?.cancel()
                    approvals.revoke("Task cancelled by user.")
                    _state.update { it.copy(taskState = "CANCELLED") }
                }
                is SessionCommand.StartTask -> startTask(command)
                is SessionCommand.InspectScreen -> {
                    appendActivity("Read-only screen inspection requested")
                    handleReadOnlyInspection()
                }
                is SessionCommand.ReplyToUser -> {
                    appendActivity("Assistant note: ${command.text.take(80)}")
                    deliverClientText(command.text, command.kind)
                }
                is SessionCommand.RecordUsage -> {
                    scope.launch {
                        container.usageManager.record(command.observation)
                        refreshCostState()
                    }
                }
                is SessionCommand.ScheduleReconnect -> scheduleReconnect("Connection interrupted.")
                is SessionCommand.CloseSession -> {
                    failSession("The voice session was closed: ${command.reason}.")
                    requestStop()
                }
            }
        }
    }

    private suspend fun startTurnBuffer(turnId: TurnId, speaker: Speaker) {
        val key = turnId.value
        turnStartElapsed[key] = elapsedSinceStart()
        if (speaker == Speaker.USER) userBuffers[key] = StringBuilder()
        else assistantBuffers[key] = StringBuilder()
    }

    private suspend fun upsertTurnForUi(
        turnId: String,
        speaker: Speaker,
        text: String,
        status: TurnStatus,
        providerFinalized: Boolean = false,
    ) {
        val session = sessionId ?: return
        val sequence = turnSequenceById.getOrPut(turnId) { turnSequence += 1; turnSequence }
        val start = turnStartElapsed.getOrPut(turnId) { elapsedSinceStart() }
        val turn = TranscriptTurn(
            turnId = TurnId(turnId),
            sessionId = session,
            speaker = speaker,
            text = text,
            sequence = sequence,
            startElapsedMs = start,
            endElapsedMs = if (status == TurnStatus.FINALIZED) elapsedSinceStart() else null,
            status = status,
            providerFinalized = providerFinalized,
            interruptionMarker = status == TurnStatus.INTERRUPTED,
        )
        // UI update
        val existing = uiTurns.indexOfFirst { it.turnId == turnId }
        val uiTurn = UiTurn(turnId, speaker.name, text, status.name)
        if (existing >= 0) uiTurns[existing] = uiTurn else uiTurns.add(uiTurn)
        uiTurns.sortBy { turnSequenceById[it.turnId] ?: Int.MAX_VALUE }
        publishTurns()
        container.historyRepository.appendTurn(turn)
        recentTurns.removeAll { it.turnId == turn.turnId }
        recentTurns.add(turn)
        while (recentTurns.size > 30) recentTurns.removeAt(0)
    }

    private suspend fun appendLocalTurn(text: String) {
        val session = sessionId ?: return
        val id = TurnId(container.idGenerator("local"))
        turnSequence += 1
        turnSequenceById[id.value] = turnSequence
        val elapsed = elapsedSinceStart()
        val turn = TranscriptTurn(
            turnId = id,
            sessionId = session,
            speaker = Speaker.ASSISTANT,
            text = text,
            sequence = turnSequence,
            startElapsedMs = elapsed,
            endElapsedMs = elapsed,
            status = TurnStatus.FINALIZED,
            providerFinalized = false,
        )
        uiTurns.add(UiTurn(id.value, Speaker.ASSISTANT.name, text, TurnStatus.FINALIZED.name))
        publishTurns()
        container.historyRepository.appendTurn(turn)
        recentTurns.add(turn)
        while (recentTurns.size > 30) recentTurns.removeAt(0)
    }

    private fun publishTurns() {
        val list = uiTurns.map { ConversationTurnUi(it.speaker, it.text, it.status) }
        _state.update { it.copy(transcript = list) }
    }

    private suspend fun deliverClientText(text: String, kind: String) {
        if (text.isBlank()) return
        appendLocalTurn(text)
        _state.update {
            it.copy(
                statusMessage = text,
                taskState = when (kind) {
                    "cancelled" -> "CANCELLED"
                    "uncertain" -> "UNCERTAIN"
                    "failure", "prohibited", "stopped" -> "FAILED"
                    "deferred" -> "DEFERRED"
                    else -> it.taskState
                },
            )
        }
        try {
            transport?.submitContext(VoiceContextUpdate(verifiedResults = listOf(text)))
        } catch (_: Exception) {
            // The local transcript and UI still record the outcome.
        }
    }

    private suspend fun handleReadOnlyInspection() {
        val observation = captureWithDiagnostics("Read-only screen inspection.")
        val summary = when (observation) {
            is SnapshotObservation.Unavailable -> "I can't inspect the screen right now: ${observation.reason}"
            is SnapshotObservation.Available -> {
                val items = observation.nodes.mapNotNull { node ->
                    node.label?.takeIf { it.isNotBlank() } ?: node.text?.takeIf { it.isNotBlank() }
                }.distinct().take(8)
                if (items.isEmpty()) "The current screen does not expose readable accessible content."
                else "The sanitized screen snapshot shows: " + items.joinToString("; ") + "."
            }
        }
        deliverClientText(summary, "inspection")
    }

    private suspend fun scheduleReconnect(reason: String) {
        if (reconnecting || !running || stopRequested?.isCompleted == true) return
        reconnecting = true
        appendActivity("Reconnecting: ${reason.take(80)}")
        active = false
        approvals.revoke("Connection lost.")
        currentGuard?.cancel()
        _state.update {
            it.copy(
                phase = "RECONNECTING",
                voiceState = "SILENT",
                taskState = if (it.taskState == "AWAITING_APPROVAL" || it.taskState == "DISPATCHING") "CANCELLED" else it.taskState,
                pendingPrompt = null,
                statusMessage = "$reason Reconnecting…",
            )
        }
        scope.launch { container.audioEngine.stop() }
        if (reconnectJob?.isActive != true) {
            reconnectJob = scope.launch { reconnectLoop(reason) }
        }
    }

    private suspend fun reconnectLoop(reason: String) {
        var lastMessage = reason
        while (running && stopRequested?.isCompleted != true) {
            when (val decision = reconnectPlanner.onConnectionLost(SystemClock.elapsedRealtime())) {
                is ReconnectDecision.Fatal -> {
                    failSession("The connection could not be recovered safely.")
                    requestStop()
                    return
                }
                is ReconnectDecision.Exhausted -> {
                    failSession("Connection recovery failed. The session will stop and history is preserved.")
                    requestStop()
                    return
                }
                is ReconnectDecision.Retry -> {
                    delay(decision.delayMs)
                    if (stopRequested?.isCompleted == true) return
                    val newConnection = ConnectionId(container.idGenerator("connection"))
                    val result = try {
                        transport?.connect(voiceConfig, newConnection.value)
                    } catch (_: Exception) {
                        null
                    }
                    when (result) {
                        is ConnectionResult.Connected -> {
                            connectionId = newConnection
                            processor?.onReconnected(newConnection)
                            activateSession(reconnect = true)
                            return
                        }
                        is ConnectionResult.Failure -> {
                            lastMessage = result.sanitizedMessage
                            if (!result.retryable) {
                                failSession(lastMessage)
                                requestStop()
                                return
                            }
                        }
                        null -> lastMessage = "The connection attempt failed."
                    }
                }
            }
        }
    }

    private suspend fun startTask(command: SessionCommand.StartTask) {
        taskJob?.cancel()
        currentGuard?.cancel()
        approvals.revoke("A new task started.")
        val goal = command.goal.ifBlank { processor?.lastFinalUserUtterance().orEmpty() }
        appendActivity("Task requested: ${goal.ifBlank { "<blank>" }.take(80)}")
        if (goal.isBlank()) {
            deliverClientText("What would you like me to do?", "clarification")
            return
        }
        val revision = TaskRevision(command.revision.value)
        val guard = TaskGuard(revision)
        currentGuard = guard
        val taskScopeModel = TaskIntentPlanner.scopeFor(goal)
        val memories = try {
            if (container.settingsStore.isMemoryEnabled()) {
                container.memoryManager.retrieve(FactQuery(goal = goal, nowUtc = Instant.now()))
                    .map { "${it.fact.predicate.replace('_', ' ')}: ${it.fact.value} (${it.provenanceLabel})" }
            } else emptyList()
        } catch (_: Exception) {
            emptyList()
        }
        val request = TaskRequest(
            taskId = TaskId(container.idGenerator("task")),
            revision = revision,
            goal = goal,
            scope = taskScopeModel,
            advisoryMemories = memories,
        )
        appendDiagnostic(
            "task",
            "requested task=${request.taskId.value} rev=${revision.value} goal=${goal.take(160)} " +
                "allowed=${taskScopeModel.allowedEffects.joinToString(",")} " +
                "recipient=${taskScopeModel.intendedRecipient?.take(80) ?: "-"} " +
                "contentChars=${taskScopeModel.intendedContent?.length ?: 0} memories=${memories.size}",
        )
        _state.update { it.copy(taskState = "OBSERVING") }
        val interaction = SessionTaskInteraction()
        val agent = container.createExecutionAgent(
            sessionId = sessionId!!,
            connectionId = connectionId!!,
            provider = providerConfig.provider,
            diagnosticRecorder = { line -> appendDiagnostic("exec", line) },
            usageRecorder = { observation ->
                container.usageManager.record(observation)
                refreshCostState()
            },
        )
        val coordinator = TaskCoordinator(
            environment = createTaskEnvironment(),
            agent = agent,
            interaction = interaction,
            approvals = approvals,
            idGenerator = ids,
            config = TaskConfig(),
        )
        taskJob = scope.launch {
            val outcome = try {
                coordinator.run(request, guard)
            } catch (_: CancellationException) {
                return@launch
            } catch (_: Exception) {
                TaskOutcome.Failed("The task stopped because of an unexpected error.")
            }
            handleTaskOutcome(command.delegationId, command.revision, outcome)
        }
    }

    private suspend fun handleTaskOutcome(
        delegationId: DelegationId,
        revision: TaskRevision,
        outcome: TaskOutcome,
    ) {
        val summary = when (outcome) {
            is TaskOutcome.Succeeded -> outcome.summary
            is TaskOutcome.Failed -> outcome.reason
            is TaskOutcome.Cancelled -> outcome.summary
            is TaskOutcome.Deferred -> outcome.reason
            is TaskOutcome.Uncertain -> outcome.summary
        }
        val process = processor
        val commands = process?.onExecutionResult(
            ExecutionResultDelivery(
                delegationId = delegationId,
                revision = revision,
                spokenSummary = summary,
                verified = outcome is TaskOutcome.Succeeded,
                uncertain = outcome is TaskOutcome.Uncertain,
            )
        ) ?: emptyList()
        if (commands.isNotEmpty()) {
            handleCommands(commands)
        } else {
            deliverClientText(
                summary,
                when (outcome) {
                    is TaskOutcome.Cancelled -> "cancelled"
                    is TaskOutcome.Uncertain -> "uncertain"
                    is TaskOutcome.Failed -> "failure"
                    is TaskOutcome.Deferred -> "deferred"
                    is TaskOutcome.Succeeded -> "task_result"
                },
            )
        }
        val taskState = when (outcome) {
            is TaskOutcome.Succeeded -> "SUCCEEDED"
            is TaskOutcome.Failed -> "FAILED"
            is TaskOutcome.Cancelled -> "CANCELLED"
            is TaskOutcome.Deferred -> "DEFERRED"
            is TaskOutcome.Uncertain -> "UNCERTAIN"
        }
        appendActivity("Task outcome: $taskState (${summary.take(100)})")
        _state.update { it.copy(taskState = taskState) }
    }

    private fun createTaskEnvironment(): TaskEnvironment = object : TaskEnvironment {
        override suspend fun capture(reason: String): SnapshotObservation = captureWithDiagnostics(reason)

        override suspend fun dispatch(request: ActionDispatchRequest): DispatchResult {
            appendDiagnostic(
                "dispatch",
                "action=${request.actionId.value} tool=${request.proposal.tool.wire} " +
                    "args=${summarizeProposalArguments(request)} snapshot=${request.snapshot.snapshotId.value} " +
                    "target=${request.target?.ref ?: request.nodeRef ?: "-"}"
            )
            val result = container.actionExecutor.dispatch(request)
            val summary = when (result) {
                is DispatchResult.Attempted ->
                    "Attempted apiAccepted=${result.apiAccepted} detail=${result.sanitizedDetail?.take(160) ?: "-"}"
                is DispatchResult.Rejected -> "Rejected reason=${result.reason.take(160)}"
                is DispatchResult.NotAttempted -> "NotAttempted reason=${result.reason.take(160)}"
            }
            appendDiagnostic("dispatch", "action=${request.actionId.value} result=$summary")
            return result
        }

        override suspend fun settle(ms: Long) {
            delay(ms)
        }

        override fun sessionActive(): Boolean = active && running

        override fun sessionGeneration(): Long = generation

        override fun consentCurrent(): Boolean = consentCurrent

        override fun accessibilityEnabled(): Boolean = container.accessibilityConnected()

        override fun deviceLocked(): Boolean = container.isDeviceLocked()

        override fun speechInhibitsDispatch(): Boolean = processor?.dispatchInhibited ?: false

        override fun nowMs(): Long = SystemClock.elapsedRealtime()

        override fun nowUtc(): Instant = Instant.now()

        override suspend fun recordJournal(record: ActionJournalRecord) {
            container.taskJournal.record(record)
        }

        override suspend fun updateJournal(
            actionId: ActionId,
            state: JournalState,
            afterSnapshotId: String?,
            detail: String?,
        ) {
            container.taskJournal.update(actionId, state, afterSnapshotId, detail, Instant.now())
            appendDiagnostic(
                "journal",
                "action=${actionId.value} state=$state after=${afterSnapshotId ?: "-"} detail=${detail?.take(160) ?: "-"}",
            )
        }

        override suspend fun unresolvedActions(): List<ActionJournalRecord> = container.taskJournal.incomplete()
    }

    private suspend fun refreshCostState() {
        val summary = container.usageManager.summary.value
        _state.update { it.copy(estimatedCost = summary.displayText(), costCompleteness = summary.completeness.name) }
    }

    private fun failSession(message: String) {
        appendActivity("Session error: ${message.take(100)}")
        _state.update { it.copy(errorMessage = message, statusMessage = message) }
    }

    private fun elapsedSinceStart(): Long = (SystemClock.elapsedRealtime() - startedAtRealtime).coerceAtLeast(0)

    private fun appendActivity(label: String) {
        if (label.isBlank()) return
        val totalSeconds = if (startedAtRealtime > 0L) elapsedSinceStart() / 1_000 else 0L
        val stamp = "${(totalSeconds / 60).toString().padStart(2, '0')}:${(totalSeconds % 60).toString().padStart(2, '0')}"
        val entry = "$stamp  ${label.take(140)}"
        _state.update { it.copy(activity = (listOf(entry) + it.activity).take(100)) }
    }

    private suspend fun captureWithDiagnostics(reason: String): SnapshotObservation {
        val observation = container.screenCollector.capture(reason)
        val filtered = if (observation is SnapshotObservation.Available && observation.appPackage == context.packageName) {
            SnapshotObservation.Unavailable("The foreground window belongs to DroiDive; leave DroiDive to observe another application.")
        } else {
            observation
        }
        recordSnapshotDiagnostic(reason, filtered)
        return filtered
    }

    private fun recordSnapshotDiagnostic(reason: String, observation: SnapshotObservation) {
        when (observation) {
            is SnapshotObservation.Unavailable -> appendDiagnostic(
                "snapshot",
                "reason=${reason.take(100)} unavailable=${observation.reason.take(200)}",
            )
            is SnapshotObservation.Available -> {
                appendDiagnostic(
                    "snapshot",
                    "reason=${reason.take(100)} id=${observation.snapshotId.value} app=${observation.appPackage} " +
                        "window=${observation.windowId} gen=${observation.generation} complete=${observation.complete} " +
                        "nodes=${observation.nodes.size} fp=${observation.screenFingerprint.take(24)}",
                )
                val limit = 60
                observation.nodes.take(limit).forEach { node ->
                    val label = node.label?.replace('\n', ' ')?.take(100).orEmpty()
                    val text = node.text?.replace('\n', ' ')?.take(100).orEmpty()
                    appendDiagnostic(
                        "node",
                        "  ${node.ref} role=${node.role} label=\"$label\" text=\"$text\" " +
                            "editable=${node.editable} enabled=${node.enabled} actions=${node.actions.joinToString(",")}",
                    )
                }
                if (observation.nodes.size > limit) {
                    appendDiagnostic("node", "  ... ${observation.nodes.size - limit} more nodes omitted")
                }
            }
        }
    }

    private fun summarizeProposalArguments(request: ActionDispatchRequest): String {
        val arguments = request.proposal.arguments
        val parts = mutableListOf<String>()
        arguments.nodeRef?.let { parts += "nodeRef=$it" }
        arguments.text?.let { parts += "text=<${it.length} chars>" }
        arguments.mode?.let { parts += "mode=$it" }
        arguments.direction?.let { parts += "direction=$it" }
        arguments.appLabel?.let { parts += "appLabel=${it.take(60)}" }
        arguments.query?.let { parts += "query=${it.take(60)}" }
        arguments.reason?.let { parts += "reason=${it.take(100)}" }
        arguments.question?.let { parts += "question=${it.take(100)}" }
        arguments.actionId?.let { parts += "actionId=$it" }
        return parts.joinToString(" ").ifBlank { "{}" }
    }

    private fun appendDiagnostic(category: String, detail: String) {
        if (!debugFlagEnabled || detail.isBlank()) return
        val totalSeconds = if (startedAtRealtime > 0L) elapsedSinceStart() / 1_000 else 0L
        val stamp = "${(totalSeconds / 60).toString().padStart(2, '0')}:${(totalSeconds % 60).toString().padStart(2, '0')}"
        val line = "$stamp  [${category.take(16)}] ${detail.replace('\n', ' ').take(700)}"
        synchronized(debugTraceLock) {
            debugTrace.addLast(line)
            while (debugTrace.size > 400) debugTrace.removeFirst()
        }
    }

    private fun diagnosticsCaptureReset() {
        diagnosticCapturePeak = 0
        localSpeechStartedAtMs = 0L
        lastProviderInputAtMs = 0L
    }

    private suspend fun diagnosticsMonitorLoop() {
        while (running) {
            delay(2_000)
            if (!running) break
            val now = SystemClock.elapsedRealtime()
            val peak = diagnosticCapturePeak
            diagnosticCapturePeak = 0
            val peakLevel = levelPercent(peak)
            val state = _state.value
            appendDiagnostic(
                "heartbeat",
                "frames=$captureFrames peak=$peakLevel% route=${container.audioEngine.route.value.name} " +
                    "phase=${state.phase} voice=${state.voiceState} task=${state.taskState} " +
                    "send=${transport?.audioSendStats() ?: "-"}",
            )
            if (peakLevel >= 10) {
                if (localSpeechStartedAtMs == 0L) localSpeechStartedAtMs = now
            } else if (peakLevel < 4) {
                localSpeechStartedAtMs = 0L
            }
            val turnId = currentAssistantTurnId
            val taskRunning = taskJob?.isActive == true
            if (reconnecting || _state.value.pendingPrompt != null || taskRunning) continue
            if (turnId != null && assistantTurnStartedAtMs > 0 &&
                now - assistantTurnStartedAtMs >= 12_000L &&
                now - lastAssistantMediaAtMs >= 6_000L
            ) {
                appendDiagnostic(
                    "voice",
                    "stalled assistant turn id=$turnId ageMs=${now - assistantTurnStartedAtMs} " +
                        "mediaIdleMs=${now - lastAssistantMediaAtMs}; reconnecting",
                )
                scheduleReconnect("The assistant response stalled.")
                continue
            }
            if (turnId == null && localSpeechStartedAtMs > 0 &&
                now - localSpeechStartedAtMs >= 4_000L &&
                now - lastAssistantMediaAtMs >= 2_000L &&
                lastProviderInputAtMs < localSpeechStartedAtMs
            ) {
                appendDiagnostic(
                    "voice",
                    "local speech not detected by provider ageMs=${now - localSpeechStartedAtMs}; reconnecting",
                )
                scheduleReconnect("The assistant did not respond to speech.")
            }
        }
    }

    private fun pcmPeak(pcm: ByteArray): Int {
        var peak = 0
        var index = 0
        while (index + 1 < pcm.size) {
            val sample = ((pcm[index + 1].toInt() shl 8) or (pcm[index].toInt() and 0xFF)).toShort().toInt()
            val magnitude = if (sample < 0) -sample else sample
            if (magnitude > peak) peak = magnitude
            index += 2
        }
        return peak
    }

    private fun levelPercent(peak: Int): Int {
        if (peak <= 0) return 0
        return (kotlin.math.sqrt(peak.toDouble() / 32767.0) * 100.0).toInt().coerceIn(0, 100)
    }

    private suspend fun cleanup(created: Boolean) {
        active = false
        running = false
        approvals.revoke("Session ended.")
        currentGuard?.cancel()
        taskJob?.cancel()
        taskJob = null
        reconnectJob?.cancel()
        reconnectJob = null
        try {
            container.audioEngine.stop()
        } catch (_: Exception) {
            // Microphone teardown continues with job and provider cleanup.
        }
        collectorJobs.forEach { it.cancel() }
        collectorJobs.clear()
        val currentTransport = transport
        transport = null
        if (currentTransport != null) {
            withTimeoutOrNull(2_000) {
                try {
                    currentTransport.close(graceful = true)
                } catch (_: Exception) {
                    null
                }
            }
        }
        container.confirmationPresenter.shutdown()
        if (created) {
            val id = sessionId
            if (id != null) {
                val cost = container.usageManager.summary.value
                val status = if (stopRequested?.isCompleted == true) "COMPLETE" else "INCOMPLETE"
                try {
                    container.historyRepository.saveSession(
                        SessionRecord(
                            sessionId = id,
                            startedAtUtc = startedAtInstant ?: Instant.now(),
                            endedAtUtc = Instant.now(),
                            durationMs = elapsedSinceStart(),
                            startZoneId = ZoneId.systemDefault().id,
                            status = status,
                            voiceModel = providerConfig.voicePricingModel,
                            executionModel = providerConfig.executionModel,
                            transport = "gpt-live-websocket",
                            costCompleteness = cost.completeness.name,
                        )
                    )
                } catch (_: Exception) {
                    // The session could not be finalized in storage; the UI reports local state only.
                }
            }
        }
        if (created) {
            val extractionSession = sessionId
            val extractionConnection = connectionId
            val extractionTurns = recentTurns.toList()
            val extractionStarted = startedAtInstant
            if (extractionSession != null && extractionConnection != null && extractionStarted != null && extractionTurns.isNotEmpty()) {
                scheduleMemoryExtraction(extractionSession, extractionConnection, extractionTurns, extractionStarted)
            }
        }
        appendActivity("Session ended")
        _state.update {
            it.copy(
                sessionActive = false,
                phase = "IDLE",
                voiceState = "SILENT",
                taskState = "IDLE",
                pendingPrompt = null,
                statusMessage = null,
                audioRoute = "UNKNOWN",
            )
        }
        refreshCostState()
        processor = null
        sessionId = null
        connectionId = null
        currentGuard = null
        onSessionFinished?.invoke()
    }

    private fun scheduleMemoryExtraction(
        id: SessionId,
        connection: ConnectionId,
        turns: List<TranscriptTurn>,
        sessionStartedAt: Instant,
    ) {
        scope.launch {
            try {
                if (!container.settingsStore.isMemoryEnabled()) return@launch
                if (container.credentialVault.view().status == CredentialStatus.NOT_CONFIGURED) return@launch
                val eligibleTurns = turns
                    .filter { it.speaker == Speaker.USER && it.status == TurnStatus.FINALIZED && it.text.isNotBlank() }
                    .map { turn ->
                        EligibleTurn(
                            sessionId = turn.sessionId.value,
                            turnId = turn.turnId,
                            speaker = turn.speaker,
                            status = turn.status,
                            text = turn.text,
                            finalizedAtUtc = sessionStartedAt.plusMillis(turn.endElapsedMs ?: turn.startElapsedMs),
                        )
                    }
                if (eligibleTurns.isEmpty()) return@launch
                val transcript = buildString {
                    turns.takeLast(80).forEach { turn ->
                        append("[session=").append(turn.sessionId.value)
                            .append(" turn=").append(turn.turnId.value)
                            .append(" speaker=").append(turn.speaker.name.lowercase())
                            .append(" status=").append(turn.status.name)
                            .append("] ")
                            .append(turn.text.take(2_000))
                            .append('\n')
                    }
                }.take(100 * 1024)
                val workedGeneration = container.memoryManager.currentGeneration()
                val client = container.createMemoryExtractionClient(id, connection, providerConfig.provider) { observation ->
                    container.usageManager.record(observation)
                    refreshCostState()
                }
                val result = client.extract(transcript)
                val raw = result.jsonText ?: return@launch
                container.memoryManager.processExtraction(
                    rawResponse = raw,
                    eligibleTurns = eligibleTurns,
                    workedGeneration = workedGeneration,
                    nowUtc = Instant.now(),
                )
            } catch (_: Exception) {
                // Extraction is best effort and never blocks or alters the completed session.
            }
        }
    }

    private inner class SessionTaskInteraction : TaskInteraction {
        override suspend fun askClarification(question: String): InteractionResponse {
            _state.update { it.copy(pendingPrompt = question, statusMessage = question) }
            container.confirmationPresenter.speakInformational(question)
            val reply = awaitFreshSpeech()
            _state.update { it.copy(pendingPrompt = null) }
            return if (reply == null) {
                InteractionResponse.NoResponse
            } else {
                InteractionResponse.Speech(UserSpeechReply(reply.text, reply.turnId, reply.sequence, true))
            }
        }

        override suspend fun presentConfirmation(prompt: String, promptId: ApprovalId): ConfirmationExchange {
            _state.update { it.copy(pendingPrompt = prompt, statusMessage = "Waiting for your confirmation.") }
            appendDiagnostic("approval", "prompt=${prompt.replace('\n', ' ').take(240)}")
            val promptSequence = userTurnCounter
            val presented = container.confirmationPresenter.present(prompt)
            val presentedAt = SystemClock.elapsedRealtime()
            if (!presented) {
                appendDiagnostic("approval", "prompt presented=false")
                _state.update { it.copy(pendingPrompt = null) }
                return ConfirmationExchange(false, promptSequence, null)
            }
            val reply = awaitSpeechAfter(presentedAt, timeoutMs = 30_000)
            appendDiagnostic("approval", "reply=${reply?.text?.replace('\n', ' ')?.take(160) ?: "(none)"}")
            _state.update { it.copy(pendingPrompt = null) }
            return ConfirmationExchange(
                promptFullyPresented = true,
                promptSequence = promptSequence,
                speech = reply?.let { UserSpeechReply(it.text, it.turnId, it.sequence, true) },
            )
        }

        override suspend fun reportProgress(text: String) {
            if (text.isBlank()) return
            _state.update { it.copy(statusMessage = text) }
            appendActivity("Progress: ${text.take(120)}")
            appendDiagnostic("progress", text.take(240))
        }

        override suspend fun reportOutcome(text: String, kind: String) {
            appendDiagnostic("outcome", "kind=$kind text=${text.replace('\n', ' ').take(320)}")
            _state.update {
                it.copy(
                    statusMessage = text,
                    taskState = when (kind) {
                        "success" -> "SUCCEEDED"
                        "cancelled" -> "CANCELLED"
                        "uncertain" -> "UNCERTAIN"
                        "failure", "prohibited" -> "FAILED"
                        "deferred" -> "DEFERRED"
                        else -> it.taskState
                    },
                )
            }
        }
    }

    private suspend fun awaitFreshSpeech(timeoutMs: Long = 30_000): UserTurnInbox? {
        while (inbox.tryReceive().isSuccess) {
            // Discard utterances from before the prompt.
        }
        return try {
            withTimeoutOrNull(timeoutMs) { inbox.receive() }
        } catch (_: TimeoutCancellationException) {
            null
        }
    }

    private suspend fun awaitSpeechAfter(presentedAtMs: Long, timeoutMs: Long): UserTurnInbox? {
        val deadline = SystemClock.elapsedRealtime() + timeoutMs
        while (SystemClock.elapsedRealtime() < deadline) {
            val remaining = (deadline - SystemClock.elapsedRealtime()).coerceAtLeast(1L)
            val reply = try {
                withTimeoutOrNull(remaining) { inbox.receive() }
            } catch (_: TimeoutCancellationException) {
                null
            } ?: return null
            if (reply.atElapsedMs >= presentedAtMs) return reply
        }
        return null
    }
}
