package dev.droidive.app

import android.app.Application
import android.app.KeyguardManager
import android.content.Context
import android.os.PowerManager
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.preferencesDataStore
import dev.droidive.core.domain.ConnectionId
import dev.droidive.core.domain.CredentialVault
import dev.droidive.core.domain.PricingCatalogs
import dev.droidive.core.domain.SessionId
import dev.droidive.core.domain.UsageObservation
import dev.droidive.core.security.AndroidKeystoreCredentialVault
import dev.droidive.core.storage.DataStoreConsentRepository
import dev.droidive.core.storage.DroidiveDatabase
import dev.droidive.core.storage.HistoryRepository
import dev.droidive.core.storage.RoomMemoryStore
import dev.droidive.core.storage.RoomTaskJournal
import dev.droidive.core.storage.RoomUsageRepository
import dev.droidive.runtime.audio.AndroidAudioEngine
import dev.droidive.runtime.memory.MemoryManager
import dev.droidive.runtime.openai.OpenAiCredentialValidator
import dev.droidive.runtime.openai.OpenAiExecutionAgent
import dev.droidive.runtime.openai.OpenAiMemoryExtractionClient
import dev.droidive.runtime.perception.AccessibilityActionExecutor
import dev.droidive.runtime.perception.AccessibilitySnapshotCollector
import dev.droidive.runtime.perception.DroidiveAccessibilityService
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map

class DroidiveApplication : Application() {
    lateinit var container: AppContainer
        private set

    override fun onCreate() {
        super.onCreate()
        container = AppContainer(this)
    }
}

private val Context.userSettingsDataStore by preferencesDataStore(name = "droidive_user_settings")

class AppSettingsStore(private val context: Context) {
    private val memoryEnabledKey = booleanPreferencesKey("memory_enabled")

    val memoryEnabled: Flow<Boolean> = context.userSettingsDataStore.data.map { it[memoryEnabledKey] ?: false }

    suspend fun setMemoryEnabled(enabled: Boolean) {
        context.userSettingsDataStore.edit { it[memoryEnabledKey] = enabled }
    }

    suspend fun isMemoryEnabled(): Boolean = memoryEnabled.first()
}

class AppContainer(val context: Context) {
    val database: DroidiveDatabase by lazy { DroidiveDatabase.create(context) }
    val consentRepository: DataStoreConsentRepository by lazy { DataStoreConsentRepository(context) }
    val credentialVault: CredentialVault by lazy { AndroidKeystoreCredentialVault(context) }
    val credentialValidator: OpenAiCredentialValidator by lazy { OpenAiCredentialValidator() }
    val historyRepository: HistoryRepository by lazy { HistoryRepository(database) }
    val usageRepository: RoomUsageRepository by lazy { RoomUsageRepository(database) }
    val pricingCatalog = PricingCatalogs.published()
    val usageManager: AppUsageManager by lazy { AppUsageManager(usageRepository, pricingCatalog) }
    val taskJournal: RoomTaskJournal by lazy { RoomTaskJournal(database) }
    val memoryStore: RoomMemoryStore by lazy { RoomMemoryStore(database) }
    val settingsStore: AppSettingsStore by lazy { AppSettingsStore(context) }
    private val idCounter = AtomicLong(0)
    val idGenerator: (String) -> String = { prefix -> "$prefix-${System.currentTimeMillis()}-${idCounter.incrementAndGet()}" }
    val memoryManager: MemoryManager by lazy { MemoryManager(memoryStore, idGenerator) }
    val memoryExtractionClient: OpenAiMemoryExtractionClient by lazy {
        OpenAiMemoryExtractionClient(
            credentialProvider = { credentialVault.load() },
            usageRecorder = { observation -> usageManager.record(observation) },
        )
    }
    val audioEngine: AndroidAudioEngine by lazy { AndroidAudioEngine(context) }
    val confirmationPresenter: AndroidConfirmationPresenter by lazy { AndroidConfirmationPresenter(context) }

    private val keyguardManager: KeyguardManager
        get() = context.getSystemService(Context.KEYGUARD_SERVICE) as KeyguardManager
    private val powerManager: PowerManager
        get() = context.getSystemService(Context.POWER_SERVICE) as PowerManager

    fun isDeviceLocked(): Boolean = keyguardManager.isDeviceLocked

    fun isScreenInteractive(): Boolean = powerManager.isInteractive

    fun accessibilityConnected(): Boolean = DroidiveAccessibilityService.isConnected()

    val screenCollector: AccessibilitySnapshotCollector by lazy {
        AccessibilitySnapshotCollector(
            deviceLocked = { isDeviceLocked() },
            screenInteractive = { isScreenInteractive() },
        )
    }

    val actionExecutor: AccessibilityActionExecutor by lazy {
        AccessibilityActionExecutor(deviceLocked = { isDeviceLocked() })
    }

    fun createExecutionAgent(
        sessionId: SessionId,
        connectionId: ConnectionId,
        usageRecorder: suspend (UsageObservation) -> Unit,
    ): OpenAiExecutionAgent = OpenAiExecutionAgent(
        credentialProvider = { credentialVault.load() },
        usageRecorder = usageRecorder,
        sessionIdProvider = { sessionId },
        connectionIdProvider = { connectionId },
    )

    fun createMemoryExtractionClient(
        sessionId: SessionId,
        connectionId: ConnectionId,
        usageRecorder: suspend (UsageObservation) -> Unit,
    ): OpenAiMemoryExtractionClient = OpenAiMemoryExtractionClient(
        credentialProvider = { credentialVault.load() },
        usageRecorder = usageRecorder,
        sessionIdProvider = { sessionId },
        connectionIdProvider = { connectionId },
    )

    val sessionManager: SessionManager by lazy { SessionManager(this, context) }
}
