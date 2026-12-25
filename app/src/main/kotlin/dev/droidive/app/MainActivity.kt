package dev.droidive.app

import android.Manifest
import android.os.Build
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import dev.droidive.feature.conversation.ConversationCallbacks
import dev.droidive.feature.conversation.ConversationScreen
import dev.droidive.feature.history.HistoryCallbacks
import dev.droidive.feature.history.HistoryScreen
import dev.droidive.feature.memory.MemoryCallbacks
import dev.droidive.feature.memory.MemoryScreen
import dev.droidive.feature.setup.SetupCallbacks
import dev.droidive.feature.setup.SetupScreen

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Protect credential entry and conversation surfaces from screenshots and recents previews.
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        setContent {
            DroiDiveTheme {
                Surface(modifier = Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                    DroidiveApp()
                }
            }
        }
    }
}

@Composable
private fun DroiDiveTheme(content: @Composable () -> Unit) {
    val dark = androidx.compose.foundation.isSystemInDarkTheme()
    val colors = if (dark) darkColorScheme() else lightColorScheme()
    MaterialTheme(colorScheme = colors, content = content)
}

@Composable
private fun DroidiveApp(viewModel: DroidiveViewModel = viewModel()) {
    var route by rememberSaveable { mutableStateOf("conversation") }

    val microphoneLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        viewModel.refreshCapabilities()
    }
    val notificationLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        viewModel.refreshCapabilities()
    }

    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                viewModel.refreshCapabilities()
                viewModel.refreshHistory()
                viewModel.refreshMemory()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    val setup by viewModel.setup.collectAsStateWithLifecycle()
    val conversation by viewModel.conversation.collectAsStateWithLifecycle()
    val history by viewModel.history.collectAsStateWithLifecycle()
    val memory by viewModel.memory.collectAsStateWithLifecycle()

    val setupCallbacks = SetupCallbacks(
            onAcceptNotice = { viewModel.acceptNotice() },
            onDeclineNotice = { viewModel.declineNotice() },
            onSaveCredential = { raw -> viewModel.saveCredential(raw) },
            onValidateCredential = { viewModel.validateCredential() },
            onDeleteCredential = { viewModel.deleteCredential() },
            onRequestMicrophone = { microphoneLauncher.launch(Manifest.permission.RECORD_AUDIO) },
            onRequestNotifications = {
                if (Build.VERSION.SDK_INT >= 33) {
                    notificationLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                } else {
                    viewModel.openNotificationSettings()
                }
            },
            onOpenAccessibilitySettings = { viewModel.openAccessibilitySettings() },
            onOpenOverlaySettings = { viewModel.openOverlaySettings() },
            onOpenNotificationSettings = { viewModel.openNotificationSettings() },
            onDismissMessage = { viewModel.dismissSetupMessage() },
            onSelectProvider = { provider -> viewModel.selectProvider(provider) },
        )

    val conversationCallbacks = ConversationCallbacks(
            onStart = { viewModel.startConversation() },
            onStop = { viewModel.stopConversation() },
            onOpenSetup = { route = "setup" },
            onOpenAccessibilitySettings = { viewModel.openAccessibilitySettings() },
            onDismissError = { viewModel.dismissConversationError() },
            onFlag = { viewModel.flagConversation() },
            onShowFloatingControls = { viewModel.showFloatingControls() },
        )

    val historyCallbacks = HistoryCallbacks(
            onQueryChange = { viewModel.onHistoryQueryChange(it) },
            onOpenSession = { viewModel.openHistorySession(it) },
            onBack = { viewModel.closeHistoryDetail() },
            onDeleteSession = { id, removeCosts -> viewModel.deleteHistorySession(id, removeCosts) },
            onDismissMessage = { viewModel.dismissHistoryMessage() },
        )

    val memoryCallbacks = MemoryCallbacks(
            onToggleMemory = { viewModel.toggleMemory(it) },
            onCorrectFact = { id, value -> viewModel.correctMemoryFact(id, value) },
            onDeleteFact = { viewModel.deleteMemoryFact(it) },
            onClearAll = { viewModel.clearAllMemory() },
            onDismissMessage = { viewModel.dismissMemoryMessage() },
        )

    Scaffold(
        bottomBar = {
            NavigationBar {
                listOf(
                    "conversation" to "Talk",
                    "setup" to "Setup",
                    "history" to "History",
                    "memory" to "Memory",
                ).forEach { (destination, label) ->
                    NavigationBarItem(
                        selected = route == destination,
                        onClick = { route = destination },
                        icon = { Text(label.take(1)) },
                        label = { Text(label) },
                    )
                }
            }
        }
    ) { innerPadding ->
        Box(modifier = Modifier.fillMaxSize().padding(innerPadding)) {
            when (route) {
                "setup" -> SetupScreen(setup, setupCallbacks)
                "history" -> HistoryScreen(history, historyCallbacks)
                "memory" -> MemoryScreen(memory, memoryCallbacks)
                else -> ConversationScreen(conversation, conversationCallbacks)
            }
        }
    }
}
