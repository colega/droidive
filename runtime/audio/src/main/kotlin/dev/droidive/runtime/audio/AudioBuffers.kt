package dev.droidive.runtime.audio

/**
 * Bounded byte queue with explicit overflow behavior. Audio queues never grow without limit and
 * control paths never block on them.
 */
class BoundedByteQueue(private val capacityBytes: Int) {
    private val lock = Any()
    private val queue = ArrayDeque<ByteArray>()
    private var byteCount = 0

    fun offer(bytes: ByteArray): Int {
        require(bytes.isNotEmpty()) { "Cannot enqueue an empty audio buffer." }
        var dropped = 0
        synchronized(lock) {
            if (bytes.size > capacityBytes) {
                // Keep the newest tail that fits.
                val tail = bytes.copyOfRange(bytes.size - capacityBytes, bytes.size)
                dropped += bytes.size
                queue.clear()
                byteCount = 0
                queue.addLast(tail)
                byteCount = tail.size
                return dropped
            }
            while (byteCount + bytes.size > capacityBytes && queue.isNotEmpty()) {
                val removed = queue.removeFirst()
                byteCount -= removed.size
                dropped += removed.size
            }
            queue.addLast(bytes)
            byteCount += bytes.size
        }
        return dropped
    }

    fun poll(maxBytes: Int): ByteArray? {
        if (maxBytes <= 0) return null
        synchronized(lock) {
            if (queue.isEmpty()) return null
            val out = ByteArray(minOf(maxBytes, byteCount))
            var offset = 0
            while (offset < out.size && queue.isNotEmpty()) {
                val head = queue.first()
                val remaining = out.size - offset
                if (head.size <= remaining) {
                    System.arraycopy(head, 0, out, offset, head.size)
                    offset += head.size
                    queue.removeFirst()
                    byteCount -= head.size
                } else {
                    System.arraycopy(head, 0, out, offset, remaining)
                    offset += remaining
                    queue[0] = head.copyOfRange(remaining, head.size)
                    byteCount -= remaining
                }
            }
            return if (offset == out.size) out else out.copyOf(offset)
        }
    }

    fun clear(): Int {
        synchronized(lock) {
            val dropped = byteCount
            queue.clear()
            byteCount = 0
            return dropped
        }
    }

    fun byteCount(): Int = synchronized(lock) { byteCount }

    fun isEmpty(): Boolean = synchronized(lock) { queue.isEmpty() }
}

/**
 * Splits arbitrary capture buffer sizes into fixed-duration PCM frames. It retains a single
 * bounded residual buffer and never allocates per sample.
 */
class PcmFramer(private val frameBytes: Int) {
    private var residual = ByteArray(frameBytes)
    private var residualSize = 0
    private var sequence = 0L

    fun push(input: ByteArray): List<ByteArray> {
        val frames = ArrayList<ByteArray>()
        var offset = 0
        while (offset < input.size) {
            val needed = frameBytes - residualSize
            val take = minOf(needed, input.size - offset)
            System.arraycopy(input, offset, residual, residualSize, take)
            residualSize += take
            offset += take
            if (residualSize == frameBytes) {
                frames.add(residual.copyOf())
                residualSize = 0
                sequence += 1
            }
        }
        return frames
    }

    fun reset() {
        residualSize = 0
        sequence = 0
    }
}

/**
 * Bounded playback queue measured in PCM milliseconds. On congestion it drops the oldest audio
 * and reports the expired duration instead of letting playback fall seconds behind.
 */
class PlaybackQueue(
    private val sampleRateHz: Int,
    private val channels: Int,
    private val targetQueueMs: Int,
    private val maxQueueMs: Int,
) {
    private val bytesPerMs = (sampleRateHz * channels * 2) / 1_000
    private val capacityBytes = maxQueueMs * bytesPerMs
    private val targetBytes = targetQueueMs * bytesPerMs
    private val queue = BoundedByteQueue(capacityBytes)

    fun enqueue(pcm: ByteArray): Int {
        val dropped = queue.offer(pcm)
        var expiredBytes = dropped
        // Normal provider bursts must be preserved. Only trim back to the target after an actual
        // capacity overflow so latency cannot grow unbounded.
        if (dropped > 0) {
            while (queue.byteCount() > targetBytes) {
                val remove = minOf(queue.byteCount() - targetBytes, bytesPerMs)
                val discarded = queue.poll(remove)
                expiredBytes += discarded?.size ?: 0
            }
        }
        return expiredBytes / bytesPerMs
    }

    fun poll(maxBytes: Int): ByteArray? = queue.poll(maxBytes)

    fun clear(): Int = queue.clear()

    fun queuedMs(): Int = queue.byteCount() / bytesPerMs

    fun isEmpty(): Boolean = queue.isEmpty()
}

/**
 * Streaming linear resampler for mono signed PCM16. The Android engine uses it only when the
 * device's native capture rate differs from the provider rate.
 */
class Pcm16MonoResampler(
    private val inputRateHz: Int,
    private val outputRateHz: Int,
) {
    private var previousSample: Short = 0
    private var outputPosition: Double = 0.0
    private var pending: ShortArray = ShortArray(0)

    fun process(input: ByteArray): ByteArray {
        if (inputRateHz == outputRateHz) return input
        val samples = ShortArray(input.size / 2) { index ->
            val low = input[index * 2].toInt() and 0xFF
            val high = input[index * 2 + 1].toInt()
            ((high shl 8) or low).toShort()
        }
        val combined = ShortArray(pending.size + samples.size)
        System.arraycopy(pending, 0, combined, 0, pending.size)
        System.arraycopy(samples, 0, combined, pending.size, samples.size)
        val ratio = inputRateHz.toDouble() / outputRateHz.toDouble()
        val output = ShortArray(((combined.size - 1) / ratio + 1).toInt() + 1)
        var outCount = 0
        while (outputPosition < combined.size - 1) {
            val index = outputPosition.toInt()
            val frac = outputPosition - index
            val a = if (index == 0 && pending.isNotEmpty()) previousSample else combined[index]
            val b = combined[index + 1]
            val value = a + ((b - a) * frac)
            output[outCount++] = value.toInt().coerceIn(-32768, 32767).toShort()
            outputPosition += ratio
        }
        val consumed = outputPosition.toInt()
        pending = combined.copyOfRange(consumed, combined.size)
        outputPosition -= consumed
        if (combined.isNotEmpty()) previousSample = combined.last()
        val bytes = ByteArray(outCount * 2)
        for (i in 0 until outCount) {
            val v = output[i].toInt()
            bytes[i * 2] = (v and 0xFF).toByte()
            bytes[i * 2 + 1] = ((v shr 8) and 0xFF).toByte()
        }
        return bytes
    }

    fun reset() {
        previousSample = 0
        outputPosition = 0.0
        pending = ShortArray(0)
    }
}
