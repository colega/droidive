package dev.droidive.feature.history

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.Checkbox
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp

data class HistorySessionUi(
    val sessionId: String,
    val startedLabel: String,
    val durationLabel: String,
    val voiceModel: String?,
    val executionModel: String?,
    val estimatedCost: String,
    val costCompleteness: String,
    val status: String,
    val preview: String,
)

data class HistoryTurnUi(
    val speaker: String,
    val text: String,
    val status: String,
)

data class HistoryDetailUi(
    val sessionId: String,
    val title: String,
    val startedLabel: String,
    val durationLabel: String,
    val voiceModel: String?,
    val executionModel: String?,
    val estimatedCost: String,
    val costNote: String,
    val status: String,
    val turns: List<HistoryTurnUi>,
)

data class HistoryUiState(
    val query: String = "",
    val sessions: List<HistorySessionUi> = emptyList(),
    val selected: HistoryDetailUi? = null,
    val dailyTotal: String = "",
    val monthlyTotal: String = "",
    val allTimeTotal: String = "",
    val message: String? = null,
)

data class HistoryCallbacks(
    val onQueryChange: (String) -> Unit,
    val onOpenSession: (String) -> Unit,
    val onBack: () -> Unit,
    val onDeleteSession: (String, Boolean) -> Unit,
    val onDismissMessage: () -> Unit,
)

@Composable
fun HistoryScreen(state: HistoryUiState, callbacks: HistoryCallbacks) {
    if (state.selected != null) {
        HistoryDetail(selected = state.selected, onBack = callbacks.onBack, onDelete = callbacks.onDeleteSession)
        return
    }
    Column(modifier = Modifier.fillMaxSize().padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text("History and cost", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
        OutlinedTextField(
            value = state.query,
            onValueChange = callbacks.onQueryChange,
            label = { Text("Search transcripts") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
        )
        Card(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text("Estimated cost totals", fontWeight = FontWeight.Bold)
                Text("Today: ${state.dailyTotal}")
                Text("This month: ${state.monthlyTotal}")
                Text("All time: ${state.allTimeTotal}")
                Text(
                    "Totals are DroiDive estimates based on provider usage snapshots and a versioned pricing catalog. " +
                        "They are not an official invoice.",
                    style = MaterialTheme.typography.bodySmall,
                )
            }
        }
        state.message?.let { message ->
            Text(message, style = MaterialTheme.typography.bodyMedium)
            TextButton(onClick = callbacks.onDismissMessage) { Text("Dismiss") }
        }
        if (state.sessions.isEmpty()) {
            Text("No matching sessions.", style = MaterialTheme.typography.bodySmall)
        } else {
            LazyColumn(modifier = Modifier.fillMaxWidth().weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                items(state.sessions, key = { it.sessionId }) { session ->
                    Card(
                        modifier = Modifier.fillMaxWidth().clickable { callbacks.onOpenSession(session.sessionId) },
                    ) {
                        Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text(session.startedLabel, fontWeight = FontWeight.Medium)
                            Text("${session.durationLabel} · ${session.status}", style = MaterialTheme.typography.bodySmall)
                            if (!session.preview.isNullOrBlank()) {
                                Text(session.preview, style = MaterialTheme.typography.bodyMedium)
                            }
                            Text(
                                "Voice: ${session.voiceModel ?: "unknown"} · Execution: ${session.executionModel ?: "unknown"}",
                                style = MaterialTheme.typography.bodySmall,
                            )
                            Text(
                                "${session.estimatedCost} · ${session.costCompleteness} estimate",
                                style = MaterialTheme.typography.bodySmall,
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun HistoryDetail(selected: HistoryDetailUi, onBack: () -> Unit, onDelete: (String, Boolean) -> Unit) {
    var confirmDelete by remember { mutableStateOf(false) }
    var removeCosts by remember { mutableStateOf(false) }
    Column(modifier = Modifier.fillMaxSize().padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            OutlinedButton(onClick = onBack) { Text("Back") }
            Text(selected.title, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
        }
        Text("${selected.startedLabel} · ${selected.durationLabel} · ${selected.status}", style = MaterialTheme.typography.bodySmall)
        Text("Voice: ${selected.voiceModel ?: "unknown"} · Execution: ${selected.executionModel ?: "unknown"}", style = MaterialTheme.typography.bodySmall)
        Text("${selected.estimatedCost}. ${selected.costNote}", style = MaterialTheme.typography.bodySmall)
        Button(onClick = { confirmDelete = true }) { Text("Delete session") }
        LazyColumn(modifier = Modifier.fillMaxWidth().weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            items(selected.turns) { turn ->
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
    if (confirmDelete) {
        AlertDialog(
            onDismissRequest = { confirmDelete = false },
            title = { Text("Delete this session?") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Transcript text and search entries for this session will be removed. Conversational summaries and derived memories are invalidated.")
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(checked = removeCosts, onCheckedChange = { removeCosts = it })
                        Text("Also remove associated local cost records. Otherwise only non-content cost totals are retained.")
                    }
                    Text("Deleting local history does not change provider billing or guarantee provider-side deletion.")
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    confirmDelete = false
                    onDelete(selected.sessionId, removeCosts)
                }) { Text("Delete") }
            },
            dismissButton = {
                TextButton(onClick = { confirmDelete = false }) { Text("Cancel") }
            },
        )
    }
}
