package dev.droidive.feature.conversation

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp

data class ConversationTurnUi(
    val speaker: String,
    val text: String,
    val status: String,
)

data class ConversationUiState(
    val sessionActive: Boolean,
    val phase: String,
    val voiceState: String,
    val taskState: String,
    val audioRoute: String,
    val estimatedCost: String,
    val costCompleteness: String,
    val transcript: List<ConversationTurnUi> = emptyList(),
    val pendingPrompt: String? = null,
    val statusMessage: String? = null,
    val errorMessage: String? = null,
    val canStart: Boolean,
    val startBlockedReason: String? = null,
    val accessibilityNotice: String? = null,
    val inputFrames: Long = 0,
    val inputLevel: Int = 0,
    val outputAudioBytes: Long = 0,
    val outputAudioLevel: Int = 0,
    val activity: List<String> = emptyList(),
    val debugFlagEnabled: Boolean = false,
)

data class ConversationCallbacks(
    val onStart: () -> Unit,
    val onStop: () -> Unit,
    val onOpenSetup: () -> Unit,
    val onOpenAccessibilitySettings: () -> Unit,
    val onDismissError: () -> Unit,
    val onFlag: () -> Unit = {},
    val onShowFloatingControls: () -> Unit = {},
)

@Composable
fun ConversationScreen(state: ConversationUiState, callbacks: ConversationCallbacks) {
    Column(modifier = Modifier.fillMaxSize().padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text("Conversation", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)

        Card(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                    if (state.sessionActive) {
                        Button(onClick = callbacks.onStop) { Text("Stop conversation") }
                    } else {
                        Button(onClick = callbacks.onStart, enabled = state.canStart) { Text("Start conversation") }
                    }
                    Text(
                        if (state.sessionActive) "Session: ${state.phase} · ${state.voiceState}" else "Session: idle",
                        style = MaterialTheme.typography.bodyMedium,
                    )
                }
                if (!state.sessionActive && !state.canStart) {
                    Text(
                        state.startBlockedReason ?: "Complete setup and grant required permissions before starting.",
                        style = MaterialTheme.typography.bodySmall,
                    )
                    OutlinedButton(onClick = callbacks.onOpenSetup) { Text("Open setup") }
                }
                if (state.debugFlagEnabled) {
                    OutlinedButton(onClick = callbacks.onFlag) { Text("FLAG") }
                    Text(
                        "Debug: stop the conversation and save an investigation report.",
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
                OutlinedButton(onClick = callbacks.onShowFloatingControls) { Text("Show floating controls") }
                Text(
                    "Floating controls provide Start/Stop, FLAG, and the last turn while DroiDive is minimized.",
                    style = MaterialTheme.typography.bodySmall,
                )
                Text("Task: ${state.taskState}", style = MaterialTheme.typography.bodySmall)
                Text("Audio route: ${state.audioRoute}", style = MaterialTheme.typography.bodySmall)
                Text(
                    "Mic capture: ${if (state.sessionActive && state.inputFrames > 0) "active" else if (state.sessionActive) "starting" else "idle"} · " +
                        "${levelBar(state.inputLevel)} ${state.inputLevel}% · ${state.inputFrames} frames",
                    style = MaterialTheme.typography.bodySmall,
                )
                Text(
                    "Assistant audio: ${state.outputAudioBytes} bytes · ${levelBar(state.outputAudioLevel)} ${state.outputAudioLevel}%",
                    style = MaterialTheme.typography.bodySmall,
                )
                Text(state.estimatedCost, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
                Text(
                    when (state.costCompleteness) {
                        "REPORTED" -> "Based on provider-reported usage and a known pricing catalog."
                        "PROVISIONAL" -> "Provisional estimate while usage is pending."
                        "PARTIAL" -> "Partial usage available. Missing provider data is not shown as zero."
                        "UNKNOWN_RATE" -> "Usage recorded, but the applicable rate is unknown."
                        else -> "Estimated cost."
                    },
                    style = MaterialTheme.typography.bodySmall,
                )
            }
        }

        state.accessibilityNotice?.let { notice ->
            Card(
                modifier = Modifier.fillMaxWidth(),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
            ) {
                Column(modifier = Modifier.padding(14.dp)) {
                    Text(notice)
                    TextButton(onClick = callbacks.onOpenAccessibilitySettings) { Text("Open accessibility settings") }
                }
            }
        }

        state.pendingPrompt?.let { prompt ->
            Card(
                modifier = Modifier.fillMaxWidth(),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.tertiaryContainer),
            ) {
                Column(modifier = Modifier.padding(14.dp)) {
                    Text("Confirmation required", fontWeight = FontWeight.Bold)
                    Text(prompt)
                    Text("Say a clear confirmation or say \"stop\" to cancel.", style = MaterialTheme.typography.bodySmall)
                }
            }
        }

        state.statusMessage?.let { message ->
            Text(message, style = MaterialTheme.typography.bodyMedium)
        }

        state.errorMessage?.let { message ->
            Card(
                modifier = Modifier.fillMaxWidth(),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer),
            ) {
                Column(modifier = Modifier.padding(14.dp)) {
                    Text(message)
                    TextButton(onClick = callbacks.onDismissError) { Text("Dismiss") }
                }
            }
        }

        Text("Live activity", style = MaterialTheme.typography.titleMedium)
        if (state.activity.isEmpty()) {
            Text("Waiting for provider events.", style = MaterialTheme.typography.bodySmall)
        } else {
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                state.activity.take(6).forEach { entry ->
                    Text(entry, style = MaterialTheme.typography.bodySmall)
                }
            }
        }

        Text("Realtime transcript", style = MaterialTheme.typography.titleMedium)
        if (state.transcript.isEmpty()) {
            Text(
                "No conversation text yet. Start a session and speak naturally. Audio is never retained.",
                style = MaterialTheme.typography.bodySmall,
            )
        } else {
            LazyColumn(modifier = Modifier.fillMaxWidth().weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                items(state.transcript) { turn ->
                    Card(modifier = Modifier.fillMaxWidth()) {
                        Column(modifier = Modifier.padding(10.dp)) {
                            Text(
                                turn.speaker + (if (turn.status.isNotBlank() && turn.status != "FINALIZED") " · ${turn.status}" else ""),
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = FontWeight.Bold,
                            )
                            Text(turn.text)
                        }
                    }
                }
            }
        }
    }
}

private fun levelBar(level: Int): String {
    val filled = (level / 10).coerceIn(0, 10)
    return "█".repeat(filled) + "░".repeat(10 - filled)
}
