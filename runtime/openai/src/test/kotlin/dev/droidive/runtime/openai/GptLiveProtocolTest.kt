package dev.droidive.runtime.openai

import dev.droidive.core.domain.TurnId
import dev.droidive.core.protocol.PcmFrame
import dev.droidive.core.protocol.VoiceContextUpdate
import dev.droidive.core.protocol.VoiceEvent
import dev.droidive.core.protocol.VoiceSessionConfig
import java.io.File
import java.util.Base64
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GptLiveProtocolTest {
    private fun fixtureFile(name: String): File {
        val candidates = listOf(File("../../verification/fixtures/$name"), File("verification/fixtures/$name"))
        return candidates.first { it.exists() }
    }

    @Test
    fun wireFixtureNormalizesToCoreEventsWithoutLeakingThinking() {
        val decoder = GptLiveWireDecoder("c1")
        val events = fixtureFile("gpt_live_events.jsonl").readLines()
            .filter { it.isNotBlank() }
            .flatMapIndexed { index, line -> decoder.decode(line, index * 100L) }

        val ready = events.filterIsInstance<VoiceEvent.SessionReady>().single()
        assertEquals("ps-1", ready.providerSessionId)
        assertEquals("gpt-live-1.2", ready.resolvedModel)
        assertTrue(events.any { it is VoiceEvent.UserSpeechStarted && it.turnId == TurnId("u1") })
        val inputText = events.filterIsInstance<VoiceEvent.UserTextDelta>().joinToString("") { it.text }
        assertEquals("Write a message to Morgan Example saying hello.", inputText)
        assertTrue(events.any { it is VoiceEvent.UserTurnComplete && it.turnId == TurnId("u1") && it.finalized })
        val delegation = events.filterIsInstance<VoiceEvent.DelegationRequested>().single()
        assertEquals("d1", delegation.delegationId)
        assertEquals(TurnId("u1"), delegation.associatedUserTurnId)
        assertTrue(delegation.payload!!.contains("client"))
        assertEquals(1, events.count { it is VoiceEvent.AssistantOutputStarted })
        val outputText = events.filterIsInstance<VoiceEvent.AssistantTextDelta>().joinToString("") { it.text }
        assertEquals("I'll prepare a draft.", outputText)
        val audio = events.filterIsInstance<VoiceEvent.AssistantAudioDelta>().single()
        assertArrayEquals(byteArrayOf(0, 1, 2, 3), audio.pcm)
        assertTrue(events.any { it is VoiceEvent.AssistantTurnComplete && it.turnId == TurnId("a1") })
        assertEquals("I'll check.", events.filterIsInstance<VoiceEvent.Commentary>().single().text)
        assertFalse(events.any { it is VoiceEvent.ProviderError })
        assertFalse(events.joinToString().contains("Synthetic internal planning text"))
        val usage = events.filterIsInstance<VoiceEvent.UsageUpdated>().single()
        assertEquals(45L, usage.activeSeconds)
        assertEquals("ps-1", usage.providerSessionId)
        val closed = events.filterIsInstance<VoiceEvent.SessionClosed>().single()
        assertEquals(60L, closed.activeSeconds)
        assertTrue(closed.graceful)
    }

    @Test
    fun malformedUnknownAndRealtimeEventNamesBecomeSanitizedProtocolErrors() {
        val decoder = GptLiveWireDecoder("c1")
        val malformed = decoder.decode("{not-json", 10).single()
        assertTrue(malformed is VoiceEvent.ProviderError)
        assertEquals("PROTOCOL", (malformed as VoiceEvent.ProviderError).category)
        val input = decoder.decode("""{"type":"session.input_transcript.delta","delta":"hello"}""", 20)
        assertTrue(input.any { it is VoiceEvent.UserSpeechStarted })
        assertTrue(input.any { it is VoiceEvent.UserTextDelta })
        // Realtime API event names must not be silently applied to GPT-Live.
        val realtime = decoder.decode("""{"type":"response.audio.delta","delta":"AAECAw=="}""", 30).single()
        assertTrue(realtime is VoiceEvent.ProviderError)
        assertTrue((realtime as VoiceEvent.ProviderError).message.isNotBlank())
    }

    @Test
    fun silentOutputAudioAndOverlappingTranscriptsDoNotFragmentTurns() {
        val decoder = GptLiveWireDecoder("c1")
        val silent = decoder.decode("""{"type":"session.output_audio.delta","delta":"AAAA"}""", 10)
        assertTrue(silent.isEmpty())

        val u1 = decoder.decode(
            """{"type":"session.input_transcript.delta","delta":"Hola","start_ms":100,"end_ms":400}""",
            100,
        )
        val a1 = decoder.decode(
            """{"type":"session.output_transcript.delta","delta":"Hola","start_ms":300,"end_ms":500}""",
            300,
        )
        val u2 = decoder.decode(
            """{"type":"session.input_transcript.delta","delta":" me escuchas","start_ms":450,"end_ms":900}""",
            450,
        )
        val a2 = decoder.decode(
            """{"type":"session.output_transcript.delta","delta":"Si","start_ms":1000,"end_ms":1200}""",
            1000,
        )
        val all = u1 + a1 + u2 + a2
        assertEquals(1, all.count { it is VoiceEvent.UserSpeechStarted })
        assertEquals("Hola me escuchas", all.filterIsInstance<VoiceEvent.UserTextDelta>().joinToString("") { it.text })
        val userComplete = all.filterIsInstance<VoiceEvent.UserTurnComplete>()
        assertEquals(1, userComplete.size)
        assertEquals(TurnId("u1"), userComplete.single().turnId)
        assertEquals(1, all.count { it is VoiceEvent.AssistantOutputStarted })
    }

    @Test
    fun errorAndIgnoredServerEventsAreClassifiedWithoutBreakingTheSession() {
        val diagnostics = mutableListOf<String>()
        val decoder = GptLiveWireDecoder("c1") { diagnostics.add(it) }
        val auth = decoder.decode("""{"type":"error","error":{"code":"invalid_api_key","message":"x"}}""", 10).single()
        assertTrue(auth is VoiceEvent.ProviderError)
        assertEquals("AUTHENTICATION", (auth as VoiceEvent.ProviderError).category)
        assertFalse(auth.recoverable)

        val rate = decoder.decode("""{"type":"error","error":{"code":"rate_limit_exceeded"}}""", 20).single() as VoiceEvent.ProviderError
        assertEquals("RATE_LIMITED", rate.category)
        assertTrue(rate.recoverable)

        val protocol = decoder.decode("""{"type":"error","error":{"code":"invalid_json"}}""", 30).single() as VoiceEvent.ProviderError
        assertEquals("PROTOCOL", protocol.category)
        assertTrue(protocol.recoverable)

        assertTrue(decoder.decode("""{"type":"session.updated","event_id":"ignored"}""", 40).isEmpty())
        assertTrue(diagnostics.any { it.contains("session.updated") })
        val unsupported = decoder.decode("""{"type":"response.audio.delta","delta":"AAAA"}""", 50).single()
        assertTrue(unsupported is VoiceEvent.ProviderError)
    }

    @Test
    fun timingGapsSplitTurnsAndUsageAndCloseFinalizeOpenTurns() {
        val decoder = GptLiveWireDecoder("c1")
        val events = mutableListOf<VoiceEvent>()
        events += decoder.decode("""{"type":"session.started","event_id":"e0","session":{"id":"ps-1","model":"gpt-live-1.2"}}""", 0)
        events += decoder.decode("""{"type":"session.input_transcript.delta","delta":"Hola","start_ms":0,"end_ms":100}""", 100)
        events += decoder.decode("""{"type":"session.input_transcript.delta","delta":"Adios","start_ms":1200,"end_ms":1300}""", 1200)
        events += decoder.decode("""{"type":"session.output_transcript.delta","delta":"Hola","start_ms":1400,"end_ms":1500}""", 1400)
        events += decoder.decode("""{"type":"session.output_transcript.delta","delta":"Adios","start_ms":3200,"end_ms":3300}""", 3200)
        events += decoder.decode("""{"type":"session.usage.updated","event_id":"u1","usage":{"active_seconds":45,"paused_seconds":5}}""", 3400)
        events += decoder.decode("""{"type":"session.closed","event_id":"c1","reason":"close_requested","usage":{"seconds":60}}""", 3500)

        assertEquals(2, events.count { it is VoiceEvent.UserSpeechStarted })
        assertEquals(2, events.count { it is VoiceEvent.UserTurnComplete })
        assertEquals(2, events.count { it is VoiceEvent.AssistantOutputStarted })
        assertEquals(2, events.count { it is VoiceEvent.AssistantTurnComplete })
        val usage = events.filterIsInstance<VoiceEvent.UsageUpdated>().single()
        assertEquals(45L, usage.activeSeconds)
        assertEquals(5L, usage.standbySeconds)
        val closed = events.filterIsInstance<VoiceEvent.SessionClosed>().single()
        assertEquals(60L, closed.activeSeconds)
        assertTrue(closed.graceful)
    }

    @Test
    fun clientMessagesFollowTheDocumentedBaselineShape() {
        val config = VoiceSessionConfig()
        val start = Json.parseToJsonElement(GptLiveProtocol.buildSessionStart(config, "c1")).jsonObject
        assertEquals("session.start", start["type"]!!.jsonPrimitive.content)
        val session = start["session"]!!.jsonObject
        assertEquals("gpt-live-1.2", session["model"]!!.jsonPrimitive.content)
        assertEquals("client", session["delegation"]!!.jsonObject["type"]!!.jsonPrimitive.content)
        assertEquals("24000", session["audio"]!!.jsonObject["format"]!!.jsonObject["rate"]!!.jsonPrimitive.content)
        assertEquals("audio/pcm", session["audio"]!!.jsonObject["format"]!!.jsonObject["type"]!!.jsonPrimitive.content)
        val audio = Json.parseToJsonElement(GptLiveProtocol.buildInputAudioAppend(PcmFrame(byteArrayOf(1, 2, 3), 24_000, 1))).jsonObject
        assertEquals("session.input_audio.append", audio["type"]!!.jsonPrimitive.content)
        assertEquals(setOf("type", "audio"), audio.keys)
        assertArrayEquals(byteArrayOf(1, 2, 3), Base64.getDecoder().decode(audio["audio"]!!.jsonPrimitive.content))
        val context = Json.parseToJsonElement(
            GptLiveProtocol.buildContextUpdate(VoiceContextUpdate(summary = "s".repeat(5_000), gapMarker = "gap"))
        ).jsonObject
        assertEquals("session.thinking.append", context["type"]!!.jsonPrimitive.content)
        assertEquals(JsonNull, context["delegation_id"])
        assertTrue(context["content"]!!.jsonPrimitive.content.length <= 2_000)
        assertEquals("session.close", Json.parseToJsonElement(GptLiveProtocol.buildSessionClose()).jsonObject["type"]!!.jsonPrimitive.content)
    }

    @Test
    fun transportWithoutCredentialFailsFasterWithoutNetworkAndWithoutLeakingInput() = kotlinx.coroutines.runBlocking {
        val transport = OpenAiGptLiveTransport(credentialProvider = { null })
        val result = transport.connect(VoiceSessionConfig(), "c1")
        assertTrue(result is dev.droidive.core.protocol.ConnectionResult.Failure)
        val failure = result as dev.droidive.core.protocol.ConnectionResult.Failure
        assertEquals(dev.droidive.core.protocol.FailureCategory.AUTHENTICATION, failure.category)
        assertFalse(failure.retryable)
        assertTrue(failure.sanitizedMessage.contains("API key"))
    }
}
