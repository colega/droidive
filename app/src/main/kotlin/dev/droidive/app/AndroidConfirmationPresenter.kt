package dev.droidive.app

import android.content.Context
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import dev.droidive.core.domain.ConfirmationPresenter
import java.util.Locale
import java.util.UUID
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * App-controlled speech path for critical confirmation wording. If the platform engine is not
 * ready or cannot complete the utterance, confirmation presentation fails closed.
 */
class AndroidConfirmationPresenter(private val context: Context) : ConfirmationPresenter {
    private var tts: TextToSpeech? = null
    private var initialized: Boolean = false
    private var initFailed: Boolean = false
    private val currentUtterance = AtomicReference<String?>(null)
    private val completion = AtomicReference<CompletableDeferred<Boolean>?>(null)

    private suspend fun ensureEngine(): TextToSpeech? = withContext(Dispatchers.Main) {
        if (initialized && !initFailed) return@withContext tts
        if (initFailed) return@withContext null
        val ready = CompletableDeferred<Boolean>()
        val engine = TextToSpeech(context.applicationContext) { status ->
            if (status == TextToSpeech.SUCCESS) {
                val languageResult = tts?.setLanguage(Locale.US)
                initialized = languageResult != TextToSpeech.LANG_MISSING_DATA && languageResult != TextToSpeech.LANG_NOT_SUPPORTED
                if (!initialized) initFailed = true
            } else {
                initFailed = true
            }
            if (!ready.isCompleted) ready.complete(initialized)
        }
        tts = engine
        engine.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(utteranceId: String?) = Unit
            override fun onDone(utteranceId: String?) {
                if (utteranceId == currentUtterance.get()) completion.get()?.complete(true)
            }

            @Deprecated("Deprecated in Java")
            override fun onError(utteranceId: String?) {
                if (utteranceId == currentUtterance.get()) completion.get()?.complete(false)
            }

            override fun onError(utteranceId: String?, errorCode: Int) {
                if (utteranceId == currentUtterance.get()) completion.get()?.complete(false)
            }
        })
        val ok = withTimeoutOrNull(5_000L) { ready.await() } ?: false
        if (!ok) initFailed = true
        if (ok) tts else null
    }

    override suspend fun present(prompt: String): Boolean {
        val engine = ensureEngine() ?: return false
        return withContext(Dispatchers.Main) {
            val done = CompletableDeferred<Boolean>()
            completion.set(done)
            val utteranceId = "droidive-${UUID.randomUUID()}"
            currentUtterance.set(utteranceId)
            val result = engine.speak(prompt, TextToSpeech.QUEUE_FLUSH, null, utteranceId)
            if (result != TextToSpeech.SUCCESS) {
                done.complete(false)
            }
            withTimeoutOrNull(12_000L) { done.await() } ?: false
        }
    }

    suspend fun speakInformational(text: String): Boolean {
        val engine = ensureEngine() ?: return false
        return withContext(Dispatchers.Main) {
            val utteranceId = "droidive-info-${UUID.randomUUID()}"
            currentUtterance.set(utteranceId)
            engine.speak(text, TextToSpeech.QUEUE_FLUSH, null, utteranceId) == TextToSpeech.SUCCESS
        }
    }

    fun shutdown() {
        tts?.stop()
        tts?.shutdown()
        tts = null
        initialized = false
        initFailed = false
    }
}
