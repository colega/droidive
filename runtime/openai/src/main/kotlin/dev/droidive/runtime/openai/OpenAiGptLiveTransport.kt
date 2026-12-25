package dev.droidive.runtime.openai

import dev.droidive.core.protocol.ConnectionResult
import dev.droidive.core.protocol.FailureCategory
import dev.droidive.core.protocol.PcmFrame
import dev.droidive.core.protocol.VoiceContextUpdate
import dev.droidive.core.protocol.VoiceEvent
import dev.droidive.core.protocol.VoiceSessionConfig
import dev.droidive.core.protocol.VoiceTransport
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener

/**
 * Direct, user-credentialed GPT-Live WebSocket adapter. It never constructs a project backend and
 * never logs credentials or complete request bodies. Inbound transcripts are grouped by the
 * decoder because the provider sends deltas without turn identities or completion events.
 */
class OpenAiGptLiveTransport(
    private val credentialProvider: suspend () -> String?,
    private val client: OkHttpClient = defaultClient(),
    private val endpoint: String = GptLiveProtocol.DEFAULT_ENDPOINT,
    private val diagnosticRecorder: (String) -> Unit = {},
) : VoiceTransport {
    private val channel = Channel<VoiceEvent>(capacity = 256, onBufferOverflow = BufferOverflow.DROP_OLDEST)
    override val events: Flow<VoiceEvent> = channel.receiveAsFlow()

    @Volatile private var webSocket: WebSocket? = null
    @Volatile private var ready: Boolean = false
    @Volatile private var closedByClient: Boolean = false
    @Volatile private var suppressOutputUntilNextUserTurn: Boolean = false
    @Volatile private var finalUsageSeconds: Long? = null
    private val sentAudioFrames = AtomicLong(0)
    private val failedAudioFrames = AtomicLong(0)

    @Volatile private var config: VoiceSessionConfig? = null
    @Volatile private var decoder: GptLiveWireDecoder? = null
    @Volatile private var activeConnectionId: String = ""
    @Volatile private var connectedDeferred: CompletableDeferred<ConnectionResult>? = null
    @Volatile private var closeDeferred: CompletableDeferred<Unit>? = null

    override suspend fun connect(config: VoiceSessionConfig, connectionId: String): ConnectionResult {
        val credential = credentialProvider()?.trim().orEmpty()
        if (credential.isEmpty()) {
            return ConnectionResult.Failure(
                FailureCategory.AUTHENTICATION,
                "No personal API key is configured.",
                retryable = false,
            )
        }
        this.config = config
        this.activeConnectionId = connectionId
        this.decoder = GptLiveWireDecoder(connectionId) { message -> diagnostic("recvRaw $message") }
        this.ready = false
        this.closedByClient = false
        this.finalUsageSeconds = null
        this.suppressOutputUntilNextUserTurn = false
        diagnostic("connect endpoint=$endpoint connectionId=$connectionId")
        val deferred = CompletableDeferred<ConnectionResult>()
        connectedDeferred = deferred
        closeDeferred = CompletableDeferred()

        val request = Request.Builder()
            .url(endpoint)
            .header("Authorization", "Bearer $credential")
            .header("Content-Type", "application/json")
            .build()
        val socket = client.newWebSocket(request, listener)
        webSocket = socket

        val result = withTimeoutOrNull(CONNECT_TIMEOUT_MS) { deferred.await() }
        if (result == null) {
            socket.cancel()
            webSocket = null
            return ConnectionResult.Failure(
                FailureCategory.CONNECTIVITY,
                "Timed out while connecting to the voice provider.",
                retryable = true,
            )
        }
        if (result is ConnectionResult.Connected) {
            ready = true
        } else {
            socket.cancel()
            webSocket = null
        }
        return result
    }

    override suspend fun submitAudio(frame: PcmFrame) {
        if (!ready || closedByClient) {
            failedAudioFrames.incrementAndGet()
            return
        }
        if (frame.bytes.isEmpty()) return
        val accepted = webSocket?.send(GptLiveProtocol.buildInputAudioAppend(frame)) ?: false
        if (accepted) {
            sentAudioFrames.incrementAndGet()
        } else {
            failedAudioFrames.incrementAndGet()
        }
    }

    fun audioSendStats(): String = "sent=${sentAudioFrames.get()} failed=${failedAudioFrames.get()}"

    override suspend fun submitContext(update: VoiceContextUpdate) {
        if (!ready || closedByClient) return
        diagnostic(
            "sent context summary=${update.summary?.replace('\n', ' ')?.take(120) ?: "-"} " +
                "pending=${update.pendingTaskSummary?.take(80) ?: "-"} " +
                "verified=${update.verifiedResults.size} gap=${update.gapMarker?.take(80) ?: "-"}"
        )
        webSocket?.send(GptLiveProtocol.buildContextUpdate(update))
    }

    /**
     * Interruption is implemented locally by suppressing obsolete output until the next user turn.
     * No synthetic provider interruption event is invented; the exact live behavior requires LV-01.
     */
    override suspend fun interruptOutput() {
        suppressOutputUntilNextUserTurn = true
    }

    override suspend fun close(graceful: Boolean): Long? {
        diagnostic("close graceful=$graceful audio=${audioSendStats()}")
        closedByClient = true
        ready = false
        val socket = webSocket
        if (socket != null && graceful) {
            socket.send(GptLiveProtocol.buildSessionClose())
            withTimeoutOrNull(GRACEFUL_CLOSE_TIMEOUT_MS) { closeDeferred?.await() }
        }
        socket?.close(1000, if (graceful) "Client stopped session" else "Client closed session")
        webSocket = null
        return finalUsageSeconds
    }

    private fun emit(event: VoiceEvent) {
        channel.trySend(event)
    }

    private fun diagnostic(message: String) {
        try {
            diagnosticRecorder(message.replace('\n', ' ').take(500))
        } catch (_: Exception) {
            // Diagnostics must never affect the live session.
        }
    }

    private fun describeInbound(event: VoiceEvent): String? = when (event) {
        is VoiceEvent.AssistantAudioDelta -> null
        is VoiceEvent.AssistantTextDelta, is VoiceEvent.UserTextDelta -> null
        is VoiceEvent.SessionReady ->
            "SessionReady providerSessionId=${event.providerSessionId ?: "-"} model=${event.resolvedModel ?: "-"}"
        is VoiceEvent.UserTurnComplete ->
            "UserTurnComplete turn=${event.turnId.value} finalized=${event.finalized}"
        is VoiceEvent.SessionClosed ->
            "SessionClosed graceful=${event.graceful} activeSeconds=${event.activeSeconds ?: "-"}"
        is VoiceEvent.ProviderError ->
            "ProviderError category=${event.category} recoverable=${event.recoverable} message=${event.message.take(200)}"
        else -> event.javaClass.simpleName
    }

    private fun fail(category: FailureCategory, message: String, retryable: Boolean) {
        connectedDeferred?.let { deferred ->
            if (!deferred.isCompleted) deferred.complete(ConnectionResult.Failure(category, message, retryable))
        }
        emit(
            VoiceEvent.ProviderError(
                connectionId = activeConnectionId,
                atMs = System.currentTimeMillis(),
                category = category.name,
                message = message,
                recoverable = retryable,
            )
        )
    }

    private val listener = object : WebSocketListener() {
        override fun onOpen(webSocket: WebSocket, response: Response) {
            val currentConfig = config ?: return
            diagnostic("sent session.start connectionId=$activeConnectionId")
            webSocket.send(GptLiveProtocol.buildSessionStart(currentConfig, activeConnectionId))
        }

        override fun onMessage(webSocket: WebSocket, text: String) {
            if (closedByClient) {
                // The server may still deliver a final usage frame while gracefully closing.
            }
            val currentDecoder = decoder ?: return
            val events = currentDecoder.decode(text, System.currentTimeMillis())
            for (event in events) {
                describeInbound(event)?.let { diagnostic("recv $it") }
                when (event) {
                    is VoiceEvent.SessionReady -> {
                        emit(event)
                        connectedDeferred?.let { deferred ->
                            if (!deferred.isCompleted) {
                                deferred.complete(ConnectionResult.Connected(event.connectionId, event.providerSessionId))
                            }
                        }
                    }
                    is VoiceEvent.UserTurnComplete -> {
                        suppressOutputUntilNextUserTurn = false
                        emit(event)
                    }
                    is VoiceEvent.AssistantOutputStarted -> {
                        if (!suppressOutputUntilNextUserTurn) emit(event)
                    }
                    is VoiceEvent.AssistantAudioDelta -> {
                        if (!suppressOutputUntilNextUserTurn) emit(event)
                    }
                    is VoiceEvent.AssistantTextDelta -> {
                        if (!suppressOutputUntilNextUserTurn) emit(event)
                    }
                    is VoiceEvent.AssistantTurnComplete -> {
                        emit(event)
                    }
                    is VoiceEvent.SessionClosed -> {
                        finalUsageSeconds = event.activeSeconds ?: finalUsageSeconds
                        emit(event)
                        closeDeferred?.let { deferred -> if (!deferred.isCompleted) deferred.complete(Unit) }
                    }
                    is VoiceEvent.ProviderError -> {
                        connectedDeferred?.let { deferred ->
                            if (!deferred.isCompleted) {
                                val category = runCatching { FailureCategory.valueOf(event.category) }
                                    .getOrDefault(FailureCategory.PROTOCOL)
                                deferred.complete(
                                    ConnectionResult.Failure(
                                        category,
                                        event.message,
                                        retryable = event.recoverable &&
                                            category in setOf(FailureCategory.CONNECTIVITY, FailureCategory.RATE_LIMITED),
                                    )
                                )
                            }
                        }
                        emit(event)
                    }
                    else -> emit(event)
                }
            }
        }

        override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
            webSocket.close(code, null)
        }

        override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
            diagnostic("socket closed code=$code reason=${reason.replace('\n', ' ').take(120)}")
            ready = false
            connectedDeferred?.let { deferred ->
                if (!deferred.isCompleted) {
                    deferred.complete(
                        ConnectionResult.Failure(
                            FailureCategory.CONNECTIVITY,
                            "The voice connection closed before the session started.",
                            retryable = true,
                        )
                    )
                }
            }
            val closed = VoiceEvent.SessionClosed(
                connectionId = activeConnectionId,
                atMs = System.currentTimeMillis(),
                graceful = closedByClient,
                activeSeconds = finalUsageSeconds,
            )
            emit(closed)
            closeDeferred?.let { deferred -> if (!deferred.isCompleted) deferred.complete(Unit) }
        }

        override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
            ready = false
            val status = response?.code
            val category = if (status != null) {
                when (status) {
                    401, 403 -> FailureCategory.AUTHENTICATION
                    404 -> FailureCategory.MODEL_UNAVAILABLE
                    429 -> FailureCategory.RATE_LIMITED
                    else -> FailureCategory.CONNECTIVITY
                }
            } else {
                FailureCategory.CONNECTIVITY
            }
            val retryable = category == FailureCategory.CONNECTIVITY || category == FailureCategory.RATE_LIMITED
            val message = when (category) {
                FailureCategory.AUTHENTICATION -> "The voice provider rejected the personal credential."
                FailureCategory.MODEL_UNAVAILABLE -> "The configured voice model is not available for this account."
                FailureCategory.RATE_LIMITED -> "The voice provider is rate limiting this connection."
                else -> "The connection to the voice provider was interrupted."
            }
            diagnostic("websocket failure status=${status ?: "-"} category=$category message=$message")
            fail(category, message, retryable)
            closeDeferred?.let { deferred -> if (!deferred.isCompleted) deferred.complete(Unit) }
        }
    }

    companion object {
        private const val CONNECT_TIMEOUT_MS = 10_000L
        private const val GRACEFUL_CLOSE_TIMEOUT_MS = 1_500L

        fun defaultClient(): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(0, TimeUnit.MILLISECONDS)
            .writeTimeout(10, TimeUnit.SECONDS)
            .retryOnConnectionFailure(true)
            .build()
    }
}
