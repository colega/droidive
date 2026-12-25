package dev.droidive.runtime.openai

import dev.droidive.core.domain.TurnId
import dev.droidive.core.protocol.PcmFrame
import dev.droidive.core.protocol.VoiceContextUpdate
import dev.droidive.core.protocol.VoiceEvent
import dev.droidive.core.protocol.VoiceSessionConfig
import java.util.Base64
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject

/**
 * Wire codec for the documented GPT-Live WebSocket protocol. Provider-specific names and payloads
 * never leave this adapter.
 */
object GptLiveProtocol {
    const val MODEL_ID = "gpt-live-1.2"
    const val DEFAULT_ENDPOINT = "wss://api.openai.com/v1/live/sessions"

    fun buildSessionStart(config: VoiceSessionConfig, connectionId: String): String = buildJsonObject {
        put("type", "session.start")
        put("event_id", "evt_start_${connectionId.take(200)}")
        putJsonObject("session") {
            put("model", config.model)
            put("instructions", config.instructions)
            putJsonObject("audio") {
                putJsonObject("format") {
                    put("type", "audio/pcm")
                    put("rate", config.sampleRateHz)
                }
                putJsonObject("output") {
                    put("voice", config.voice)
                }
            }
            if (config.clientDelegation) {
                putJsonObject("delegation") {
                    put("type", "client")
                }
            }
        }
    }.toString()

    fun buildInputAudioAppend(frame: PcmFrame): String {
        val encoded = Base64.getEncoder().encodeToString(frame.bytes)
        return buildJsonObject {
            put("type", "session.input_audio.append")
            put("audio", encoded)
        }.toString()
    }

    /**
     * Application context updates are sent as silent context so the model can use them without
     * being asked to speak. The live contract uses event_id/client_event_id acknowledgements.
     */
    fun buildContextUpdate(update: VoiceContextUpdate): String = buildJsonObject {
        put("type", "session.thinking.append")
        put("delegation_id", JsonNull)
        val content = listOfNotNull(
            update.summary?.let { "Summary: ${it.take(1_200)}" },
            update.pendingTaskSummary?.let { "Pending task: ${it.take(400)}" },
            update.verifiedResults.take(5).takeIf { it.isNotEmpty() }?.let { results ->
                "Verified results: " + results.joinToString("; ") { it.take(200) }
            },
            update.gapMarker?.let { "Context gap: ${it.take(300)}" },
        ).joinToString(" ").ifBlank { "Context updated." }.take(2_000)
        put("content", content)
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
 * bound to one local connection identity. GPT-Live transcript deltas carry no turn identity or
 * completion event, so the decoder groups them into local turns by speaker transitions and close.
 */
class GptLiveWireDecoder(
    private val connectionId: String,
    private val diagnosticRecorder: (String) -> Unit = {},
) {
    private var eventCounter: Long = 0
    private var userTurnCounter: Long = 0
    private var assistantTurnCounter: Long = 0
    private var currentUserTurnId: TurnId? = null
    private var currentAssistantTurnId: TurnId? = null
    private var lastUserTurnId: TurnId? = null
    private var providerSessionId: String? = null
    private var lastUserTranscriptEndMs: Long? = null
    private var lastAssistantTranscriptEndMs: Long? = null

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
        if (type in IGNORED_SERVER_EVENTS) {
            runCatching { diagnosticRecorder("ignored server event type=$type") }
        }

        return when (type) {
            "session.started" -> {
                val session = root["session"] as? JsonObject
                val sessionId = stringField(root, "session_id") ?: session?.let { stringField(it, "id") }
                providerSessionId = sessionId
                val model = stringField(root, "model") ?: session?.let { stringField(it, "model") }
                listOf(VoiceEvent.SessionReady(connectionId, atMs, sessionId, model))
            }

            "session.input_transcript.delta" -> {
                val delta = stringField(root, "delta") ?: stringField(root, "text")
                    ?: return malformed("Input transcript event is missing text.", atMs)
                val startMs = numberField(root, "start_ms")
                val endMs = numberField(root, "end_ms")
                val explicit = turnIdField(root, "input")
                val gapExceeded = currentUserTurnId != null &&
                    startMs != null &&
                    lastUserTranscriptEndMs != null &&
                    startMs - lastUserTranscriptEndMs!! > USER_TURN_GAP_MS
                val needsNewTurn = currentUserTurnId == null ||
                    (explicit != null && explicit != currentUserTurnId) ||
                    gapExceeded
                val events = mutableListOf<VoiceEvent>()
                if (needsNewTurn) {
                    events.addAll(completeUserTurn(atMs))
                    val previousAssistant = currentAssistantTurnId
                    val turnId = explicit ?: TurnId("u${++userTurnCounter}")
                    currentUserTurnId = turnId
                    lastUserTranscriptEndMs = endMs ?: startMs
                    events.add(VoiceEvent.UserSpeechStarted(connectionId, atMs, turnId))
                    if (previousAssistant != null) {
                        currentAssistantTurnId = null
                        events.add(
                            VoiceEvent.AssistantTurnComplete(
                                connectionId,
                                atMs,
                                previousAssistant,
                                interrupted = true,
                            )
                        )
                    }
                } else {
                    if (endMs != null) lastUserTranscriptEndMs = endMs else if (startMs != null) lastUserTranscriptEndMs = startMs
                }
                val turnId = currentUserTurnId ?: return malformed("Input transcript turn is missing.", atMs)
                events.add(VoiceEvent.UserTextDelta(connectionId, atMs, turnId, delta))
                events
            }

            "session.input_transcript.done" -> {
                val turnId = turnIdField(root, "input") ?: currentUserTurnId
                    ?: return malformed("Input transcript completion is missing a turn identity.", atMs)
                if (currentUserTurnId == null) {
                    lastUserTurnId = turnId
                    listOf(VoiceEvent.UserTurnComplete(connectionId, atMs, turnId, finalized = true))
                } else if (currentUserTurnId == turnId) {
                    completeUserTurn(atMs)
                } else {
                    emptyList()
                }
            }

            "session.output_transcript.delta" -> {
                val delta = stringField(root, "delta") ?: stringField(root, "text")
                    ?: return malformed("Output transcript event is missing text.", atMs)
                val startMs = numberField(root, "start_ms")
                val endMs = numberField(root, "end_ms")
                val events = mutableListOf<VoiceEvent>()
                val userTurnEnded = currentUserTurnId != null && (
                    startMs == null ||
                        lastUserTranscriptEndMs == null ||
                        startMs >= lastUserTranscriptEndMs!!
                    )
                if (userTurnEnded) events.addAll(completeUserTurn(atMs))
                val (turnId, turnEvents) = ensureAssistantTurn(atMs, turnIdField(root, "output"), startMs)
                events.addAll(turnEvents)
                events.add(VoiceEvent.AssistantTextDelta(connectionId, atMs, turnId, delta))
                lastAssistantTranscriptEndMs = endMs ?: startMs ?: lastAssistantTranscriptEndMs
                events
            }

            "session.output_audio.delta" -> {
                val encoded = stringField(root, "audio") ?: stringField(root, "delta")
                    ?: return malformed("Output audio event is missing audio data.", atMs)
                val pcm = try {
                    Base64.getDecoder().decode(encoded)
                } catch (_: IllegalArgumentException) {
                    return malformed("Output audio event contained invalid Base64 data.", atMs)
                }
                if (pcm.all { it == 0.toByte() }) return emptyList()
                val (turnId, events) = ensureAssistantTurn(atMs, turnIdField(root, "output"), null)
                events.add(VoiceEvent.AssistantAudioDelta(connectionId, atMs, turnId, pcm))
                events
            }

            "session.output_transcript.done", "session.output.done" -> {
                val explicit = turnIdField(root, "output")
                val turnId = explicit ?: currentAssistantTurnId
                    ?: return malformed("Output completion is missing a turn identity.", atMs)
                if (currentAssistantTurnId == turnId) currentAssistantTurnId = null
                listOf(VoiceEvent.AssistantTurnComplete(connectionId, atMs, turnId))
            }

            "session.delegation.created" -> {
                val events = mutableListOf<VoiceEvent>()
                events.addAll(completeUserTurn(atMs))
                val delegation = root["delegation"] as? JsonObject
                val delegationId = stringField(root, "delegation_id")
                    ?: delegation?.let { stringField(it, "id") }
                    ?: return malformed("Delegation event is missing an identity.", atMs)
                val payload = stringField(root, "payload")
                    ?: root["payload"]?.toString()
                    ?: delegation?.toString()
                events.add(
                    VoiceEvent.DelegationRequested(
                        connectionId,
                        atMs,
                        delegationId,
                        lastUserTurnId,
                        payload,
                    )
                )
                events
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
                val standby = numberField(usage, "paused_seconds") ?: numberField(usage, "standby_seconds")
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
                val events = mutableListOf<VoiceEvent>()
                events.addAll(completeUserTurn(atMs))
                currentAssistantTurnId?.let { turnId ->
                    currentAssistantTurnId = null
                    events.add(VoiceEvent.AssistantTurnComplete(connectionId, atMs, turnId))
                }
                val usage = root["usage"] as? JsonObject
                val seconds = usage?.let { numberField(it, "active_seconds") ?: numberField(it, "seconds") }
                val reason = stringField(root, "reason")
                events.add(
                    VoiceEvent.SessionClosed(
                        connectionId,
                        atMs,
                        graceful = reason != "connection_lost",
                        activeSeconds = seconds,
                    )
                )
                events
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

            in IGNORED_SERVER_EVENTS -> emptyList()

            else -> listOf(error("PROTOCOL", "Unsupported provider event type.", recoverable = true, atMs = atMs))
        }
    }

    private fun completeUserTurn(atMs: Long): List<VoiceEvent> {
        val turnId = currentUserTurnId ?: return emptyList()
        currentUserTurnId = null
        lastUserTurnId = turnId
        return listOf(VoiceEvent.UserTurnComplete(connectionId, atMs, turnId, finalized = true))
    }

    private fun ensureAssistantTurn(atMs: Long, explicit: TurnId?, startMs: Long?): Pair<TurnId, MutableList<VoiceEvent>> {
        val events = mutableListOf<VoiceEvent>()
        val current = currentAssistantTurnId
        val gapExceeded = current != null &&
            explicit == null &&
            startMs != null &&
            lastAssistantTranscriptEndMs != null &&
            startMs - lastAssistantTranscriptEndMs!! > ASSISTANT_TURN_GAP_MS
        if (current != null && (explicit == null || explicit == current) && !gapExceeded) {
            return current to events
        }
        if (current != null) {
            events.add(VoiceEvent.AssistantTurnComplete(connectionId, atMs, current))
            currentAssistantTurnId = null
        }
        val turnId = explicit ?: TurnId("a${++assistantTurnCounter}")
        currentAssistantTurnId = turnId
        events.add(VoiceEvent.AssistantOutputStarted(connectionId, atMs, turnId))
        return turnId to events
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

    private companion object {
        const val USER_TURN_GAP_MS = 1_000L
        const val ASSISTANT_TURN_GAP_MS = 1_500L

        val IGNORED_SERVER_EVENTS = setOf(
            "session.updated",
            "session.input_audio.muted",
            "session.input_audio.unmuted",
            "session.output_audio.fixture.playing",
            "session.output_audio.fixture.played",
            "session.instructions.appended",
            "session.thinking.appended",
            "session.commentary.appended",
            "decision.event",
            "decision.item.created",
            "decision.item.deleted",
            "response.event",
            "info",
            "transport.ringing",
            "transport.answered",
            "transport.failed",
            "session.resumed",
            "session.paused",
        )
    }
}
