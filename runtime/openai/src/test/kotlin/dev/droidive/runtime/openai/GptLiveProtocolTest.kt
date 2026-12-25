package dev.droidive.runtime.openai

import dev.droidive.core.domain.TurnId
import dev.droidive.core.protocol.PcmFrame
import dev.droidive.core.protocol.VoiceContextUpdate
import dev.droidive.core.protocol.VoiceEvent
import dev.droidive.core.protocol.VoiceSessionConfig
import java.io.File
import java.util.Base64
import kotlinx.serialization.json.Json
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
        assertTrue(delegation.payload!!.contains("Morgan Example"))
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
        val missingTurn = decoder.decode("""{"type":"session.input_transcript.delta","delta":"hello"}""", 20).single()
        assertTrue(missingTurn is VoiceEvent.ProviderError)
        // Realtime API event names must not be silently applied to GPT-Live.
        val realtime = decoder.decode("""{"type":"response.audio.delta","delta":"AAECAw=="}""", 30).single()
        assertTrue(realtime is VoiceEvent.ProviderError)
        assertTrue((realtime as VoiceEvent.ProviderError).message.isNotBlank())
    }

    @Test
    fun clientMessagesFollowTheDocumentedBaselineShape() {
        val config = VoiceSessionConfig()
        val start = Json.parseToJsonElement(GptLiveProtocol.buildSessionStart(config, "c1")).jsonObject
        assertEquals("session.start", start["type"]!!.jsonPrimitive.content)
        assertEquals("gpt-live-1.2", start["model"]!!.jsonPrimitive.content)
        assertTrue(start["client_delegation"]!!.jsonPrimitive.content.toBoolean())
        assertEquals("24000", start["audio"]!!.jsonObject["sample_rate_hz"]!!.jsonPrimitive.content)
        val audio = Json.parseToJsonElement(GptLiveProtocol.buildInputAudioAppend(PcmFrame(byteArrayOf(1, 2, 3), 24_000, 1))).jsonObject
        assertEquals("session.input_audio.append", audio["type"]!!.jsonPrimitive.content)
        assertEquals("24000", audio["sample_rate_hz"]!!.jsonPrimitive.content)
        assertArrayEquals(byteArrayOf(1, 2, 3), Base64.getDecoder().decode(audio["audio"]!!.jsonPrimitive.content))
        val context = Json.parseToJsonElement(
            GptLiveProtocol.buildContextUpdate(VoiceContextUpdate(summary = "s".repeat(5_000), gapMarker = "gap"))
        ).jsonObject
        assertEquals("session.context.update", context["type"]!!.jsonPrimitive.content)
        assertEquals(2_000, context["summary"]!!.jsonPrimitive.content.length)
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
