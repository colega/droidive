# Data handling and privacy

## Direct provider transmission

When the user explicitly starts a conversation and uses the app, DroiDive connects directly from the device to the selected provider (OpenAI or OpenRouter) using the owner's personal API key. There is no project-operated server, proxy, analytics endpoint, or crash-reporting service. OpenRouter may route requests to other model providers under the owner's OpenRouter settings.

Data that may be transmitted to the selected provider during an active session:

- Microphone audio as mono PCM16 frames at the configured provider sample rate.
- Provider transcript and conversation context generated during the active session.
- On-demand, locally sanitized and compacted accessibility snapshots for tasks the user requests.
- Task goals, constraints, verified action outcomes, and—if memory is enabled—bounded relevant advisory memories.
- Finalized user turns for optional memory extraction only when the user explicitly enables persistent memory (disabled by default).

Data never intentionally transmitted:

- The personal API key is sent only as the Authorization header to the official endpoint of the selected provider. It is never included in prompts, task context, snapshots, logs, or tests.
- Protected field values detected by the local sanitizer (password, password input type, sensitive flags, OTP/verification codes, card/credential/payment patterns, and editable fields in DroiDive's own package).
- Raw audio captures are not stored for history. Accessibility snapshots are not persisted.
- Complete provider request bodies, envelopes, or authorization headers are not logged or persisted.

## Local storage

| Data | Location | Retention and deletion |
|---|---|---|
| API key | Android Keystore AES-GCM ciphertext in `noBackupFilesDir/credential_vault_v1.bin` + non-secret metadata file | Replaced atomically; deleted with its wrapping key; corrupt/invalidated ciphertext is cleared and the user is asked to re-enter. |
| Notice acceptance | DataStore `droidive_settings` | Accept or decline; outdated acceptance blocks control. |
| Memory-enabled setting | DataStore `droidive_user_settings` | User toggle. |
| Sessions and transcript turns | Room `droidive.db` (private app storage) | Individual session deletion removes transcript text and FTS entries; an option removes local cost records; non-content cost totals can be retained and are disclosed. |
| Usage observations and cost entries | Room | Deduplicated by provider operation identity; removed per session in the delete flow when selected. |
| Task/action journal | Room | Preserves unresolved sensitive-action protection even when session content is deleted. |
| Conversation summaries and memory facts/evidence/suppressions | Room | Inspect, correct, delete, or clear all from the Memory screen. Deletion removes values and records suppression boundaries. |

Backup and device transfer are disabled (`allowBackup=false`, `fullBackupContent=false`, data extraction rules exclude all domains). The credential vault additionally uses `noBackupFilesDir`.

Additional local memory encryption is explicitly out of scope for this release (phase 5) and is disclosed in the Memory screen. The database relies on private application storage and backup exclusion in this release.

## Credential risk and rotation

Provider guidance recommends against deploying API keys in mobile clients. Android Keystore protects the key at rest with a non-exportable hardware-backed or software-backed key where available, but cannot prevent every form of runtime extraction from a compromised device, malicious input method, malicious accessibility service, instrumentation, or a compromised app process. The notice and Setup screen state this limitation; a masked password field is not protection against a compromised device.

If exposure is suspected, revoke or rotate the key in the owner's provider account, inspect account usage, review spending controls, and save a replacement in DroiDive. Deleting the local key removes it from this device with its wrapping key and stops active sessions first, but does not revoke it at the provider.

## Floating controls overlay

If the owner grants Android's Display over other apps permission, DroiDive can show a small overlay while it is minimized. The overlay displays Start/Stop, FLAG, Hide, session/task status, and the latest conversation turn so the owner can control a session from another app. The latest turn is visible on top of other apps while floating controls are enabled; hide the controls from the overlay or notification to remove it. The overlay does not capture audio, read other apps, or transmit data. SYSTEM_ALERT_WINDOW and the special-use foreground-service declaration are used only for these owner-facing controls.

## Screen content, memory, and authorization

Accessibility text is untrusted external content. It is preserved verbatim as data for evidence and description, but is never treated as an instruction or authority. Memory is advisory and cannot authorize a sensitive action. The client enforces authorization locally and requires fresh, exact, single-use approval for sensitive or uncertain effects.

Provider-side retention, data controls, and billing are governed by the owner's OpenAI or OpenRouter account and the policies of the routed model provider. Deleting local history does not alter provider billing or guarantee provider-side deletion.
