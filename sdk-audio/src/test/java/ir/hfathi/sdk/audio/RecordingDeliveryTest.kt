package ir.hfathi.sdk.audio

import android.media.AudioFormat
import org.junit.Assert.*
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

class RecordingDeliveryTest {
    private class Handle : AudioRecordAdapter {
        override val isInitialized = true
        override val audioSessionId = 1
        val requests = LinkedBlockingQueue<Pair<Int, Int>>()
        val actions = LinkedBlockingQueue<(ShortArray, Int, Int) -> Int>()
        val released = CountDownLatch(1)
        override fun startRecording() = Unit
        override fun read(samples: ShortArray, offset: Int, size: Int): Int {
            requests.put(offset to size)
            return actions.take()(samples, offset, size)
        }
        override fun stop() = Unit
        override fun release() { released.countDown() }
        fun request(): Pair<Int, Int> = requests.poll(5, TimeUnit.SECONDS) ?: error("Missing read request")
        fun feed(vararg values: Short) { actions.put { data, offset, size ->
            assertTrue(values.size <= size)
            values.copyInto(data, offset)
            values.size
        } }
        fun releaseCompleted() { assertTrue(released.await(5, TimeUnit.SECONDS)) }
    }
    private class Platform : AudioRecordPlatform {
        val handles = mutableListOf<Handle>()
        override fun minimumBufferSize(config: RecordingConfig) = 1
        override fun create(config: RecordingConfig): AudioRecordAdapter = Handle().also { handles += it }
    }
    private fun recorder(platform: Platform, channels: Int = AudioFormat.CHANNEL_IN_MONO,
                         bytes: Int = 16, clock: () -> Long = { 100 }) =
        AndroidAudioRecorder(RecordingConfig(sampleRate = 4_000, channelConfig = channels, bufferSize = bytes),
            AudioRecordFactory(platform), { Thread(it, "delivery-test").apply { isDaemon = true } }, 1_000, clock)

    private fun LinkedBlockingQueue<AudioFrame>.frame(): AudioFrame =
        poll(5, TimeUnit.SECONDS) ?: error("Missing PCM frame")

    @Test fun `mono delivery preserves signed PCM owns buffers and measures normalized amplitude`() {
        val platform = Platform()
        val recorder = recorder(platform)
        val frames = LinkedBlockingQueue<AudioFrame>()
        recorder.setAudioListener {
            assertEquals("delivery-test", Thread.currentThread().name)
            assertTrue(recorder.getMetrics().totalSamplesRead > 0) // Reentrant inspection.
            frames.put(it)
        }
        try {
            recorder.start().getOrThrow()
            val handle = platform.handles.single()
            assertEquals(0 to 8, handle.request())
            handle.feed(0, 16384, Short.MIN_VALUE, Short.MAX_VALUE)
            val first = frames.frame()
            handle.request()
            handle.feed(-1, 1)
            val second = frames.frame()
            handle.request()
            assertArrayEquals(shortArrayOf(0, 16384, Short.MIN_VALUE, Short.MAX_VALUE), first.toSamples())
            assertArrayEquals(shortArrayOf(-1, 1), second.toSamples())
            assertEquals(100L, first.timestampNs)
            assertEquals(1_000_100L, second.timestampNs)
            assertEquals(4_000, first.sampleRate)
            assertEquals(1, first.channels)
            val metrics = recorder.getMetrics()
            assertEquals(6L, metrics.totalSamplesRead)
            assertEquals(0, metrics.droppedFrames)
            assertEquals((81921.0 / 6 / 32768).toFloat(), metrics.averageAmplitude, 0.000001f)
            assertEquals(1f, metrics.peakAmplitude, 0f)
            assertEquals(1L, metrics.recordingDurationMs)
            recorder.stop().getOrThrow()
            assertEquals(metrics, recorder.getMetrics())
        } finally { recorder.close() }
    }

    @Test fun `stereo partial and empty reads retain channel boundaries and discard final tail`() {
        val platform = Platform()
        val recorder = recorder(platform, AudioFormat.CHANNEL_IN_STEREO)
        val frames = LinkedBlockingQueue<AudioFrame>()
        recorder.setAudioListener { frames.put(it) }
        recorder.start().getOrThrow()
        val handle = platform.handles.single()
        try {
            handle.request(); handle.feed(100)
            assertEquals(1 to 7, handle.request())
            assertTrue(frames.isEmpty())
            assertEquals(1L, recorder.getMetrics().totalSamplesRead)
            handle.feed() // Zero read must not flush the partial stereo sample.
            assertEquals(1 to 7, handle.request())
            assertTrue(frames.isEmpty())
            handle.feed(200, 300)
            val first = frames.frame()
            assertArrayEquals(shortArrayOf(100, 200), first.toSamples())
            assertEquals(2, first.channels)
            assertEquals(100L, first.timestampNs)
            assertEquals(1 to 7, handle.request())
            handle.feed(400, 500, 600)
            val second = frames.frame()
            assertArrayEquals(shortArrayOf(300, 400, 500, 600), second.toSamples())
            assertEquals(250_100L, second.timestampNs)
            assertEquals(0 to 8, handle.request())
            handle.feed(700)
            handle.request()
            recorder.stop().getOrThrow()
            assertEquals(7L, recorder.getMetrics().totalSamplesRead)
            assertEquals(1, recorder.getMetrics().droppedFrames)
            assertTrue(frames.isEmpty())
        } finally { recorder.close() }
    }

    @Test fun `listener replacement removal duplicate assignment and exceptions have defined drops`() {
        val platform = Platform()
        val recorder = recorder(platform)
        val calls = AtomicInteger()
        recorder.start().getOrThrow()
        val handle = platform.handles.single()
        try {
            handle.request(); handle.feed(0, 0); handle.request()
            assertEquals(1, recorder.getMetrics().droppedFrames)
            val listener = AudioFrameListener { calls.incrementAndGet(); throw IllegalStateException("consumer") }
            recorder.setAudioListener(listener)
            recorder.setAudioListener(listener)
            handle.feed(1, 2); handle.request()
            assertEquals(1, calls.get())
            assertEquals(2, recorder.getMetrics().droppedFrames)
            assertNull(recorder.lastError)
            recorder.setAudioListener { calls.addAndGet(10); recorder.setAudioListener(null) }
            handle.feed(3, 4); handle.request()
            assertEquals(11, calls.get())
            handle.feed(5, 6); handle.request()
            assertEquals(3, recorder.getMetrics().droppedFrames)
            assertEquals(11, calls.get())
        } finally { recorder.close() }
    }

    @Test fun `pause retains listener and metrics resume starts a new timestamp and start resets`() {
        val platform = Platform()
        var time = 10L
        val recorder = recorder(platform, AudioFormat.CHANNEL_IN_STEREO, clock = { time })
        val frames = LinkedBlockingQueue<AudioFrame>()
        recorder.setAudioListener { frames.put(it) }
        recorder.start().getOrThrow()
        try {
            var handle = platform.handles.last()
            handle.request(); handle.feed(100, 200, 300)
            assertEquals(10L, frames.frame().timestampNs)
            handle.request()
            recorder.pause().getOrThrow()
            assertEquals(1, recorder.getMetrics().droppedFrames)
            time = 9_000_000
            recorder.resume().getOrThrow()
            handle = platform.handles.last()
            handle.request(); handle.feed(400, 500)
            val next = frames.frame()
            assertArrayEquals(shortArrayOf(400, 500), next.toSamples()) // Never pair the discarded 300 with 400.
            assertEquals(time, next.timestampNs)
            handle.request()
            recorder.stop().getOrThrow()
            assertEquals(5L, recorder.getMetrics().totalSamplesRead)
            recorder.start().getOrThrow()
            assertEquals(RecordingMetrics(0, 0, 0f, 0f, 0), recorder.getMetrics())
            handle = platform.handles.last()
            handle.request(); handle.feed(1, 2); handle.request()
            assertEquals(1, recorder.getMetrics().droppedFrames) // Stop cleared the previous listener.
            assertTrue(frames.isEmpty())
        } finally { recorder.close() }
    }

    @Test fun `reentrant stop clears listener without any late frame or self join`() {
        val platform = Platform()
        val recorder = recorder(platform)
        val calls = AtomicInteger()
        val stopped = CountDownLatch(1)
        recorder.setAudioListener {
            calls.incrementAndGet()
            recorder.stop().getOrThrow()
            stopped.countDown()
        }
        recorder.start().getOrThrow()
        val handle = platform.handles.single()
        handle.request(); handle.feed(1, 2)
        assertTrue(stopped.await(5, TimeUnit.SECONDS))
        handle.releaseCompleted()
        assertFalse(recorder.isRecording())
        assertEquals(1, calls.get())
        recorder.close()
        assertEquals(1, calls.get())
    }

    @Test fun `listener removal is a barrier for in-flight callback and suppresses later ones`() {
        val platform = Platform()
        val recorder = recorder(platform)
        val entered = CountDownLatch(1)
        val leave = CountDownLatch(1)
        val removing = CountDownLatch(1)
        val removed = CountDownLatch(1)
        val calls = AtomicInteger()
        recorder.setAudioListener { calls.incrementAndGet(); entered.countDown(); leave.await() }
        recorder.start().getOrThrow()
        val handle = platform.handles.single()
        handle.request(); handle.feed(1)
        assertTrue(entered.await(5, TimeUnit.SECONDS))
        val remover = Thread { removing.countDown(); recorder.setAudioListener(null); removed.countDown() }
        remover.start()
        try {
            assertTrue(removing.await(5, TimeUnit.SECONDS))
            assertFalse(removed.await(20, TimeUnit.MILLISECONDS))
        } finally { leave.countDown() }
        assertTrue(removed.await(5, TimeUnit.SECONDS))
        remover.join(5_000)
        handle.request(); handle.feed(2); handle.request()
        assertEquals(1, calls.get())
        assertEquals(1, recorder.getMetrics().droppedFrames)
        recorder.close()
    }

    @Test fun `read failure discards partial tail clears listener and retains statistics`() {
        val platform = Platform()
        val recorder = recorder(platform, AudioFormat.CHANNEL_IN_STEREO)
        val calls = AtomicInteger()
        recorder.setAudioListener { calls.incrementAndGet() }
        recorder.start().getOrThrow()
        var handle = platform.handles.last()
        handle.request(); handle.feed(Short.MIN_VALUE); handle.request()
        handle.actions.put { _, _, _ -> throw IllegalStateException("native read") }
        handle.releaseCompleted()
        assertEquals(1L, recorder.getMetrics().totalSamplesRead)
        assertEquals(1, recorder.getMetrics().droppedFrames)
        assertEquals(1f, recorder.getMetrics().averageAmplitude, 0f)
        assertTrue(recorder.lastError!!.cause!!.message!!.contains("native read"))
        recorder.start().getOrThrow()
        handle = platform.handles.last()
        handle.request(); handle.feed(1, 2); handle.request()
        assertEquals(0, calls.get())
        recorder.close()
    }

    @Test fun `duration is complete-channel audio time not wall time and can exceed a second`() {
        val platform = Platform()
        val recorder = recorder(platform, AudioFormat.CHANNEL_IN_STEREO, bytes = 32_000)
        recorder.start().getOrThrow()
        val handle = platform.handles.single()
        handle.request()
        handle.actions.put { data, offset, _ -> data.fill(0, offset, offset + 10_001); 10_001 }
        handle.request()
        assertEquals(10_001L, recorder.getMetrics().totalSamplesRead)
        assertEquals(1_250L, recorder.getMetrics().recordingDurationMs)
        assertEquals(0f, recorder.getMetrics().averageAmplitude, 0f)
        assertEquals(0f, recorder.getMetrics().peakAmplitude, 0f)
        recorder.close()
        assertEquals(2, recorder.getMetrics().droppedFrames) // One unobserved chunk plus one incomplete tail.
    }

    @Test fun `positive stale read after stop contributes neither frames nor metrics`() {
        val platform = AndroidAudioRecorderTest.Platform()
        val gate = CountDownLatch(1)
        val entered = CountDownLatch(1)
        val recorder = AndroidAudioRecorder(RecordingConfig(), AudioRecordFactory(platform),
            { Thread(it).apply { isDaemon = true } }, 1)
        val calls = AtomicInteger()
        recorder.setAudioListener { calls.incrementAndGet() }
        recorder.start().getOrThrow()
        val handle = platform.handles.single()
        handle.awaitRead()
        handle.actions.put {
            entered.countDown()
            while (gate.count != 0L) try { gate.await() } catch (_: InterruptedException) { }
            it[0] = 123
            1
        }
        assertTrue(entered.await(5, TimeUnit.SECONDS))
        try { assertTrue(recorder.stop().isFailure) } finally { gate.countDown() }
        handle.awaitRelease()
        assertEquals(0, calls.get())
        assertEquals(RecordingMetrics(0, 0, 0f, 0f, 0), recorder.getMetrics())
        recorder.close()
    }
}
