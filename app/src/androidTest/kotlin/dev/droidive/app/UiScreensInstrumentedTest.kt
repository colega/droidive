package dev.droidive.app

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.droidive.core.domain.ApiProvider
import dev.droidive.core.domain.CredentialStatus
import dev.droidive.feature.conversation.ConversationCallbacks
import dev.droidive.feature.conversation.ConversationScreen
import dev.droidive.feature.conversation.ConversationTurnUi
import dev.droidive.feature.conversation.ConversationUiState
import dev.droidive.feature.history.HistoryCallbacks
import dev.droidive.feature.history.HistoryScreen
import dev.droidive.feature.history.HistorySessionUi
import dev.droidive.feature.history.HistoryUiState
import dev.droidive.feature.memory.MemoryCallbacks
import dev.droidive.feature.memory.MemoryFactUi
import dev.droidive.feature.memory.MemoryScreen
import dev.droidive.feature.memory.MemoryUiState
import dev.droidive.feature.setup.SetupCallbacks
import dev.droidive.feature.setup.SetupScreen
import dev.droidive.feature.setup.SetupUiState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class UiScreensInstrumentedTest {
    @get:Rule
    val compose = createComposeRule()

    private fun setupState(
        acceptedVersion: Int? = 1,
        credentialStatus: CredentialStatus = CredentialStatus.NOT_CONFIGURED,
        microphoneGranted: Boolean = true,
        notificationsGranted: Boolean = true,
        accessibilityEnabled: Boolean = false,
    ) = SetupUiState(
        noticeVersion = 1,
        acceptedVersion = acceptedVersion,
        acceptedAtLabel = if (acceptedVersion != null) "2026-12-25 10:00" else null,
        credentialStatus = credentialStatus,
        lastValidatedLabel = null,
        message = null,
        microphoneGranted = microphoneGranted,
        notificationsGranted = notificationsGranted,
        accessibilityEnabled = accessibilityEnabled,
        deviceLocked = false,
        canStartVoice = acceptedVersion == 1 && credentialStatus != CredentialStatus.NOT_CONFIGURED &&
            credentialStatus != CredentialStatus.REJECTED && microphoneGranted && notificationsGranted,
        canControlOtherApps = false,
    )

    private fun callbacks(
        onAccept: () -> Unit = {},
        onDecline: () -> Unit = {},
        onSave: (String) -> Unit = {},
        onValidate: () -> Unit = {},
        onDelete: () -> Unit = {},
        onRequestMic: () -> Unit = {},
        onRequestNotifications: () -> Unit = {},
        onAccessibility: () -> Unit = {},
        onDismiss: () -> Unit = {},
        onSelectProvider: (ApiProvider) -> Unit = {},
        onOpenOverlaySettings: () -> Unit = {},
    ) = SetupCallbacks(
        onAcceptNotice = onAccept,
        onDeclineNotice = onDecline,
        onSaveCredential = onSave,
        onValidateCredential = onValidate,
        onDeleteCredential = onDelete,
        onRequestMicrophone = onRequestMic,
        onRequestNotifications = onRequestNotifications,
        onOpenAccessibilitySettings = onAccessibility,
        onOpenOverlaySettings = onOpenOverlaySettings,
        onOpenNotificationSettings = {},
        onDismissMessage = onDismiss,
        onSelectProvider = onSelectProvider,
    )

    @Test
    fun noticeAcceptDeclineAndCapabilityActionsAreExposed() {
        var accepted = 0
        var declined = 0
        var micRequested = 0
        var accessibilityOpened = 0
        compose.setContent {
            MaterialTheme {
                SetupScreen(
                    setupState(acceptedVersion = null, microphoneGranted = false, notificationsGranted = false),
                    callbacks(
                        onAccept = { accepted += 1 },
                        onDecline = { declined += 1 },
                        onRequestMic = { micRequested += 1 },
                        onAccessibility = { accessibilityOpened += 1 },
                    ),
                )
            }
        }
        compose.onNodeWithText("DroiDive setup").assertExists()
        compose.onNodeWithText("Accept and continue").assertIsEnabled().performClick()
        compose.onNodeWithText("Decline").performClick()
        compose.onNodeWithText("Grant microphone").performClick()
        compose.onNodeWithText("Open accessibility settings").performClick()
        compose.runOnIdle {
            assertEquals(1, accepted)
            assertEquals(1, declined)
            assertEquals(1, micRequested)
            assertEquals(1, accessibilityOpened)
        }
    }

    @Test
    fun credentialInputIsMaskedSavedExplicitlyAndSupportsValidatedStatus() {
        var saved: String? = null
        var validated = 0
        compose.setContent {
            MaterialTheme {
                SetupScreen(
                    setupState(credentialStatus = CredentialStatus.VERIFIED),
                    callbacks(onSave = { saved = it }, onValidate = { validated += 1 }),
                )
            }
        }
        compose.onNodeWithText("Credential status: Verified").assertExists()
        compose.onNode(hasSetTextAction()).performTextInput("synthetic-masked-key")
        // The plaintext credential is not rendered back into the UI semantics tree.
        compose.onAllNodesWithText("synthetic-masked-key").assertCountEquals(0)
        compose.onNodeWithText("Replace key").performClick()
        compose.onNodeWithText("Validate key").performClick()
        compose.runOnIdle {
            assertEquals("synthetic-masked-key", saved)
            assertEquals(1, validated)
        }
    }

    @Test
    fun providerSelectionUpdatesLabelsLinksAndExplainsStoredKeyMismatch() {
        var selected: ApiProvider? = null
        var state by mutableStateOf(
            setupState(credentialStatus = CredentialStatus.VERIFIED).copy(
                provider = ApiProvider.OPENAI,
                storedProvider = ApiProvider.OPENAI,
            )
        )
        val callbacks = callbacks(
            onSelectProvider = { provider ->
                selected = provider
                state = state.copy(provider = provider)
            }
        )
        compose.setContent { MaterialTheme { SetupScreen(state, callbacks) } }
        compose.onNodeWithText("OpenAI API key").assertExists()
        compose.onNodeWithText("OpenRouter").performClick()
        compose.runOnIdle { assertEquals(ApiProvider.OPENROUTER, selected) }
        compose.onNodeWithText("OpenRouter API key").assertExists()
        compose.onNodeWithText("Manage keys at OpenRouter").assertExists()
        compose.onNodeWithText("The saved key belongs to OpenAI. Save a new OpenRouter key to switch providers.").assertExists()
    }

    @Test
    fun setupScreenExposesDisplayOverOtherAppsCapability() {
        var opened = 0
        val state = setupState(credentialStatus = CredentialStatus.VERIFIED).copy(overlayGranted = false)
        compose.setContent {
            MaterialTheme {
                SetupScreen(
                    state,
                    callbacks(onOpenOverlaySettings = { opened += 1 }),
                )
            }
        }
        compose.onNodeWithText("Display over other apps").assertExists()
        compose.onNodeWithText("Open overlay settings").performClick()
        compose.runOnIdle { assertEquals(1, opened) }
    }

    @Test
    fun deletingCredentialRequiresConfirmation() {
        var deleted = 0
        compose.setContent {
            MaterialTheme {
                SetupScreen(
                    setupState(credentialStatus = CredentialStatus.VERIFIED),
                    callbacks(onDelete = { deleted += 1 }),
                )
            }
        }
        compose.onNodeWithText("Delete key").performClick()
        compose.onNodeWithText("Delete personal API key?").assertExists()
        compose.onNodeWithText("Cancel").performClick()
        compose.runOnIdle { assertEquals(0, deleted) }
        compose.onNodeWithText("Delete key").performClick()
        val deleteButtons = compose.onAllNodesWithText("Delete key")
        deleteButtons[deleteButtons.fetchSemanticsNodes().size - 1].performClick()
        compose.runOnIdle { assertEquals(1, deleted) }
    }

    @Test
    fun historyScreenExposesSearchCostsAndSessionSelection() {
        var opened = ""
        compose.setContent {
            MaterialTheme {
                HistoryScreen(
                    HistoryUiState(
                        query = "",
                        sessions = listOf(
                            HistorySessionUi(
                                sessionId = "session-1",
                                startedLabel = "2026-12-25 10:00",
                                durationLabel = "2m 5s",
                                voiceModel = "gpt-live-1.2",
                                executionModel = "gpt-5.4-mini",
                                estimatedCost = "Estimated cost: $0.0840",
                                costCompleteness = "PARTIAL",
                                status = "COMPLETE",
                                preview = "Synthetic preview",
                            )
                        ),
                        dailyTotal = "$0.0840",
                        monthlyTotal = "$0.0840",
                        allTimeTotal = "$0.0840",
                    ),
                    HistoryCallbacks(
                        onQueryChange = {},
                        onOpenSession = { opened = it },
                        onBack = {},
                        onDeleteSession = { _, _ -> },
                        onDismissMessage = {},
                    ),
                )
            }
        }
        compose.onNodeWithText("Synthetic preview").performClick()
        compose.onNodeWithText("Today: $0.0840").assertExists()
        compose.runOnIdle { assertEquals("session-1", opened) }
    }

    @Test
    fun memoryScreenExposesProvenanceCorrectionDeletionAndClearControls() {
        var cleared = 0
        compose.setContent {
            MaterialTheme {
                MemoryScreen(
                    MemoryUiState(
                        memoryEnabled = true,
                        facts = listOf(
                            MemoryFactUi(
                                id = "memory-1",
                                predicate = "preferred_messaging_channel",
                                relationship = "mother",
                                value = "Telegram",
                                provenanceLabel = "explicit statement · confidence 1.00",
                                sourceType = "explicit_statement",
                                firstObservedLabel = "2026-12-25",
                                lastConfirmedLabel = "2026-12-25",
                                evidenceSummary = "Evidence: 1 session(s), 1 turn(s)",
                            )
                        ),
                    ),
                    MemoryCallbacks(
                        onToggleMemory = {},
                        onCorrectFact = { _, _ -> },
                        onDeleteFact = {},
                        onClearAll = { cleared += 1 },
                        onDismissMessage = {},
                    ),
                )
            }
        }
        compose.onNodeWithText("Telegram").assertExists()
        compose.onNodeWithText("Explicit · explicit statement · confidence 1.00").assertExists()
        compose.onNodeWithText("Correct").assertExists()
        compose.onNodeWithText("Clear all memory").performClick()
        compose.onNodeWithText("Clear all memory?").assertExists()
        compose.onNodeWithText("Clear all").performClick()
        compose.runOnIdle { assertEquals(1, cleared) }
    }

    @Test
    fun debugFlagButtonOnlyAppearsInDebuggableBuildsAndInvokesCallback() {
        var flagged = 0
        var state by mutableStateOf(
            ConversationUiState(
                sessionActive = false,
                phase = "IDLE",
                voiceState = "SILENT",
                taskState = "IDLE",
                audioRoute = "UNKNOWN",
                estimatedCost = "Estimated cost: $0.0000",
                costCompleteness = "PROVISIONAL",
                canStart = false,
                startBlockedReason = "Save a personal API key in Setup.",
                debugFlagEnabled = true,
            )
        )
        val callbacks = ConversationCallbacks(
            onStart = {},
            onStop = {},
            onOpenSetup = {},
            onOpenAccessibilitySettings = {},
            onDismissError = {},
            onFlag = { flagged += 1 },
        )
        compose.setContent { MaterialTheme { ConversationScreen(state, callbacks) } }
        compose.onNodeWithText("FLAG").assertExists().performClick()
        compose.runOnIdle { assertEquals(1, flagged) }
        compose.runOnIdle { state = state.copy(debugFlagEnabled = false) }
        compose.onAllNodesWithText("FLAG").assertCountEquals(0)
    }

    @Test
    fun conversationScreenReflectsBlockedAndActiveLifecycle() {
        var started = 0
        var stopped = 0
        var floatingRequested = 0
        var state by mutableStateOf(
            ConversationUiState(
                sessionActive = false,
                phase = "IDLE",
                voiceState = "SILENT",
                taskState = "IDLE",
                audioRoute = "UNKNOWN",
                estimatedCost = "Estimated cost: $0.0000",
                costCompleteness = "PROVISIONAL",
                canStart = false,
                startBlockedReason = "Save a personal API key in Setup.",
            )
        )
        val callbacks = ConversationCallbacks(
            onStart = { started += 1 },
            onStop = { stopped += 1 },
            onOpenSetup = {},
            onOpenAccessibilitySettings = {},
            onDismissError = {},
            onShowFloatingControls = { floatingRequested += 1 },
        )
        compose.setContent { MaterialTheme { ConversationScreen(state, callbacks) } }
        compose.onNodeWithText("Start conversation").assertIsNotEnabled()
        compose.onNodeWithText("Save a personal API key in Setup.").assertExists()
        compose.onNodeWithText("Show floating controls").performClick()
        compose.runOnIdle { assertEquals(1, floatingRequested) }

        compose.runOnIdle {
            state = state.copy(
                sessionActive = false,
                canStart = true,
                startBlockedReason = null,
                estimatedCost = "Estimated cost: $0.0840",
                costCompleteness = "PARTIAL",
            )
        }
        compose.onNodeWithText("Start conversation").assertIsEnabled().performClick()
        compose.onNodeWithText("Estimated cost: $0.0840").assertExists()
        compose.onNodeWithText("Partial usage available. Missing provider data is not shown as zero.").assertExists()

        compose.runOnIdle {
            state = state.copy(
                sessionActive = true,
                phase = "ACTIVE",
                voiceState = "LISTENING",
                pendingPrompt = "Send \u201CHello\u201D to Morgan Example on Telegram?",
                transcript = listOf(ConversationTurnUi("USER", "Send a message", "FINALIZED")),
            )
        }
        compose.onNodeWithText("Stop conversation").assertIsEnabled().performClick()
        compose.onNodeWithText("Confirmation required").assertExists()
        compose.onNodeWithText("Send \u201CHello\u201D to Morgan Example on Telegram?").assertExists()
        compose.onNodeWithText("Send a message").assertExists()
        compose.runOnIdle {
            assertEquals(1, started)
            assertEquals(1, stopped)
            assertTrue(state.sessionActive)
        }
    }
}
