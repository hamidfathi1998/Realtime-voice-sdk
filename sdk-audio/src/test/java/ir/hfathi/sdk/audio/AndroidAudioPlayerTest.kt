package ir.hfathi.sdk.audio

import android.media.AudioFormat
import org.junit.Assert.*
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

class AndroidAudioPlayerTest {
    data class Write(val offset: Int, val requested: Int, val samples: ShortArray, val count: Int)
    class Handle : AudioTrackAdapter {
        override val isInitialized = true
        override val audioSessionId = 7
        val actions = LinkedBlockingQueue<(ShortArray, Int, Int) -> Int>()
        val writes = LinkedBlockingQueue<Write>()
        val released = CountDownLatch(1)
        val plays = AtomicInteger()
        val pauses = AtomicInteger()
        val stops = AtomicInteger()
        val flushes = AtomicInteger()
        val releases = AtomicInteger()
        var playFailure: Exception? = null
        var pauseFailure: Exception? = null
        var stopFailure: Exception? = null
        var flushFailure: Exception? = null
        var releaseFailure: Exception? = null
        override fun play() { plays.incrementAndGet(); playFailure?.let { throw it } }
        override fun pause() { pauses.incrementAndGet(); pauseFailure?.let { throw it } }
        override fun stop() { stops.incrementAndGet(); stopFailure?.let { throw it } }
        override fun flush() { flushes.incrementAndGet(); flushFailure?.let { throw it } }
        override fun release() {
            releases.incrementAndGet(); released.countDown(); releaseFailure?.let { throw it }
        }
        override fun write(samples: ShortArray, offset: Int, size: Int): Int {
            val action = actions.poll() ?: return 0
            val count = action(samples, offset, size)
            writes.add(Write(offset, size, samples.copyOfRange(offset, offset + size), count))
            return count
        }
        fun accept(count: Int) { actions.put { _, _, _ -> count } }
        fun written(): Write = writes.poll(5, TimeUnit.SECONDS) ?: error("Missing native write")
        fun awaitRelease() { assertTrue(released.await(5, TimeUnit.SECONDS)) }
    }

    class Platform : AudioTrackPlatform {
        val handles = mutableListOf<Handle>()
        var minimum = 1
        var configure: (Handle) -> Unit = {}
        override fun minimumBufferSize(config: PlaybackConfig) = minimum
        override fun create(config: PlaybackConfig): AudioTrackAdapter = Handle().also {
            configure(it); handles += it
        }
    }

    private fun player(platform: Platform, capacity: Int = 16,
                       newThread: (Runnable) -> Thread = { Thread(it).apply { isDaemon = true } },
                       timeout: Long = 1_000, config: PlaybackConfig = PlaybackConfig()) =
        AndroidAudioPlayer(config, AudioTrackFactory(platform), capacity, newThread, timeout)

    private fun frame(vararg samples: Short, rate: Int = 24_000, channels: Int = 1) =
        AudioFrame.fromSamples(samples, 0, rate, channels)

    @Test fun `public defaults and queue validation do not start hardware`() {
        AndroidAudioPlayer().close()
        for (capacity in listOf(0, -2, 1_048_578, 3)) {
            try { player(Platform(), capacity); fail("Invalid capacity $capacity") }
            catch (_: IllegalArgumentException) { }
        }
        try { player(Platform(), capacity = 2,
            config = PlaybackConfig(channelConfig = AudioFormat.CHANNEL_OUT_STEREO)); fail() }
        catch (_: IllegalArgumentException) { }
        try { player(Platform(), timeout = 0); fail() } catch (_: IllegalArgumentException) { }
        player(Platform(), 1_048_576).close()
    }

    @Test fun `all lifecycle transitions and invalid writes are explicit`() {
        val platform = Platform()
        val player = player(platform)
        assertFalse(player.isPlaying())
        assertTrue(player.pause().isFailure); assertTrue(player.resume().isFailure)
        assertTrue(player.write(frame(1)).isFailure)
        player.stop().getOrThrow()
        player.start().getOrThrow()
        val handle = platform.handles.single()
        assertTrue(player.isPlaying()); assertNull(player.lastError)
        assertTrue(player.start().isFailure); assertTrue(player.resume().isFailure)
        player.pause().getOrThrow()
        assertFalse(player.isPlaying()); assertEquals(1, handle.pauses.get())
        assertTrue(player.write(frame(1)).isFailure); assertTrue(player.pause().isFailure)
        assertTrue(player.start().isFailure)
        player.resume().getOrThrow()
        assertTrue(player.isPlaying()); assertEquals(2, handle.plays.get())
        player.stop().getOrThrow(); player.close()
        assertFalse(player.isPlaying()); assertTrue(player.write(frame(1)).isFailure)
        assertEquals(1, handle.stops.get()); assertEquals(1, handle.flushes.get())
        assertEquals(1, handle.releases.get())
        player.start().getOrThrow(); player.close()
        assertEquals(2, platform.handles.size)
    }

    @Test fun `partial zero and full native buffers preserve FIFO offsets and exact PCM`() {
        val platform = Platform()
        lateinit var worker: Thread
        val player = player(platform, capacity = 8, newThread = { task ->
            Thread(task).apply { isDaemon = true; worker = this }
        })
        player.start().getOrThrow()
        val handle = platform.handles.single()
        try {
            player.write(frame(1, -2, 3, Short.MIN_VALUE)).getOrThrow()
            assertTrue(player.write(frame(5)).isFailure) // Full bounded queue; zero native writes cannot free it.
            handle.accept(0)
            assertEquals(0, handle.written().count)
            handle.accept(1)
            assertEquals(0, handle.written().offset)
            player.pause().getOrThrow() // Barrier after the first accepted sample.
            val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
            while (worker.state != Thread.State.WAITING && System.nanoTime() < deadline) Thread.yield()
            assertEquals(Thread.State.WAITING, worker.state) // Worker observed PAUSED with queued PCM.
            assertTrue(player.write(frame(5)).isFailure)
            assertTrue(handle.writes.isEmpty())
            player.resume().getOrThrow()
            player.write(frame(5)).getOrThrow() // The one freed scalar sample is available.
            handle.accept(3)
            val tail = handle.written()
            assertEquals(1, tail.offset); assertEquals(3, tail.requested)
            assertArrayEquals(shortArrayOf(-2, 3, Short.MIN_VALUE), tail.samples)
            handle.accept(1)
            val next = handle.written()
            assertEquals(0, next.offset); assertArrayEquals(shortArrayOf(5), next.samples)
            player.pause().getOrThrow()
            assertTrue(handle.writes.isEmpty()) // Empty queue produces no extra data.
        } finally { player.close() }
    }

    @Test fun `format validation rejects rate and channel mismatch without native writes`() {
        val platform = Platform()
        val player = AndroidAudioPlayer(PlaybackConfig(), AudioTrackFactory(platform), 8)
        player.start().getOrThrow()
        try {
            assertTrue(player.write(frame(1, rate = 48_000)).exceptionOrNull() is IllegalArgumentException)
            assertTrue(player.write(frame(1, 2, channels = 2)).exceptionOrNull() is IllegalArgumentException)
            assertTrue(platform.handles.single().writes.isEmpty())
        } finally { player.close() }
    }

    @Test fun `factory thread creation native play and thread start failures release deterministically`() {
        val unsupported = Platform().apply { minimum = -1 }
        val noTrack = player(unsupported)
        assertTrue(noTrack.start().isFailure); assertNotNull(noTrack.lastError)
        assertTrue(unsupported.handles.isEmpty()); noTrack.close()
        for (stage in 0..2) {
            val cause = SecurityException("start failure $stage")
            val platform = Platform().apply { if (stage == 1) configure = { it.playFailure = cause } }
            val player = player(platform, newThread = { task ->
                if (stage == 0) throw cause
                object : Thread(task) { override fun start() { throw cause } }
            })
            assertSame(cause, player.start().exceptionOrNull()!!.cause)
            assertFalse(player.isPlaying())
            val handle = platform.handles.single()
            assertEquals(1, handle.stops.get()); assertEquals(1, handle.flushes.get())
            assertEquals(1, handle.releases.get()); player.close()
        }
    }

    @Test fun `pause and resume failure release and permit a clean restart`() {
        for (pauseFails in listOf(true, false)) {
            val platform = Platform(); val player = player(platform)
            player.start().getOrThrow()
            val handle = platform.handles.single(); val cause = IllegalStateException("transition")
            val result = if (pauseFails) {
                handle.pauseFailure = cause; player.pause()
            } else {
                player.pause().getOrThrow(); handle.playFailure = cause; player.resume()
            }
            assertSame(cause, result.exceptionOrNull()!!.cause)
            assertFalse(player.isPlaying()); assertEquals(1, handle.releases.get())
            player.start().getOrThrow(); assertNull(player.lastError); player.close()
        }
    }

    @Test fun `negative oversized and throwing native writes fail without corrupt retry`() {
        for (result in listOf(-1, 2, null)) {
            val platform = Platform(); val player = player(platform)
            player.start().getOrThrow(); val handle = platform.handles.single()
            handle.actions.put { _, _, _ -> result ?: throw InterruptedException("write failed") }
            player.write(frame(1)).getOrThrow(); handle.awaitRelease()
            assertFalse(player.isPlaying()); assertNotNull(player.lastError)
            assertEquals(1, handle.releases.get())
            player.start().getOrThrow(); assertNull(player.lastError); player.close()
        }
    }

    @Test fun `primary write failure retains all cleanup errors and cleanup alone can fail stop`() {
        val platform = Platform(); val player = player(platform)
        player.start().getOrThrow(); val handle = platform.handles.single()
        val primary = SecurityException("native write")
        val errors = List(3) { IllegalStateException("cleanup $it") }
        handle.stopFailure = errors[0]; handle.flushFailure = errors[1]; handle.releaseFailure = errors[2]
        handle.actions.put { _, _, _ -> throw primary }
        player.write(frame(1)).getOrThrow(); handle.awaitRelease()
        assertFalse(player.isPlaying())
        assertSame(primary, player.lastError!!.cause)
        assertEquals(errors, player.lastError!!.suppressed.toList()); player.close()
        for (stage in 0..2) {
            val p = Platform(); val engine = player(p); engine.start().getOrThrow()
            val h = p.handles.single(); val cause = IllegalStateException("single cleanup")
            when (stage) { 0 -> h.stopFailure = cause; 1 -> h.flushFailure = cause; else -> h.releaseFailure = cause }
            assertSame(cause, engine.stop().exceptionOrNull()!!.cause)
            assertEquals(1, h.releases.get()); engine.close()
        }
    }

    @Test fun `reentrant worker stop discards queued PCM and ignores stale positive write`() {
        val platform = Platform(); val player = player(platform)
        player.start().getOrThrow(); val handle = platform.handles.single()
        handle.actions.put { _, _, _ -> player.stop().getOrThrow(); 1 }
        player.write(frame(1, 2)).getOrThrow(); handle.awaitRelease()
        assertFalse(player.isPlaying()); assertNull(player.lastError)
        assertEquals(1, handle.releases.get()); player.close()
    }

    @Test fun `native cancellation exception after reentrant stop is suppressed`() {
        val platform = Platform(); val player = player(platform)
        player.start().getOrThrow(); val handle = platform.handles.single()
        handle.actions.put { _, _, _ ->
            player.stop().getOrThrow()
            throw InterruptedException("native write unblocked by cancellation")
        }
        player.write(frame(1)).getOrThrow(); handle.awaitRelease()
        assertFalse(player.isPlaying()); assertNull(player.lastError)
        assertEquals(1, handle.releases.get()); player.close()
    }

    @Test fun `timeout and interruption retain handle until worker exits and prevent a second worker`() {
        for (interrupt in listOf(false, true)) {
            val gate = CountDownLatch(1); val entered = CountDownLatch(1)
            val platform = Platform()
            val player = player(platform, timeout = 1, newThread = { task ->
                Thread {
                    entered.countDown()
                    while (gate.count != 0L) try { gate.await() } catch (_: InterruptedException) { }
                    task.run()
                }.apply { isDaemon = true }
            })
            player.start().getOrThrow(); assertTrue(entered.await(5, TimeUnit.SECONDS))
            val handle = platform.handles.single()
            try {
                if (interrupt) Thread.currentThread().interrupt()
                val failure = player.stop().exceptionOrNull()!!
                if (interrupt) {
                    assertTrue(failure.cause is InterruptedException); assertTrue(Thread.interrupted())
                } else assertTrue(failure.message!!.contains("timed out"))
                assertTrue(player.start().isFailure); assertTrue(player.pause().isFailure)
                assertTrue(player.resume().isFailure); assertTrue(player.write(frame(1)).isFailure)
                assertTrue(player.setVolume(0.5f).isFailure); assertTrue(player.setMuted(true).isFailure)
                assertEquals(0, handle.releases.get())
            } finally { Thread.interrupted(); gate.countDown(); handle.awaitRelease(); player.close() }
            assertEquals(1, handle.releases.get())
        }
    }

    @Test fun `concurrent starts and stops allocate and release one native handle`() {
        val platform = Platform(); val player = player(platform)
        val gate = CountDownLatch(1); val results = LinkedBlockingQueue<Result<Unit>>()
        val starters = List(2) { Thread { gate.await(); results.put(player.start()) }.apply { start() } }
        gate.countDown(); starters.forEach { it.join(5_000); assertFalse(it.isAlive) }
        assertEquals(1, List(2) { results.take() }.count { it.isSuccess })
        val stoppers = List(2) { Thread { results.put(player.stop()) }.apply { start() } }
        stoppers.forEach { it.join(5_000); assertFalse(it.isAlive) }
        assertTrue(List(2) { results.take() }.all { it.isSuccess })
        assertEquals(1, platform.handles.single().releases.get()); player.close()
    }

    @Test fun `stop interrupts a definitely parked empty worker without reporting cancellation as failure`() {
        lateinit var worker: Thread
        val platform = Platform()
        val player = player(platform, newThread = { task ->
            Thread(task).apply { isDaemon = true; worker = this }
        })
        player.start().getOrThrow()
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
        while (worker.state != Thread.State.WAITING && System.nanoTime() < deadline) Thread.yield()
        assertEquals(Thread.State.WAITING, worker.state)
        player.stop().getOrThrow()
        assertNull(player.lastError)
        assertEquals(1, platform.handles.single().releases.get())
        player.close()
    }
}
