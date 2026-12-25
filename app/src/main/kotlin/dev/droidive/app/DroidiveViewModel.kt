package dev.droidive.app

import android.Manifest
import android.app.Application
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.widget.Toast
import androidx.core.content.ContextCompat
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import dev.droidive.core.domain.ApiProvider
import dev.droidive.core.domain.CostCompleteness
import dev.droidive.core.domain.CredentialStatus
import dev.droidive.core.domain.CredentialValidation
import dev.droidive.core.domain.CURRENT_NOTICE_VERSION
import dev.droidive.core.domain.LocalCredentialValidator
import dev.droidive.core.domain.MemoryId
import dev.droidive.core.domain.ProviderValidationCategory
import dev.droidive.core.domain.SessionId
import dev.droidive.core.domain.TurnId
import dev.droidive.feature.conversation.ConversationUiState
import dev.droidive.feature.history.HistoryDetailUi
import dev.droidive.feature.history.HistorySessionUi
import dev.droidive.feature.history.HistoryTurnUi
import dev.droidive.feature.history.HistoryUiState
import dev.droidive.feature.memory.MemoryFactUi
import dev.droidive.feature.memory.MemoryUiState
import dev.droidive.feature.setup.SetupUiState
import java.math.BigDecimal
import java.math.RoundingMode
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

class DroidiveViewModel(application: Application) : AndroidViewModel(application) {
    private val container = (application as DroidiveApplication).container
    private val app: Application = application

    private val _setup = MutableStateFlow(
        SetupUiState(
            noticeVersion = CURRENT_NOTICE_VERSION,
            acceptedVersion = null,
            acceptedAtLabel = null,
            credentialStatus = CredentialStatus.NOT_CONFIGURED,
            lastValidatedLabel = null,
            message = null,
            microphoneGranted = false,
            notificationsGranted = false,
            accessibilityEnabled = false,
            deviceLocked = false,
            canStartVoice = false,
            canControlOtherApps = false,
            provider = ApiProvider.OPENAI,
            storedProvider = null,
        )
    )
    val setup: StateFlow<SetupUiState> = _setup

    private val _history = MutableStateFlow(HistoryUiState())
    val history: StateFlow<HistoryUiState> = _history

    private val _memory = MutableStateFlow(MemoryUiState(memoryEnabled = false))
    val memory: StateFlow<MemoryUiState> = _memory

    val conversation: StateFlow<ConversationUiState> = container.sessionManager.state

    private var historyQuery: String = ""
    private var providerInitialized = false

    private val timestampFormatter: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm")
        .withZone(ZoneId.systemDefault())
    private val dateFormatter: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyy-MM-dd")
        .withZone(ZoneId.systemDefault())

    init {
        viewModelScope.launch {
            refreshCapabilitiesInternal()
            refreshHistoryInternal()
            refreshMemoryInternal()
        }
        viewModelScope.launch {
            container.sessionManager.state
                .map { it.sessionActive }
                .distinctUntilChanged()
                .drop(1)
                .collect { active -> if (!active) refreshCapabilitiesInternal() }
        }
    }

    fun refreshCapabilities() {
        viewModelScope.launch { refreshCapabilitiesInternal() }
    }

    private suspend fun refreshCapabilitiesInternal(preserveSelection: Boolean = false) {
        val notice = container.consentRepository.current()
        val credential = container.credentialVault.view()
        val storedProvider = credential.provider.takeIf { credential.status != CredentialStatus.NOT_CONFIGURED }
        val selectedProvider = if (!providerInitialized || !preserveSelection) {
            storedProvider ?: _setup.value.provider
        } else {
            _setup.value.provider
        }
        providerInitialized = true
        val microphone = granted(Manifest.permission.RECORD_AUDIO)
        val notifications = Build.VERSION.SDK_INT < 33 || granted(Manifest.permission.POST_NOTIFICATIONS)
        val accessibility = container.accessibilityConnected()
        val overlay = Settings.canDrawOverlays(app)
        val locked = container.isDeviceLocked()
        val credentialReady = credential.status != CredentialStatus.NOT_CONFIGURED &&
            credential.status != CredentialStatus.REJECTED &&
            storedProvider == selectedProvider
        val canStart = notice.isCurrent && credentialReady && microphone && notifications
        val canControl = canStart && accessibility && !locked
        val blockedReason = when {
            !notice.isCurrent -> "Accept the current notice to enable conversations."
            credential.status == CredentialStatus.NOT_CONFIGURED -> "Save a personal API key in Setup."
            credential.status == CredentialStatus.REJECTED -> "The saved API key was rejected. Replace it in Setup."
            storedProvider != selectedProvider -> "Save a ${selectedProvider.name.lowercase()} API key to switch providers."
            !microphone -> "Grant microphone permission."
            !notifications -> "Grant notification permission for visible background operation."
            else -> null
        }
        _setup.value = _setup.value.copy(
            noticeVersion = notice.noticeVersion,
            acceptedVersion = notice.acceptedVersion,
            acceptedAtLabel = notice.acceptedAtUtc?.let { timestampFormatter.format(it) },
            credentialStatus = credential.status,
            lastValidatedLabel = credential.lastValidatedAtUtc?.let { timestampFormatter.format(it) },
            microphoneGranted = microphone,
            notificationsGranted = notifications,
            accessibilityEnabled = accessibility,
            overlayGranted = overlay,
            deviceLocked = locked,
            canStartVoice = canStart,
            canControlOtherApps = canControl,
            provider = selectedProvider,
            storedProvider = storedProvider,
        )
        container.sessionManager.updateEligibility(
            canStart = canStart,
            blockedReason = blockedReason,
            accessibilityNotice = if (!accessibility) {
                "Accessibility is not enabled. You can still talk to DroiDive, but it cannot observe or act in other applications."
            } else null,
        )
    }

    private fun granted(permission: String): Boolean =
        ContextCompat.checkSelfPermission(app, permission) == PackageManager.PERMISSION_GRANTED

    fun acceptNotice() {
        viewModelScope.launch {
            container.consentRepository.accept(CURRENT_NOTICE_VERSION, Instant.now())
            setSetupMessage("Notice version $CURRENT_NOTICE_VERSION accepted. This does not grant Android permissions or approve any action.")
            refreshCapabilitiesInternal()
        }
    }

    fun declineNotice() {
        viewModelScope.launch {
            container.consentRepository.decline()
            setSetupMessage("The notice was declined. Conversations and screen control remain disabled.")
            refreshCapabilitiesInternal()
        }
    }

    fun selectProvider(provider: ApiProvider) {
        viewModelScope.launch {
            _setup.value = _setup.value.copy(provider = provider)
            refreshCapabilitiesInternal(preserveSelection = true)
        }
    }

    fun saveCredential(raw: String) {
        viewModelScope.launch {
            when (val validation = LocalCredentialValidator.validate(raw)) {
                is CredentialValidation.Invalid -> setSetupMessage(validation.reason)
                is CredentialValidation.Valid -> {
                    if (container.sessionManager.state.value.sessionActive) {
                        container.sessionManager.stopAndAwait()
                    }
                    val provider = _setup.value.provider
                    try {
                        container.credentialVault.store(validation.normalized, provider)
                        setSetupMessage("API key for ${providerLabel(provider)} saved securely. Validation has not been performed.")
                    } catch (_: Exception) {
                        setSetupMessage("The API key could not be saved securely. Your previous credential was not replaced.")
                    }
                    refreshCapabilitiesInternal()
                }
            }
        }
    }

    fun validateCredential() {
        viewModelScope.launch {
            val view = container.credentialVault.view()
            if (view.status == CredentialStatus.NOT_CONFIGURED) {
                setSetupMessage("Save an API key before validating it.")
                return@launch
            }
            val key = container.credentialVault.load()
            if (key == null) {
                setSetupMessage("The stored credential could not be read. Enter it again.")
                refreshCapabilitiesInternal()
                return@launch
            }
            setSetupMessage("Validating the saved credential with the provider…")
            val result = container.credentialValidatorFor(view.provider).validate(key)
            val verified = result.category == ProviderValidationCategory.VALID
            container.credentialVault.markVerified(verified, if (verified) null else result.category.name)
            setSetupMessage(result.sanitizedMessage)
            refreshCapabilitiesInternal()
        }
    }

    fun deleteCredential() {
        viewModelScope.launch {
            if (container.sessionManager.state.value.sessionActive) {
                container.sessionManager.stopAndAwait()
            }
            container.credentialVault.delete()
            setSetupMessage("The personal API key was deleted from this device. It is not revoked at the provider.")
            refreshCapabilitiesInternal()
        }
    }

    fun openAccessibilitySettings() {
        app.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }

    fun openNotificationSettings() {
        val intent = Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
            .putExtra(Settings.EXTRA_APP_PACKAGE, app.packageName)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        app.startActivity(intent)
    }

    fun openUrl(url: String) {
        runCatching {
            app.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }
    }

    fun dismissSetupMessage() {
        setSetupMessage(null)
    }

    private fun providerLabel(provider: ApiProvider): String = when (provider) {
        ApiProvider.OPENAI -> "OpenAI"
        ApiProvider.OPENROUTER -> "OpenRouter"
    }

    private fun setSetupMessage(message: String?) {
        _setup.value = _setup.value.copy(message = message)
    }

    fun startConversation() {
        if (container.sessionManager.state.value.sessionActive) return
        if (!_setup.value.canStartVoice) {
            setSetupMessage(_setup.value.let { "Cannot start: " + "complete setup and grant required permissions." })
            return
        }
        val intent = Intent(app, VoiceSessionService::class.java).setAction(VoiceSessionService.ACTION_START)
        ContextCompat.startForegroundService(app, intent)
        if (Settings.canDrawOverlays(app)) startFloatingControlsService()
    }

    fun showFloatingControls() {
        if (!Settings.canDrawOverlays(app)) {
            Toast.makeText(app, "Allow display over other apps, then tap Show floating controls again.", Toast.LENGTH_LONG).show()
            openOverlaySettings()
            return
        }
        startFloatingControlsService()
    }

    private fun startFloatingControlsService() {
        runCatching {
            val intent = Intent(app, FloatingControlsService::class.java).setAction(FloatingControlsService.ACTION_SHOW)
            ContextCompat.startForegroundService(app, intent)
        }.onFailure {
            Toast.makeText(app, "Floating controls could not be started.", Toast.LENGTH_SHORT).show()
        }
    }

    fun openOverlaySettings() {
        runCatching {
            app.startActivity(
                Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:${app.packageName}"))
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            )
        }
    }

    fun stopConversation() {
        runCatching {
            app.startService(Intent(app, VoiceSessionService::class.java).setAction(VoiceSessionService.ACTION_STOP))
        }
    }

    fun flagConversation() {
        viewModelScope.launch {
            container.sessionManager.flagAndStop()
        }
    }

    fun dismissConversationError() {
        container.sessionManager.dismissError()
    }

    // History

    fun onHistoryQueryChange(query: String) {
        historyQuery = query
        viewModelScope.launch { refreshHistoryInternal() }
    }

    fun refreshHistory() {
        viewModelScope.launch { refreshHistoryInternal() }
    }

    private suspend fun refreshHistoryInternal() {
        val sessions = container.historyRepository.searchSessions(historyQuery).map { summary ->
            HistorySessionUi(
                sessionId = summary.sessionId.value,
                startedLabel = timestampFormatter.format(summary.startedAtUtc),
                durationLabel = formatDuration(summary.durationMs),
                voiceModel = summary.voiceModel,
                executionModel = summary.executionModel,
                estimatedCost = summary.estimatedCostUsd,
                costCompleteness = summary.costCompleteness.name,
                status = summary.status,
                preview = summary.preview,
            )
        }
        container.usageManager.ensureLoaded()
        val now = java.time.LocalDate.now()
        val day = container.usageManager.totalsByDay()[now] ?: BigDecimal.ZERO
        val month = container.usageManager.totalsByMonth()[java.time.YearMonth.from(now)] ?: BigDecimal.ZERO
        val allTime = container.usageManager.summary.value
        _history.value = _history.value.copy(
            query = historyQuery,
            sessions = sessions,
            dailyTotal = formatUsd(day),
            monthlyTotal = formatUsd(month),
            allTimeTotal = allTime.formatUsd() + completenessSuffix(allTime.completeness),
        )
    }

    fun openHistorySession(sessionId: String) {
        viewModelScope.launch {
            val id = SessionId(sessionId)
            val turns = container.historyRepository.turnsForSession(id)
            val all = container.historyRepository.searchSessions(sessionId).firstOrNull { it.sessionId.value == sessionId }
            val cost = container.usageManager.summaryFor(id)
            val detail = HistoryDetailUi(
                sessionId = sessionId,
                title = "Session ${timestampFormatter.format(all?.startedAtUtc ?: Instant.EPOCH)}",
                startedLabel = all?.startedAtUtc?.let { timestampFormatter.format(it) } ?: "unknown",
                durationLabel = formatDuration(all?.durationMs ?: 0),
                voiceModel = all?.voiceModel,
                executionModel = all?.executionModel,
                estimatedCost = cost.displayText(),
                costNote = "Deleting local history does not alter provider billing.",
                status = all?.status ?: "INCOMPLETE",
                turns = turns.map { turn ->
                    HistoryTurnUi(
                        speaker = when (turn.speaker) {
                            dev.droidive.core.domain.Speaker.USER -> "User"
                            dev.droidive.core.domain.Speaker.ASSISTANT -> "DroiDive"
                            else -> "System"
                        },
                        text = turn.text,
                        status = turn.status.name,
                    )
                },
            )
            _history.value = _history.value.copy(selected = detail)
        }
    }

    fun closeHistoryDetail() {
        _history.value = _history.value.copy(selected = null)
    }

    fun deleteHistorySession(sessionId: String, removeCosts: Boolean) {
        viewModelScope.launch {
            val id = SessionId(sessionId)
            val result = container.historyRepository.deleteSession(id, removeCosts)
            try {
                container.memoryManager.onTranscriptDeleted(sessionId, result.turnIds.toSet(), Instant.now())
            } catch (_: Exception) {
                // Transcript deletion still succeeds; memory invalidation is best effort and fails closed next extraction.
            }
            _history.value = _history.value.copy(
                selected = null,
                message = if (removeCosts) "Session and its local cost records were deleted."
                else "Session content was deleted. Non-content cost totals were retained.",
            )
            refreshHistoryInternal()
            refreshMemoryInternal()
        }
    }

    fun dismissHistoryMessage() {
        _history.value = _history.value.copy(message = null)
    }

    // Memory

    fun refreshMemory() {
        viewModelScope.launch { refreshMemoryInternal() }
    }

    private suspend fun refreshMemoryInternal() {
        val enabled = container.settingsStore.isMemoryEnabled()
        val facts = try {
            container.memoryStore.activeFacts().map { fact ->
                MemoryFactUi(
                    id = fact.id.value,
                    predicate = fact.predicate,
                    relationship = fact.relationship,
                    value = fact.value,
                    provenanceLabel = "${fact.sourceType.replace('_', ' ')} · confidence ${"%.2f".format(fact.confidence)}",
                    sourceType = fact.sourceType,
                    firstObservedLabel = dateFormatter.format(fact.firstObservedAtUtc),
                    lastConfirmedLabel = dateFormatter.format(fact.lastConfirmedAtUtc),
                    evidenceSummary = "Evidence: ${fact.evidenceSessionIds.size} session(s), ${fact.evidenceTurnIds.size} turn(s)",
                )
            }
        } catch (_: Exception) {
            emptyList()
        }
        _memory.value = _memory.value.copy(memoryEnabled = enabled, facts = facts)
    }

    fun toggleMemory(enabled: Boolean) {
        viewModelScope.launch {
            container.settingsStore.setMemoryEnabled(enabled)
            _memory.value = _memory.value.copy(
                memoryEnabled = enabled,
                message = if (enabled) "Persistent memory is enabled." else "Persistent memory is disabled. Existing memories remain until you delete them.",
            )
        }
    }

    fun correctMemoryFact(id: String, value: String) {
        viewModelScope.launch {
            val corrected = container.memoryManager.correctFact(MemoryId(id), value, null, null, Instant.now())
            _memory.value = _memory.value.copy(
                message = if (corrected != null) "Memory corrected. The previous value was superseded." else "The memory could not be corrected.",
            )
            refreshMemoryInternal()
        }
    }

    fun deleteMemoryFact(id: String) {
        viewModelScope.launch {
            container.memoryManager.deleteFact(MemoryId(id), Instant.now())
            _memory.value = _memory.value.copy(message = "Memory deleted and historical sources suppressed.")
            refreshMemoryInternal()
        }
    }

    fun clearAllMemory() {
        viewModelScope.launch {
            container.memoryManager.clearAll(Instant.now())
            _memory.value = _memory.value.copy(message = "All memory and summaries cleared. A cutoff prevents automatic re-extraction.")
            refreshMemoryInternal()
        }
    }

    fun dismissMemoryMessage() {
        _memory.value = _memory.value.copy(message = null)
    }

    private fun formatUsd(amount: BigDecimal): String =
        "$${amount.setScale(4, RoundingMode.HALF_UP).toPlainString()}"

    private fun completenessSuffix(completeness: CostCompleteness): String = when (completeness) {
        CostCompleteness.REPORTED, CostCompleteness.PROVISIONAL -> ""
        CostCompleteness.PARTIAL -> " — partial usage available"
        CostCompleteness.UNKNOWN_RATE -> " — unknown rate for some usage"
    }

    private fun formatDuration(ms: Long): String {
        val totalSeconds = ms / 1000
        val minutes = totalSeconds / 60
        val seconds = totalSeconds % 60
        return if (minutes > 0) "${minutes}m ${seconds}s" else "${seconds}s"
    }
}
