package dev.droidive.runtime.audio

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioFocusRequest
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.AudioManager.AudioRecordingCallback
import android.media.AudioRecordingConfiguration
import android.media.AudioTrack
import android.media.MediaRecorder
import android.os.Process
import dev.droidive.core.domain.AudioChunk
import dev.droidive.core.domain.AudioConfig
import dev.droidive.core.domain.AudioEngine
import dev.droidive.core.domain.AudioEvent
import dev.droidive.core.domain.AudioRoute
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.withContext

/**
 * Android implementation of the duplex PCM engine. Capture and playback each own a dedicated
 * worker and bounded queues, so control and cancellation paths never wait on audio I/O.
 */
class AndroidAudioEngine(private val context: Context) : AudioEngine {
    private val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    private val routeState = MutableStateFlow(AudioRoute.UNKNOWN)
    override val route: StateFlow<AudioRoute> = routeState

    private val eventChannel = Channel<AudioEvent>(capacity = 64, onBufferOverflow = BufferOverflow.DROP_OLDEST)
    override val events: Flow<AudioEvent> = eventChannel.receiveAsFlow()

    private val captureChannel = Channel<AudioChunk>(capacity = 32, onBufferOverflow = BufferOverflow.DROP_OLDEST)
    override val capture: Flow<AudioChunk> = captureChannel.receiveAsFlow()

    private val running = AtomicBoolean(false)
    private val playbackGeneration = AtomicLong(0)
    private val playbackSignal = Object()
    private val playbackLock = Any()

    @Volatile private var record: AudioRecord? = null
    @Volatile private var track: AudioTrack? = null
    @Volatile private var captureThread: Thread? = null
    @Volatile private var playbackThread: Thread? = null
    @Volatile private var config: AudioConfig = AudioConfig()
    @Volatile private var configuredRoute: AudioDeviceInfo? = null
    @Volatile private var previousAudioMode: Int = AudioManager.MODE_NORMAL
    @Volatile private var focusRequest: AudioFocusRequest? = null
    @Volatile private var recordingCallback: AudioRecordingCallback? = null
    private val callbackExecutor = Executors.newSingleThreadExecutor()

    private val focusListener = AudioManager.OnAudioFocusChangeListener { change ->
        when (change) {
            AudioManager.AUDIOFOCUS_LOSS -> eventChannel.trySend(AudioEvent.FocusLost(permanent = true))
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT,
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK -> {
                interruptPlaybackInternal()
                eventChannel.trySend(AudioEvent.FocusLost(permanent = false))
            }
            AudioManager.AUDIOFOCUS_GAIN -> Unit
        }
    }

    private val deviceListener = AudioManager.OnCommunicationDeviceChangedListener { device ->
        val mapped = mapRoute(device)
        routeState.value = mapped
        eventChannel.trySend(AudioEvent.RouteChanged(mapped))
    }

    override suspend fun start(config: AudioConfig) {
        if (running.get()) return
        if (context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            eventChannel.trySend(AudioEvent.CaptureError("MICROPHONE_PERMISSION_MISSING"))
            return
        }
        this.config = config
        previousAudioMode = audioManager.mode
        audioManager.mode = AudioManager.MODE_IN_COMMUNICATION
        requestAudioFocus()

        val selected = selectCommunicationDevice()
        configuredRoute = selected
        if (selected != null) {
            audioManager.setCommunicationDevice(selected)
        }
        routeState.value = mapRoute(selected ?: audioManager.communicationDevice)
        audioManager.addOnCommunicationDeviceChangedListener(callbackExecutor, deviceListener)

        val playbackTrack = createPlaybackTrack(config)
        if (playbackTrack == null) {
            eventChannel.trySend(AudioEvent.CaptureError("PLAYBACK_INITIALIZATION_FAILED"))
            releaseResources()
            return
        }
        val captureRecord = createCaptureRecord(config)
        if (captureRecord == null) {
            eventChannel.trySend(AudioEvent.CaptureError("CAPTURE_INITIALIZATION_FAILED"))
            playbackTrack.release()
            releaseResources()
            return
        }
        track = playbackTrack
        record = captureRecord
        running.set(true)
        playbackTrack.play()
        captureRecord.startRecording()
        registerSilencedCallback(captureRecord)

        captureThread = Thread({ captureLoop(captureRecord, config) }, "droidive-capture").apply { start() }
        playbackThread = Thread({ playbackLoop(playbackTrack, config) }, "droidive-playback").apply { start() }
    }

    override suspend fun stop() {
        running.set(false)
        synchronized(playbackSignal) { playbackSignal.notifyAll() }
        playbackGeneration.incrementAndGet()
        val capture = captureThread
        val playback = playbackThread
        withContext(Dispatchers.IO) {
            capture?.interrupt()
            playback?.interrupt()
            capture?.join(1_000)
            playback?.join(1_000)
        }
        captureThread = null
        playbackThread = null
        val currentRecord = record
        record = null
        try {
            recordingCallback?.let { callback -> currentRecord?.unregisterAudioRecordingCallback(callback) }
            recordingCallback = null
            currentRecord?.stop()
        } catch (_: IllegalStateException) {
            // The recording was already released.
        }
        currentRecord?.release()
        val currentTrack = track
        track = null
        try {
            currentTrack?.stop()
        } catch (_: IllegalStateException) {
            // The track was already stopped.
        }
        currentTrack?.release()
        releaseResources()
    }

    override suspend fun interruptPlayback() {
        interruptPlaybackInternal()
    }

    override suspend fun submitPlayback(pcm: ByteArray): Boolean {
        if (!running.get() || pcm.isEmpty()) return false
        val queue = playbackQueue ?: return false
        val expiredMs = queue.enqueue(pcm)
        if (expiredMs > 0) eventChannel.trySend(AudioEvent.PlaybackExpired(expiredMs))
        synchronized(playbackSignal) { playbackSignal.notifyAll() }
        return true
    }

    @Volatile private var playbackQueue: PlaybackQueue? = null

    private fun interruptPlaybackInternal() {
        playbackGeneration.incrementAndGet()
        playbackQueue?.clear()
        val currentTrack = track
        if (currentTrack != null) {
            try {
                synchronized(playbackLock) {
                    currentTrack.pause()
                    currentTrack.flush()
                    if (running.get()) currentTrack.play()
                }
            } catch (_: IllegalStateException) {
                // Playback was already released or not initialized.
            }
        }
    }

    private fun requestAudioFocus() {
        val attributes = AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION)
            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
            .build()
        val request = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT)
            .setAudioAttributes(attributes)
            .setAcceptsDelayedFocusGain(false)
            .setOnAudioFocusChangeListener(focusListener)
            .build()
        focusRequest = request
        val result = audioManager.requestAudioFocus(request)
        if (result != AudioManager.AUDIOFOCUS_REQUEST_GRANTED) {
            eventChannel.trySend(AudioEvent.FocusLost(permanent = true))
        }
    }

    private fun selectCommunicationDevice(): AudioDeviceInfo? {
        val current = audioManager.communicationDevice
        if (current != null) {
            val type = current.type
            if (type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO ||
                type == AudioDeviceInfo.TYPE_BLE_HEADSET ||
                type == AudioDeviceInfo.TYPE_WIRED_HEADSET ||
                type == AudioDeviceInfo.TYPE_WIRED_HEADPHONES
            ) {
                return current
            }
        }
        val available = audioManager.availableCommunicationDevices
        return available.firstOrNull {
            it.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO || it.type == AudioDeviceInfo.TYPE_BLE_HEADSET
        } ?: available.firstOrNull {
            it.type == AudioDeviceInfo.TYPE_WIRED_HEADSET || it.type == AudioDeviceInfo.TYPE_WIRED_HEADPHONES
        } ?: available.firstOrNull { it.type == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER }
            ?: available.firstOrNull()
    }

    private fun createPlaybackTrack(config: AudioConfig): AudioTrack? {
        val attributes = AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION)
            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
            .build()
        val format = AudioFormat.Builder()
            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
            .setSampleRate(config.providerSampleRateHz)
            .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
            .build()
        val minBuffer = AudioTrack.getMinBufferSize(
            config.providerSampleRateHz,
            AudioFormat.CHANNEL_OUT_MONO,
            AudioFormat.ENCODING_PCM_16BIT,
        )
        if (minBuffer <= 0) return null
        val bufferSize = maxOf(minBuffer * 2, config.bytesPerFrame * 12)
        return try {
            AudioTrack.Builder()
                .setAudioAttributes(attributes)
                .setAudioFormat(format)
                .setBufferSizeInBytes(bufferSize)
                .setTransferMode(AudioTrack.MODE_STREAM)
                .build()
                .also {
                    if (it.state != AudioTrack.STATE_INITIALIZED) {
                        it.release()
                        return null
                    }
                    playbackQueue = PlaybackQueue(
                        sampleRateHz = config.providerSampleRateHz,
                        channels = config.channels,
                        targetQueueMs = config.targetPlaybackQueueMs,
                        maxQueueMs = config.maxPlaybackQueueMs,
                    )
                }
        } catch (_: IllegalArgumentException) {
            null
        }
    }

    private fun createCaptureRecord(config: AudioConfig): AudioRecord? {
        val minBuffer = AudioRecord.getMinBufferSize(
            config.providerSampleRateHz,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT,
        )
        if (minBuffer <= 0) return null
        val bufferSize = maxOf(minBuffer, config.bytesPerFrame * 4)
        return try {
            AudioRecord(
                MediaRecorder.AudioSource.VOICE_COMMUNICATION,
                config.providerSampleRateHz,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT,
                bufferSize,
            ).also {
                if (it.state != AudioRecord.STATE_INITIALIZED) {
                    it.release()
                    return null
                }
            }
        } catch (_: IllegalArgumentException) {
            null
        }
    }

    private fun captureLoop(audioRecord: AudioRecord, config: AudioConfig) {
        Process.setThreadPriority(Process.THREAD_PRIORITY_AUDIO)
        val readBuffer = ByteArray(config.bytesPerFrame * 2)
        val framer = PcmFramer(config.bytesPerFrame)
        var sequence = 0L
        while (running.get()) {
            val read = try {
                audioRecord.read(readBuffer, 0, readBuffer.size)
            } catch (_: IllegalStateException) {
                break
            }
            if (read <= 0) {
                if (read < 0) break
                continue
            }
            val chunk = readBuffer.copyOf(read)
            val frames = framer.push(chunk)
            for (frame in frames) {
                sequence += 1
                captureChannel.trySend(AudioChunk(frame, config.providerSampleRateHz, sequence))
            }
        }
    }

    private fun playbackLoop(audioTrack: AudioTrack, config: AudioConfig) {
        Process.setThreadPriority(Process.THREAD_PRIORITY_AUDIO)
        val queue = playbackQueue ?: return
        while (running.get()) {
            val bytes = queue.poll(config.bytesPerFrame)
            if (bytes == null || bytes.isEmpty()) {
                synchronized(playbackSignal) {
                    if (running.get() && (playbackQueue?.isEmpty() ?: true)) {
                        try {
                            playbackSignal.wait(20L)
                        } catch (_: InterruptedException) {
                            Thread.currentThread().interrupt()
                            break
                        }
                    }
                }
                continue
            }
            val generation = playbackGeneration.get()
            if (generation != playbackGeneration.get()) continue
            var offset = 0
            var writeFailed = false
            while (offset < bytes.size) {
                if (!running.get()) break
                if (generation != playbackGeneration.get()) {
                    offset = bytes.size
                    break
                }
                val written = try {
                    synchronized(playbackLock) {
                        if (generation != playbackGeneration.get()) -1 else
                            audioTrack.write(bytes, offset, bytes.size - offset, AudioTrack.WRITE_BLOCKING)
                    }
                } catch (_: IllegalStateException) {
                    writeFailed = true
                    break
                }
                if (written <= 0) {
                    writeFailed = true
                    break
                }
                offset += written
            }
            if (writeFailed) break
        }
    }

    private fun registerSilencedCallback(audioRecord: AudioRecord) {
        val callback = object : AudioRecordingCallback() {
            override fun onRecordingConfigChanged(configs: MutableList<AudioRecordingConfiguration>) {
                val silenced = configs.any { it.clientAudioSessionId == audioRecord.audioSessionId && it.isClientSilenced }
                if (silenced) eventChannel.trySend(AudioEvent.CaptureSilenced)
            }
        }
        recordingCallback = callback
        audioRecord.registerAudioRecordingCallback(callbackExecutor, callback)
    }

    private fun releaseResources() {
        val focus = focusRequest
        if (focus != null) {
            audioManager.abandonAudioFocusRequest(focus)
            focusRequest = null
        }
        runCatching { audioManager.removeOnCommunicationDeviceChangedListener(deviceListener) }
        if (configuredRoute != null) {
            runCatching { audioManager.clearCommunicationDevice() }
            configuredRoute = null
        }
        runCatching { audioManager.mode = previousAudioMode }
        playbackQueue?.clear()
        playbackQueue = null
    }

    private fun mapRoute(device: AudioDeviceInfo?): AudioRoute = when (device?.type) {
        AudioDeviceInfo.TYPE_BLUETOOTH_SCO,
        AudioDeviceInfo.TYPE_BLE_HEADSET,
        AudioDeviceInfo.TYPE_BLE_SPEAKER -> AudioRoute.BLUETOOTH
        AudioDeviceInfo.TYPE_WIRED_HEADSET,
        AudioDeviceInfo.TYPE_WIRED_HEADPHONES,
        AudioDeviceInfo.TYPE_USB_HEADSET -> AudioRoute.WIRED_HEADSET
        AudioDeviceInfo.TYPE_BUILTIN_EARPIECE -> AudioRoute.BUILT_IN_EARPIECE
        AudioDeviceInfo.TYPE_BUILTIN_SPEAKER -> AudioRoute.BUILT_IN_SPEAKER
        else -> AudioRoute.UNKNOWN
    }
}
