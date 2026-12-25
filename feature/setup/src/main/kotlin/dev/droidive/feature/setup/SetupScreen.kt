package dev.droidive.feature.setup

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.unit.dp
import dev.droidive.core.domain.ApiProvider
import dev.droidive.core.domain.CredentialStatus

data class SetupUiState(
    val noticeVersion: Int,
    val acceptedVersion: Int?,
    val acceptedAtLabel: String?,
    val credentialStatus: CredentialStatus,
    val lastValidatedLabel: String?,
    val message: String?,
    val microphoneGranted: Boolean,
    val notificationsGranted: Boolean,
    val accessibilityEnabled: Boolean,
    val overlayGranted: Boolean = false,
    val deviceLocked: Boolean,
    val canStartVoice: Boolean,
    val canControlOtherApps: Boolean,
    val saving: Boolean = false,
    val provider: ApiProvider = ApiProvider.OPENAI,
    val storedProvider: ApiProvider? = null,
)

data class SetupCallbacks(
    val onAcceptNotice: () -> Unit,
    val onDeclineNotice: () -> Unit,
    val onSaveCredential: (String) -> Unit,
    val onValidateCredential: () -> Unit,
    val onDeleteCredential: () -> Unit,
    val onRequestMicrophone: () -> Unit,
    val onRequestNotifications: () -> Unit,
    val onOpenAccessibilitySettings: () -> Unit,
    val onOpenOverlaySettings: () -> Unit = {},
    val onOpenNotificationSettings: () -> Unit,
    val onDismissMessage: () -> Unit,
    val onSelectProvider: (ApiProvider) -> Unit = {},
)

@Composable
fun SetupScreen(state: SetupUiState, callbacks: SetupCallbacks) {
    var apiKeyInput by remember { mutableStateOf("") }
    var reveal by remember { mutableStateOf(false) }
    var confirmDelete by remember { mutableStateOf(false) }
    val uriHandler = LocalUriHandler.current
    val providerLabel = when (state.provider) {
        ApiProvider.OPENAI -> "OpenAI"
        ApiProvider.OPENROUTER -> "OpenRouter"
    }
    val keyManagementUrl = when (state.provider) {
        ApiProvider.OPENAI -> "https://platform.openai.com/api-keys"
        ApiProvider.OPENROUTER -> "https://openrouter.ai/settings/keys"
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Text("DroiDive setup", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)

        Card(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Informed notice", style = MaterialTheme.typography.titleMedium)
                Text(
                    "DroiDive uses AI that may misunderstand speech, choose the wrong control, or misclassify an action. " +
                        "It can transmit your voice, relevant conversation context, and information exposed by other apps to the selected AI provider (OpenAI or OpenRouter, which may route requests to other model providers). " +
                        "When enabled, accessibility access can read and interact with other applications. Sensitive actions require " +
                        "your approval, but mistakes remain possible. Keep control of your device and review uncertain results. " +
                        "Your own API account may incur charges."
                )
                val accepted = state.acceptedVersion == state.noticeVersion
                Text(
                    if (accepted) "Accepted notice version ${state.noticeVersion}" + (state.acceptedAtLabel?.let { " at $it" } ?: "")
                    else "Notice version ${state.noticeVersion} has not been accepted.",
                    style = MaterialTheme.typography.bodySmall,
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(onClick = callbacks.onAcceptNotice, enabled = !accepted) { Text("Accept and continue") }
                    OutlinedButton(onClick = callbacks.onDeclineNotice) { Text("Decline") }
                }
                TextButton(onClick = { uriHandler.openUri("https://developers.openai.com/api/docs/guides/your-data") }) {
                    Text("Review data and permissions")
                }
            }
        }

        Card(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Personal API key", style = MaterialTheme.typography.titleMedium)
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    ApiProvider.values().forEach { provider ->
                        val label = when (provider) {
                            ApiProvider.OPENAI -> "OpenAI"
                            ApiProvider.OPENROUTER -> "OpenRouter"
                        }
                        Row(
                            modifier = Modifier.selectable(
                                selected = state.provider == provider,
                                role = Role.RadioButton,
                                onClick = { callbacks.onSelectProvider(provider) },
                            ),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            RadioButton(
                                selected = state.provider == provider,
                                onClick = null,
                            )
                            Text(label)
                        }
                    }
                }
                Text(
                    "Your key is stored only on this device using Android Keystore encryption. A password field is not protection " +
                        "against a compromised device or a malicious input method. You can replace or delete the key at any time.",
                    style = MaterialTheme.typography.bodySmall,
                )
                OutlinedTextField(
                    value = apiKeyInput,
                    onValueChange = { value -> if (value.length <= 512) apiKeyInput = value },
                    label = { Text("$providerLabel API key") },
                    singleLine = true,
                    visualTransformation = if (reveal) VisualTransformation.None else PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                    modifier = Modifier.fillMaxWidth(),
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    TextButton(onClick = { reveal = !reveal }) {
                        Text(if (reveal) "Hide key" else "Temporarily reveal")
                    }
                    TextButton(onClick = { uriHandler.openUri(keyManagementUrl) }) {
                        Text("Manage keys at $providerLabel")
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(
                        onClick = {
                            callbacks.onSaveCredential(apiKeyInput)
                            apiKeyInput = ""
                            reveal = false
                        },
                        enabled = !state.saving,
                    ) {
                        Text(if (state.credentialStatus == CredentialStatus.NOT_CONFIGURED) "Save key" else "Replace key")
                    }
                    OutlinedButton(
                        onClick = callbacks.onValidateCredential,
                        enabled = state.credentialStatus != CredentialStatus.NOT_CONFIGURED && !state.saving,
                    ) { Text("Validate key") }
                    TextButton(
                        onClick = { confirmDelete = true },
                        enabled = state.credentialStatus != CredentialStatus.NOT_CONFIGURED && !state.saving,
                    ) { Text("Delete key") }
                }
                if (state.storedProvider != null && state.storedProvider != state.provider) {
                    val storedLabel = when (state.storedProvider) {
                        ApiProvider.OPENAI -> "OpenAI"
                        ApiProvider.OPENROUTER -> "OpenRouter"
                    }
                    Text(
                        "The saved key belongs to $storedLabel. Save a new $providerLabel key to switch providers.",
                        style = MaterialTheme.typography.bodyMedium,
                    )
                }
                Text(
                    "Credential status: " + when (state.credentialStatus) {
                        CredentialStatus.NOT_CONFIGURED -> "Not configured"
                        CredentialStatus.SAVED_NOT_VERIFIED -> "Saved, not verified"
                        CredentialStatus.VERIFIED -> "Verified"
                        CredentialStatus.REJECTED -> "Rejected"
                    } + (state.lastValidatedLabel?.let { " ($it)" } ?: ""),
                    style = MaterialTheme.typography.bodyMedium,
                )
                Text(
                    "If exposure is suspected, revoke or rotate the key in your $providerLabel account, inspect account usage, " +
                        "review spending controls, then save a replacement here. Deleting this key does not revoke it at $providerLabel.",
                    style = MaterialTheme.typography.bodySmall,
                )
            }
        }

        Card(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Android capabilities", style = MaterialTheme.typography.titleMedium)
                CapabilityRow("Microphone", state.microphoneGranted, callbacks.onRequestMicrophone, "Grant microphone")
                CapabilityRow(
                    "Notifications",
                    state.notificationsGranted,
                    callbacks.onRequestNotifications,
                    "Grant notifications",
                )
                 CapabilityRow(
                    "Accessibility interface access",
                    state.accessibilityEnabled,
                    callbacks.onOpenAccessibilitySettings,
                    "Open accessibility settings",
                )
                CapabilityRow(
                    "Display over other apps",
                    state.overlayGranted,
                    callbacks.onOpenOverlaySettings,
                    "Open overlay settings",
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = callbacks.onOpenNotificationSettings) { Text("Notification settings") }
                }
                Text(
                    "Device locked: " + if (state.deviceLocked) "yes (screen control suspended)" else "no",
                    style = MaterialTheme.typography.bodySmall,
                )
                Text(
                    "Voice session ready: " + if (state.canStartVoice) "yes" else "no — consent, credential, and permissions are required.",
                    style = MaterialTheme.typography.bodySmall,
                )
                Text(
                    "Screen control ready: " + if (state.canControlOtherApps) "yes" else "no",
                    style = MaterialTheme.typography.bodySmall,
                )
            }
        }

        state.message?.let { message ->
            Card(
                modifier = Modifier.fillMaxWidth(),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
            ) {
                Column(modifier = Modifier.padding(14.dp)) {
                    Text(message)
                    Spacer(modifier = Modifier.height(4.dp))
                    TextButton(onClick = callbacks.onDismissMessage) { Text("Dismiss") }
                }
            }
        }

        Text(
            "DroiDive is a personal, owner-controlled assistant. Automated accessibility control may not be suitable " +
                "for public distribution. Never use it while driving.",
            style = MaterialTheme.typography.bodySmall,
        )
    }

    if (confirmDelete) {
        AlertDialog(
            onDismissRequest = { confirmDelete = false },
            title = { Text("Delete personal API key?") },
            text = {
                Text("DroiDive will delete the encrypted key from this device. Transcripts and memories are kept unless you delete them separately.")
            },
            confirmButton = {
                TextButton(onClick = {
                    confirmDelete = false
                    callbacks.onDeleteCredential()
                }) { Text("Delete key") }
            },
            dismissButton = {
                TextButton(onClick = { confirmDelete = false }) { Text("Cancel") }
            },
        )
    }
}

@Composable
private fun CapabilityRow(label: String, granted: Boolean, onRequest: () -> Unit, actionLabel: String) {
    Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
        Column(modifier = Modifier.weight(1f)) {
            Text(label, fontWeight = FontWeight.Medium)
            Text(if (granted) "Available" else "Not available", style = MaterialTheme.typography.bodySmall)
        }
        if (!granted) {
            OutlinedButton(onClick = onRequest) { Text(actionLabel) }
        }
    }
}
