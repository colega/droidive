package dev.droidive.runtime.openai

import dev.droidive.core.protocol.ConnectionResult
import dev.droidive.core.protocol.FailureCategory
import dev.droidive.core.protocol.VoiceSessionConfig
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class OpenAiGptLiveTransportTest {
    private lateinit var server: MockWebServer
    @Volatile private var serverSocket: WebSocket? = null

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
    }

    @After
    fun tearDown() {
        runCatching { serverSocket?.close(1000, null) }
        serverSocket = null
        server.shutdown()
    }

    private fun endpoint(): String = server.url("/v1/live/sessions").toString().replaceFirst("http://", "ws://")

    private fun upgradeListener(onOpenBlock: (WebSocket, Response) -> Unit): WebSocketListener =
        object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                serverSocket = webSocket
                onOpenBlock(webSocket, response)
            }

            override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                webSocket.close(1000, null)
            }
        }

    @Test
    fun connectSendsAuthAndSessionStartAndCompletesOnSessionStarted() = runBlocking {
        val receivedStart = CompletableDeferred<String>()
        server.enqueue(
            MockResponse().withWebSocketUpgrade(object : WebSocketListener() {
                override fun onOpen(webSocket: WebSocket, response: Response) {
                    serverSocket = webSocket
                    webSocket.send("""{"type":"session.started","event_id":"e1","session":{"id":"ps-1","model":"gpt-live-1.2"}}""")
                }

                override fun onMessage(webSocket: WebSocket, text: String) {
                    receivedStart.complete(text)
                }

                override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                    webSocket.close(1000, null)
                }
            })
        )
        val transport = OpenAiGptLiveTransport(
            credentialProvider = { "synthetic-key" },
            endpoint = endpoint(),
        )
        val result = withTimeout(2_000) { transport.connect(VoiceSessionConfig(), "c1") }
        assertTrue(result is ConnectionResult.Connected)
        assertEquals("ps-1", (result as ConnectionResult.Connected).providerSessionId)
        val start = receivedStart.await()
        assertTrue(start.contains("\"type\":\"session.start\""))
        assertTrue(start.contains("\"model\":\"gpt-live-1.2\""))
        assertFalse(start.contains("synthetic-key"))

        val upgrade = server.takeRequest(2, TimeUnit.SECONDS)
        assertEquals("/v1/live/sessions", upgrade!!.path)
        assertEquals("Bearer synthetic-key", upgrade.getHeader("Authorization"))
        transport.close(graceful = false)
        Unit
    }

    @Test
    fun providerErrorBeforeSessionStartedFailsFastAndClassifiesAuthentication() = runBlocking {
        server.enqueue(
            MockResponse().withWebSocketUpgrade(upgradeListener { webSocket, _ ->
                webSocket.send("""{"type":"error","event_id":"e1","error":{"code":"invalid_api_key","message":"rejected"}}""")
            })
        )
        val transport = OpenAiGptLiveTransport(
            credentialProvider = { "synthetic-key" },
            endpoint = endpoint(),
        )
        val result = withTimeout(2_000) { transport.connect(VoiceSessionConfig(), "c1") }
        assertTrue(result is ConnectionResult.Failure)
        val failure = result as ConnectionResult.Failure
        assertEquals(FailureCategory.AUTHENTICATION, failure.category)
        assertFalse(failure.retryable)
        transport.close(graceful = false)
        Unit
    }

    @Test
    fun closeBeforeSessionStartedFailsFastAsRetryableConnectivity() = runBlocking {
        server.enqueue(
            MockResponse().withWebSocketUpgrade(upgradeListener { webSocket, _ ->
                webSocket.close(1000, "closed before ready")
            })
        )
        val transport = OpenAiGptLiveTransport(
            credentialProvider = { "synthetic-key" },
            endpoint = endpoint(),
        )
        val result = withTimeout(2_000) { transport.connect(VoiceSessionConfig(), "c1") }
        assertTrue(result is ConnectionResult.Failure)
        val failure = result as ConnectionResult.Failure
        assertEquals(FailureCategory.CONNECTIVITY, failure.category)
        assertTrue(failure.retryable)
        transport.close(graceful = false)
        Unit
    }
}
