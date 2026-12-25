package dev.droidive.runtime.audio

import dev.droidive.core.domain.AudioConfig
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AudioBuffersTest {
    @Test
    fun audioConfigDefaultsMatchTheDocumentedTwentyMillisecondFrames() {
        val config = AudioConfig()
        assertEquals(24_000, config.providerSampleRateHz)
        assertEquals(480, config.samplesPerFrame)
        assertEquals(960, config.bytesPerFrame)
        assertEquals(20, config.frameDurationMs)
        assertEquals(240, config.targetPlaybackQueueMs)
        assertEquals(1_500, config.maxPlaybackQueueMs)
    }

    @Test
    fun boundedQueueDropsOldestAudioInsteadOfGrowingUnbounded() {
        val queue = BoundedByteQueue(capacityBytes = 10)
        assertEquals(0, queue.offer(byteArrayOf(1, 2, 3, 4)))
        assertEquals(0, queue.offer(byteArrayOf(5, 6, 7, 8)))
        assertEquals(4, queue.offer(byteArrayOf(9, 10, 11, 12)))
        assertEquals(8, queue.byteCount())
        assertArrayEquals(byteArrayOf(5, 6, 7, 8, 9, 10, 11, 12), queue.poll(100))
        assertTrue(queue.isEmpty())
        assertNull(queue.poll(10))

        // Oversized input keeps only the newest bounded tail.
        val dropped = queue.offer(ByteArray(25) { it.toByte() })
        assertEquals(25, dropped)
        assertEquals(10, queue.byteCount())
        assertEquals(10, queue.poll(100)!!.size)
        queue.offer(ByteArray(10))
        assertEquals(10, queue.clear())
    }

    @Test
    fun framerProducesFixedFramesAndRetainsOnlyBoundedResidual() {
        val framer = PcmFramer(frameBytes = 4)
        assertTrue(framer.push(byteArrayOf(1, 2)).isEmpty())
        val first = framer.push(byteArrayOf(3, 4, 5, 6, 7))
        assertEquals(1, first.size)
        assertArrayEquals(byteArrayOf(1, 2, 3, 4), first.single())
        val second = framer.push(byteArrayOf(8, 9, 10))
        assertEquals(1, second.size)
        assertArrayEquals(byteArrayOf(5, 6, 7, 8), second.single())
        assertTrue(framer.push(byteArrayOf(11)).isEmpty())
        framer.reset()
        assertTrue(framer.push(byteArrayOf(1, 2, 3, 4)).isNotEmpty())
    }

    @Test
    fun playbackQueueExpiresCongestedAudioAndReportsExpiredMilliseconds() {
        // 1000 Hz mono PCM16 => 2 bytes per millisecond.
        val queue = PlaybackQueue(sampleRateHz = 1000, channels = 1, targetQueueMs = 20, maxQueueMs = 50)
        assertEquals(0, queue.enqueue(ByteArray(40))) // 20 ms
        assertEquals(20, queue.queuedMs())
        val expired = queue.enqueue(ByteArray(80)) // 40 ms; target is 20 ms
        assertTrue(expired > 0)
        assertTrue(queue.queuedMs() <= 20)
        val hugeExpired = queue.enqueue(ByteArray(200)) // 100 ms > 50 ms capacity
        assertTrue(hugeExpired >= 80)
        assertTrue(queue.queuedMs() <= 20)
        assertTrue(queue.clear() > 0)
        assertTrue(queue.isEmpty())
    }

    @Test
    fun playbackQueuePreservesBurstsBelowMaximumQueue() {
        val queue = PlaybackQueue(sampleRateHz = 1000, channels = 1, targetQueueMs = 20, maxQueueMs = 100)
        assertEquals(0, queue.enqueue(ByteArray(60))) // 30 ms
        assertEquals(30, queue.queuedMs())
        assertEquals(0, queue.enqueue(ByteArray(120))) // 60 ms; total 90 ms <= 100 ms max
        assertEquals(90, queue.queuedMs())
    }

    @Test
    fun resamplerConvertsStreamingMonoPcmWithoutUnboundedBuffering() {
        val same = Pcm16MonoResampler(24_000, 24_000)
        val input = ByteArray(960) { 1 }
        assertArrayEquals(input, same.process(input))

        val down = Pcm16MonoResampler(48_000, 24_000)
        val output = down.process(ByteArray(1920) { index -> if (index % 4 < 2) 0 else 1 })
        // 960 input samples at 48 kHz become approximately 480 output samples (960 bytes).
        assertTrue(output.size in 900..980)
        assertTrue(output.size % 2 == 0)
        assertTrue(down.process(ByteArray(0)).isEmpty())
        down.reset()
    }

    @Test
    fun interruptionClearsQueuedObsoletePlayback() {
        val queue = PlaybackQueue(sampleRateHz = 24_000, channels = 1, targetQueueMs = 240, maxQueueMs = 1_500)
        queue.enqueue(ByteArray(960 * 3))
        assertEquals(60, queue.queuedMs())
        val droppedBeforeInterrupt = queue.clear()
        assertEquals(960 * 3, droppedBeforeInterrupt)
        assertFalse(queue.queuedMs() > 0)
        assertTrue(queue.isEmpty())
    }
}
