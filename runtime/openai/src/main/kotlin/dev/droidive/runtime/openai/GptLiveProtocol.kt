package dev.droidive.runtime.openai

import dev.droidive.core.domain.TurnId
import dev.droidive.core.protocol.PcmFrame
import dev.droidive.core.protocol.VoiceContextUpdate
import dev.droidive.core.protocol.VoiceEvent
import dev.droidive.core.protocol.VoiceSessionConfig
import java.util.Base64
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject

/**
 * Wire codec for the documented GPT-Live WebSocket baseline recorded in the implementation plan.
 * Provider-specific names and payloads never leave this adapter.
 */
object GptLiveProtocol {
    const val MODEL_ID = "gpt-live-1.2"
    const val DEFAULT_ENDPOINT = "wss://api.openai.com/v1/live/sessions"

    fun buildSessionStart(config: VoiceSessionConfig, connectionId: String): String = buildJsonObject {
        put("type", "session.start")
        put("client_connection_id", connectionId)
        put("model", config.model)
        putJsonObject("audio") {
            put("input_format", "pcm16")
            put("output_format", "pcm16")
            put("sample_rate_hz", config.sampleRateHz)
            put("channels", config.channels)
        }
        put("voice", config.voice)
        put("client_delegation", config.clientDelegation)
        put("input_transcription", config.enableInputTranscription)
        put("output_transcription", config.enableOutputTranscription)
        put("instructions", config.instructions)
    }.toString()

    fun buildInputAudioAppend(frame: PcmFrame): String {
        val encoded = Base64.getEncoder().encodeToString(frame.bytes)
        return buildJsonObject {
            put("type", "session.input_audio.append")
            put("audio", encoded)
            put("sample_rate_hz", frame.sampleRateHz)
            put("format", "pcm16")
        }.toString()
    }

    /**
     * Application context updates are bounded client notes. The exact server contract must be
     * confirmed during the separately authorized live evaluation (LV-01).
     */
    fun buildContextUpdate(update: VoiceContextUpdate): String = buildJsonObject {
        put("type", "session.context.update")
        update.summary?.let { put("summary", it.take(2_000)) }
        update.pendingTaskSummary?.let { put("pending_task_summary", it.take(500)) }
        put("verified_results", JsonArray(update.verifiedResults.take(5).map { JsonPrimitive(it.take(300)) }))
        update.gapMarker?.let { put("gap_marker", it.take(300)) }
    }.toString()

    fun buildSessionClose(): String = buildJsonObject {
        put("type", "session.close")
    }.toString()

    fun errorForStatus(status: Int): Pair<String, Boolean> = when (status) {
        401 -> "AUTHENTICATION" to false
        403 -> "PERMISSION" to false
        404 -> "MODEL_UNAVAILABLE" to false
        429 -> "RATE_LIMITED" to true
        in 500..599 -> "CONNECTIVITY" to true
        else -> "UNKNOWN" to false
    }
}

/**
 * Stateful decoder from provider wire events to normalized core events. A single instance is
 * bound to one local connection identity.
 */
class GptLiveWireDecoder(private val connectionId: String) {
    private var eventCounter: Long = 0
    private var lastUserTurnId: TurnId? = null
    private val startedOutputTurns = mutableSetOf<TurnId>()
    private var currentUserTurnId: TurnId? = null
    private var currentAssistantTurnId: TurnId? = null
    private var providerSessionId: String? = null

    fun decode(raw: String, atMs: Long): List<VoiceEvent> {
        val root = try {
            Json.parseToJsonElement(raw) as? JsonObject
        } catch (_: Exception) {
            null
        } ?: return listOf(error("PROTOCOL", "The provider message was not valid JSON.", recoverable = true, atMs = atMs))
        eventCounter += 1
        val type = (root["type"] as? JsonPrimitive)?.content
            ?: return listOf(error("PROTOCOL", "The provider message did not include an event type.", recoverable = true, atMs = atMs))
        val eventId = (root["event_id"] as? JsonPrimitive)?.content ?: "wire-$eventCounter"

        return when (type) {
            "session.started" -> {
                val sessionId = stringField(root, "session_id")
                    ?: (root["session"] as? JsonObject)?.let { stringField(it, "id") }
                providerSessionId = sessionId
                val model = stringField(root, "model")
                    ?: (root["session"] as? JsonObject)?.let { stringField(it, "model") }
                listOf(VoiceEvent.SessionReady(connectionId, atMs, sessionId, model))
            }

            "session.input_transcript.delta" -> {
                val turnId = turnIdField(root, "input") ?: return malformed("Input transcript event is missing a turn identity.", atMs)
                val text = stringField(root, "delta") ?: stringField(root, "text")
                    ?: return malformed("Input transcript event is missing text.", atMs)
                val events = mutableListOf<VoiceEvent>()
                if (currentUserTurnId != turnId) {
                    currentUserTurnId = turnId
                    lastUserTurnId = turnId
                    events.add(VoiceEvent.UserSpeechStarted(connectionId, atMs, turnId))
                }
                events.add(VoiceEvent.UserTextDelta(connectionId, atMs, turnId, text))
                events
            }

            "session.input_transcript.done" -> {
                val turnId = turnIdField(root, "input") ?: currentUserTurnId
                    ?: return malformed("Input transcript completion is missing a turn identity.", atMs)
                currentUserTurnId = null
                lastUserTurnId = turnId
                listOf(VoiceEvent.UserTurnComplete(connectionId, atMs, turnId, finalized = true))
            }

            "session.output_transcript.delta" -> {
                val turnId = turnIdField(root, "output") ?: currentAssistantTurnId
                    ?: return malformed("Output transcript event is missing a turn identity.", atMs)
                val text = stringField(root, "delta") ?: stringField(root, "text")
                    ?: return malformed("Output transcript event is missing text.", atMs)
                currentAssistantTurnId = turnId
                val events = mutableListOf<VoiceEvent>()
                if (startedOutputTurns.add(turnId)) {
                    events.add(VoiceEvent.AssistantOutputStarted(connectionId, atMs, turnId))
                }
                events.add(VoiceEvent.AssistantTextDelta(connectionId, atMs, turnId, text))
                events
            }

            "session.output_audio.delta" -> {
                val turnId = turnIdField(root, "output") ?: currentAssistantTurnId
                val encoded = stringField(root, "audio") ?: stringField(root, "delta")
                    ?: return malformed("Output audio event is missing audio data.", atMs)
                val pcm = try {
                    Base64.getDecoder().decode(encoded)
                } catch (_: IllegalArgumentException) {
                    return malformed("Output audio event contained invalid Base64 data.", atMs)
                }
                val events = mutableListOf<VoiceEvent>()
                if (turnId != null) {
                    currentAssistantTurnId = turnId
                    if (startedOutputTurns.add(turnId)) {
                        events.add(VoiceEvent.AssistantOutputStarted(connectionId, atMs, turnId))
                    }
                }
                events.add(VoiceEvent.AssistantAudioDelta(connectionId, atMs, turnId, pcm))
                events
            }

            "session.output_transcript.done", "session.output.done" -> {
                val turnId = turnIdField(root, "output") ?: currentAssistantTurnId
                    ?: return malformed("Output completion is missing a turn identity.", atMs)
                startedOutputTurns.remove(turnId)
                currentAssistantTurnId = null
                listOf(VoiceEvent.AssistantTurnComplete(connectionId, atMs, turnId))
            }

            "session.delegation.created" -> {
                val delegationId = stringField(root, "delegation_id")
                    ?: (root["delegation"] as? JsonObject)?.let { stringField(it, "id") }
                    ?: return malformed("Delegation event is missing an identity.", atMs)
                val payload = stringField(root, "payload")
                    ?: (root["payload"] as? JsonObject)?.toString()
                    ?: (root["delegation"] as? JsonObject)?.toString()
                listOf(VoiceEvent.DelegationRequested(connectionId, atMs, delegationId, lastUserTurnId, payload))
            }

            "session.commentary.append" -> {
                val text = stringField(root, "delta") ?: stringField(root, "text")
                    ?: return malformed("Commentary event is missing text.", atMs)
                listOf(VoiceEvent.Commentary(connectionId, atMs, text))
            }

            "session.thinking.append" -> emptyList()

            "session.usage.updated" -> {
                val usage = root["usage"] as? JsonObject
                    ?: return malformed("Usage event is missing usage data.", atMs)
                val active = numberField(usage, "active_seconds") ?: numberField(usage, "seconds")
                val standby = numberField(usage, "standby_seconds")
                if (active == null && standby == null) {
                    return malformed("Usage event did not include billable duration.", atMs)
                }
                listOf(
                    VoiceEvent.UsageUpdated(
                        connectionId = connectionId,
                        atMs = atMs,
                        providerSessionId = stringField(root, "session_id") ?: providerSessionId,
                        activeSeconds = active,
                        standbySeconds = standby,
                        final = false,
                        sourceEventId = eventId,
                        sourceEventType = type,
                    )
                )
            }

            "session.closed" -> {
                val usage = root["usage"] as? JsonObject
                val seconds = usage?.let { numberField(it, "seconds") }
                listOf(VoiceEvent.SessionClosed(connectionId, atMs, graceful = true, activeSeconds = seconds))
            }

            "error" -> {
                val errorObj = root["error"] as? JsonObject ?: root
                val code = stringField(errorObj, "code") ?: "UNKNOWN"
                val category = when {
                    code.contains("auth", ignoreCase = true) || code.contains("invalid_api_key", ignoreCase = true) -> "AUTHENTICATION"
                    code.contains("permission", ignoreCase = true) -> "PERMISSION"
                    code.contains("model", ignoreCase = true) -> "MODEL_UNAVAILABLE"
                    code.contains("rate", ignoreCase = true) -> "RATE_LIMITED"
                    else -> "PROTOCOL"
                }
                listOf(error(category, "The provider reported an error.", recoverable = category !in setOf("AUTHENTICATION", "PERMISSION", "MODEL_UNAVAILABLE"), atMs = atMs))
            }

            else -> listOf(error("PROTOCOL", "Unsupported provider event type.", recoverable = true, atMs = atMs))
        }
    }

    private fun malformed(message: String, atMs: Long): List<VoiceEvent> =
        listOf(error("PROTOCOL", message, recoverable = true, atMs = atMs))

    private fun error(category: String, message: String, recoverable: Boolean, atMs: Long): VoiceEvent =
        VoiceEvent.ProviderError(connectionId, atMs, category, message, recoverable)

    private fun stringField(obj: JsonObject, key: String): String? =
        (obj[key] as? JsonPrimitive)?.takeIf { it.isString }?.content

    private fun numberField(obj: JsonObject, key: String): Long? =
        (obj[key] as? JsonPrimitive)?.content?.toDoubleOrNull()?.toLong()

    private fun turnIdField(obj: JsonObject, direction: String): TurnId? {
        val value = stringField(obj, "turn_id")
            ?: stringField(obj, "item_id")
            ?: (obj[direction] as? JsonObject)?.let { stringField(it, "id") }
            ?: (obj[direction] as? JsonObject)?.let { stringField(it, "turn_id") }
        return value?.takeIf { it.isNotBlank() }?.let { TurnId(it) }
    }
}
