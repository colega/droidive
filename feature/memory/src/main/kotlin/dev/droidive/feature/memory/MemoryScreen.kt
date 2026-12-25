package dev.droidive.feature.memory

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
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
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

data class MemoryFactUi(
    val id: String,
    val predicate: String,
    val relationship: String?,
    val value: String,
    val provenanceLabel: String,
    val sourceType: String,
    val firstObservedLabel: String,
    val lastConfirmedLabel: String,
    val evidenceSummary: String,
)

data class MemoryUiState(
    val memoryEnabled: Boolean,
    val facts: List<MemoryFactUi> = emptyList(),
    val message: String? = null,
)

data class MemoryCallbacks(
    val onToggleMemory: (Boolean) -> Unit,
    val onCorrectFact: (String, String) -> Unit,
    val onDeleteFact: (String) -> Unit,
    val onClearAll: () -> Unit,
    val onDismissMessage: () -> Unit,
)

@Composable
fun MemoryScreen(state: MemoryUiState, callbacks: MemoryCallbacks) {
    var editFact by remember { mutableStateOf<MemoryFactUi?>(null) }
    var editValue by remember { mutableStateOf("") }
    var deleteFact by remember { mutableStateOf<MemoryFactUi?>(null) }
    var confirmClear by remember { mutableStateOf(false) }

    Column(modifier = Modifier.fillMaxSize().padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text("Memory", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
        Card(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("Allow persistent memory", fontWeight = FontWeight.Medium)
                        Text(
                            "Preferences, relationships, and habits may be stored with provenance. Memories are advisory only " +
                                "and can never authorize a sensitive action.",
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                    Switch(checked = state.memoryEnabled, onCheckedChange = callbacks.onToggleMemory)
                }
                OutlinedButton(onClick = { confirmClear = true }) { Text("Clear all memory") }
                Text(
                    "Memory is stored only in private app storage. Local encryption at rest is not included in this release.",
                    style = MaterialTheme.typography.bodySmall,
                )
            }
        }
        state.message?.let { message ->
            Text(message)
            TextButton(onClick = callbacks.onDismissMessage) { Text("Dismiss") }
        }
        if (state.facts.isEmpty()) {
            Text("No stored memories.", style = MaterialTheme.typography.bodySmall)
        } else {
            LazyColumn(modifier = Modifier.fillMaxWidth().weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                items(state.facts, key = { it.id }) { fact ->
                    Card(modifier = Modifier.fillMaxWidth()) {
                        Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text(
                                fact.predicate.replace('_', ' ') + (fact.relationship?.let { " ($it)" } ?: ""),
                                fontWeight = FontWeight.Medium,
                            )
                            Text(fact.value, style = MaterialTheme.typography.bodyLarge)
                            Text(
                                "${if (fact.sourceType == "explicit_statement") "Explicit" else "Inferred"} · ${fact.provenanceLabel}",
                                style = MaterialTheme.typography.bodySmall,
                            )
                            Text("First observed: ${fact.firstObservedLabel} · Last confirmed: ${fact.lastConfirmedLabel}", style = MaterialTheme.typography.bodySmall)
                            Text(fact.evidenceSummary, style = MaterialTheme.typography.bodySmall)
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                OutlinedButton(onClick = {
                                    editFact = fact
                                    editValue = fact.value
                                }) { Text("Correct") }
                                TextButton(onClick = { deleteFact = fact }) { Text("Delete") }
                            }
                        }
                    }
                }
            }
        }
    }

    editFact?.let { fact ->
        AlertDialog(
            onDismissRequest = { editFact = null },
            title = { Text("Correct memory") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Create an authoritative replacement for “${fact.predicate.replace('_', ' ')}”.")
                    OutlinedTextField(
                        value = editValue,
                        onValueChange = { editValue = it.take(500) },
                        label = { Text("New value") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    val value = editValue.trim()
                    if (value.isNotEmpty()) callbacks.onCorrectFact(fact.id, value)
                    editFact = null
                }) { Text("Save correction") }
            },
            dismissButton = { TextButton(onClick = { editFact = null }) { Text("Cancel") } },
        )
    }

    deleteFact?.let { fact ->
        AlertDialog(
            onDismissRequest = { deleteFact = null },
            title = { Text("Delete memory?") },
            text = { Text("The stored value is removed and historical sources are suppressed so it is not learned again automatically.") },
            confirmButton = {
                TextButton(onClick = {
                    callbacks.onDeleteFact(fact.id)
                    deleteFact = null
                }) { Text("Delete") }
            },
            dismissButton = { TextButton(onClick = { deleteFact = null }) { Text("Cancel") } },
        )
    }

    if (confirmClear) {
        AlertDialog(
            onDismissRequest = { confirmClear = false },
            title = { Text("Clear all memory?") },
            text = { Text("All stored facts and summaries are removed and a cutoff prevents automatic re-extraction from older transcripts.") },
            confirmButton = {
                Button(onClick = {
                    callbacks.onClearAll()
                    confirmClear = false
                }) { Text("Clear all") }
            },
            dismissButton = { TextButton(onClick = { confirmClear = false }) { Text("Cancel") } },
        )
    }
}
