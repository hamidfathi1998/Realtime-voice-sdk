package ir.hfathi.sdk.audio

import ir.hfathi.sdk.core.models.VoiceError
import org.junit.Assert.*
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/** Real worker threads, controlled by queues/latches rather than timing sleeps. */
class AndroidAudioRecorderTest {
    internal class Handle : AudioRecordAdapter {
        override var isInitialized = true
        override val audioSessionId = 7
        val starts = AtomicInteger()
        val stops = AtomicInteger()
        val releases = AtomicInteger()
        val released = CountDownLatch(1)
        val reads = LinkedBlockingQueue<Int>()
        val actions = LinkedBlockingQueue<(ShortArray) -> Int>()
        var startFailure: Exception? = null
        var stopFailure: Exception? = null
        var releaseFailure: Exception? = null
        var uninterruptible: CountDownLatch? = null
        override fun startRecording() {
            starts.incrementAndGet()
            startFailure?.let { throw it }
        }
        override fun read(samples: ShortArray, offset: Int, size: Int): Int {
            assertEquals(0, offset)
            assertEquals(samples.size, size)
            reads.offer(size)
            val gate = uninterruptible
            if (gate != null) {
                while (gate.count != 0L) {
                    try { gate.await() } catch (_: InterruptedException) { /* Simulate a broken native driver. */ }
                }
                return -1
            }
            return actions.take()(samples)
        }
        override fun stop() {
            stops.incrementAndGet()
            stopFailure?.let { throw it }
        }
        override fun release() {
            releases.incrementAndGet()
            released.countDown()
            releaseFailure?.let { throw it }
        }
        fun awaitRead(): Int = reads.poll(5, TimeUnit.SECONDS) ?: error("No capture read")
        fun awaitRelease() { assertTrue("Capture did not release", released.await(5, TimeUnit.SECONDS)) }
    }

    internal class Platform : AudioRecordPlatform {
        val handles = mutableListOf<Handle>()
        var failure: Exception? = null
        var configure: (Handle) -> Unit = {}
        override fun minimumBufferSize(config: RecordingConfig): Int = 1
        override fun create(config: RecordingConfig): AudioRecordAdapter {
            failure?.let { throw it }
            return Handle().also { configure(it); handles += it }
        }
    }

    private fun recorder(platform: Platform, timeout: Long = 1_000,
                         thread: (Runnable) -> Thread = { Thread(it, "test-capture").apply { isDaemon = true } }) =
        AndroidAudioRecorder(RecordingConfig(), AudioRecordFactory(platform), thread, timeout)

    @Test fun `all legal transitions release each handle exactly once and remain restartable`() {
        val platform = Platform()
        val recorder = AndroidAudioRecorder(factory = AudioRecordFactory(platform))
        assertNull(recorder.lastError)
        assertFalse(recorder.isRecording())
        assertTrue(recorder.pause().isFailure)
        assertTrue(recorder.resume().isFailure)
        assertTrue(recorder.stop().isSuccess)
        recorder.setAudioListener { fail("Task 11 does not dispatch frames") }
        assertEquals(RecordingMetrics(0, 0, 0f, 0f, 0), recorder.getMetrics())
        try {
            recorder.start().getOrThrow()
            assertEquals(1024, platform.handles[0].awaitRead())
            assertTrue(recorder.isRecording())
            assertTrue(recorder.start().isFailure)
            assertTrue(recorder.resume().isFailure)
            recorder.pause().getOrThrow()
            assertFalse(recorder.isRecording())
            assertTrue(recorder.start().isFailure)
            assertTrue(recorder.pause().isFailure)
            recorder.resume().getOrThrow()
            platform.handles[1].awaitRead()
            recorder.stop().getOrThrow()
            recorder.stop().getOrThrow()
            recorder.start().getOrThrow()
            platform.handles[2].awaitRead()
        } finally { recorder.close() }
        assertEquals(3, platform.handles.size)
        platform.handles.forEach {
            assertEquals(1, it.starts.get()); assertEquals(1, it.stops.get()); assertEquals(1, it.releases.get())
        }
        // Default construction allocates no native resource until start.
        AndroidAudioRecorder().close()
        assertThrows(IllegalArgumentException::class.java) { recorder(platform, 0) }
        assertThrows(IllegalArgumentException::class.java) { recorder(platform, -1) }
    }

    @Test fun `stop from paused resets to idle and resume allocation failure can be retried`() {
        val platform = Platform()
        val recorder = recorder(platform)
        recorder.start().getOrThrow()
        platform.handles[0].awaitRead()
        recorder.pause().getOrThrow()
        platform.failure = SecurityException("revoked")
        assertTrue(recorder.resume().isFailure)
        assertTrue(recorder.lastError is VoiceError.AudioHardware)
        platform.failure = null
        recorder.resume().getOrThrow()
        assertNull(recorder.lastError)
        recorder.pause().getOrThrow()
        recorder.stop().getOrThrow()
        recorder.start().getOrThrow()
        recorder.close()
    }

    @Test fun `allocation denial initialization error and native start failure report causes`() {
        val platform = Platform()
        val recorder = recorder(platform)
        val denied = SecurityException("denied")
        platform.failure = denied
        assertSame(denied, recorder.start().exceptionOrNull()!!.cause)
        assertFalse(recorder.isRecording())
        platform.failure = null
        platform.configure = { it.isInitialized = false }
        assertTrue(recorder.start().isFailure)
        assertEquals(1, platform.handles.last().releases.get())
        val start = IllegalStateException("start")
        val stop = IllegalStateException("stop")
        val release = IllegalStateException("release")
        platform.configure = { it.startFailure = start; it.stopFailure = stop; it.releaseFailure = release }
        val failure = recorder.start().exceptionOrNull()!!
        assertSame(start, failure.cause)
        assertEquals(listOf(stop, release), failure.suppressed.toList())
        assertSame(failure, recorder.lastError)
        assertFalse(recorder.isRecording())
        assertEquals(1, platform.handles.last().releases.get())
        platform.configure = {}
        recorder.start().getOrThrow()
        recorder.close()
    }

    @Test fun `thread construction and launch errors clean up without leaking a handle`() {
        val platform = Platform()
        val construction = IllegalStateException("thread construction")
        val a = recorder(platform, thread = { throw construction })
        assertSame(construction, a.start().exceptionOrNull()!!.cause)
        assertEquals(0, platform.handles.last().stops.get())
        assertEquals(1, platform.handles.last().releases.get())
        val launch = IllegalThreadStateException("launch")
        val b = recorder(platform, thread = { task -> object : Thread(task) {
            override fun start() { throw launch }
        } })
        assertSame(launch, b.start().exceptionOrNull()!!.cause)
        assertEquals(1, platform.handles.last().stops.get())
        assertEquals(1, platform.handles.last().releases.get())
        b.close()
    }

    @Test fun `positive and empty reads are bounded and invalid counts stop capture`() {
        for (count in listOf(-1, -2, -3, -6, 1025)) {
            val platform = Platform()
            val recorder = recorder(platform)
            recorder.start().getOrThrow()
            val handle = platform.handles.single()
            assertEquals(1024, handle.awaitRead())
            handle.actions.put { 1 }
            handle.awaitRead()
            handle.actions.put { 0 }
            handle.awaitRead() // The zero path yielded, rather than dispatching an empty frame.
            handle.actions.put { count }
            handle.awaitRelease()
            assertFalse(recorder.isRecording())
            assertTrue(recorder.lastError!!.cause!!.message!!.contains("sample count"))
            assertEquals(1, handle.stops.get())
            assertEquals(1, handle.releases.get())
            recorder.close()
        }
        val platform = Platform()
        val recorder = AndroidAudioRecorder(RecordingConfig(bufferSize = RecordingConfig.MAX_BUFFER_SIZE_BYTES),
            AudioRecordFactory(platform))
        recorder.start().getOrThrow()
        assertEquals(AudioFrame.MAX_PAYLOAD_BYTES / 2, platform.handles.single().awaitRead())
        recorder.close()
    }

    @Test fun `read exception retains primary cause and cleanup errors are suppressed`() {
        val platform = Platform()
        val stop = IllegalStateException("stop")
        val release = IllegalStateException("release")
        platform.configure = { it.stopFailure = stop; it.releaseFailure = release }
        val recorder = recorder(platform)
        recorder.start().getOrThrow()
        val handle = platform.handles.single()
        handle.awaitRead()
        val read = SecurityException("permission revoked during read")
        handle.actions.put { throw read }
        handle.awaitRelease()
        assertSame(read, recorder.lastError!!.cause)
        assertEquals(listOf(stop, release), recorder.lastError!!.suppressed.toList())
        assertFalse(recorder.isRecording())
        recorder.close()
    }

    @Test fun `stop and release errors fail shutdown but still release only once`() {
        for (stopFailure in listOf(false, true)) {
            val platform = Platform()
            val cleanup = IllegalStateException("cleanup")
            platform.configure = { if (stopFailure) it.stopFailure = cleanup else it.releaseFailure = cleanup }
            val recorder = recorder(platform)
            recorder.start().getOrThrow()
            val handle = platform.handles.single()
            handle.awaitRead()
            assertSame(cleanup, recorder.stop().exceptionOrNull()!!.cause)
            assertFalse(recorder.isRecording())
            assertEquals(1, handle.releases.get())
            recorder.close()
        }
    }

    @Test fun `broken blocking read times out without unsafe release or a second worker`() {
        val gate = CountDownLatch(1)
        val platform = Platform().apply { configure = { it.uninterruptible = gate } }
        val recorder = recorder(platform, 1)
        recorder.start().getOrThrow()
        val handle = platform.handles.single()
        handle.awaitRead()
        try {
            assertTrue(recorder.pause().exceptionOrNull()!!.message!!.contains("timed out"))
            assertFalse(recorder.isRecording())
            assertTrue(recorder.start().isFailure)
            assertTrue(recorder.resume().isFailure)
            assertTrue(recorder.pause().isFailure)
            assertTrue(recorder.stop().isFailure) // Changes the pending pause into a full stop.
            assertEquals(0, handle.releases.get())
        } finally { gate.countDown(); handle.awaitRelease() }
        assertNull(recorder.lastError) // The stale negative read is cancellation, not a new error.
        assertEquals(1, handle.stops.get())
        assertEquals(1, handle.releases.get())
        recorder.close()
    }

    @Test fun `interrupted shutdown restores caller interrupt and defers unsafe release`() {
        val gate = CountDownLatch(1)
        val platform = Platform().apply { configure = { it.uninterruptible = gate } }
        val recorder = recorder(platform)
        recorder.start().getOrThrow()
        val handle = platform.handles.single()
        handle.awaitRead()
        try {
            Thread.currentThread().interrupt()
            assertTrue(recorder.stop().exceptionOrNull()!!.cause is InterruptedException)
            assertTrue(Thread.interrupted()) // Also clear the test thread's flag.
            assertEquals(0, handle.releases.get())
        } finally {
            Thread.interrupted()
            gate.countDown()
            handle.awaitRelease()
            recorder.close()
        }
    }

    @Test fun `reentrant capture-thread shutdown never self joins`() {
        val platform = Platform()
        val recorder = recorder(platform)
        recorder.start().getOrThrow()
        val handle = platform.handles.single()
        handle.awaitRead()
        handle.actions.put { recorder.stop().getOrThrow(); 1 }
        handle.awaitRelease()
        assertNull(recorder.lastError)
        assertFalse(recorder.isRecording())
        assertEquals(1, handle.releases.get())
        recorder.close()
    }

    @Test fun `concurrent calls allocate only one worker and release once`() {
        val platform = Platform()
        val recorder = recorder(platform)
        val gate = CountDownLatch(1)
        val results = LinkedBlockingQueue<Result<Unit>>()
        val starters = List(2) { Thread { gate.await(); results.put(recorder.start()) }.apply { start() } }
        gate.countDown()
        starters.forEach { it.join(5_000); assertFalse(it.isAlive) }
        assertEquals(1, List(2) { results.take() }.count { it.isSuccess })
        val handle = platform.handles.single()
        handle.awaitRead()
        val stoppers = List(2) { Thread { results.put(recorder.stop()) }.apply { start() } }
        stoppers.forEach { it.join(5_000); assertFalse(it.isAlive) }
        assertTrue(List(2) { results.take() }.all { it.isSuccess })
        assertEquals(1, handle.releases.get())
        assertEquals(1, handle.stops.get())
        recorder.close()
    }
}
