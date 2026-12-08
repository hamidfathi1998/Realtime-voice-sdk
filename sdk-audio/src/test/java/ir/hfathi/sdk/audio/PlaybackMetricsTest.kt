package ir.hfathi.sdk.audio

import android.media.AudioFormat
import org.junit.Assert.*
import org.junit.Test

class PlaybackMetricsTest {
    private class MeteredHandle : AudioTrackAdapter, PlaybackTelemetryProvider {
        val delegate = AndroidAudioPlayerTest.Handle()
        var head = 0L
        var underruns = 0
        var failure: Exception? = null
        override val isInitialized = true
        override val audioSessionId = 7
        override fun play() = delegate.play()
        override fun pause() = delegate.pause()
        override fun stop() = delegate.stop()
        override fun flush() = delegate.flush()
        override fun release() = delegate.release()
        override fun write(samples: ShortArray, offset: Int, size: Int) = delegate.write(samples, offset, size)
        override fun playbackTelemetry(): PlaybackTelemetry {
            failure?.let { throw it }
            return PlaybackTelemetry(head, underruns)
        }
    }

    private class Platform : AudioTrackPlatform {
        val handles = mutableListOf<MeteredHandle>()
        override fun minimumBufferSize(config: PlaybackConfig) = 1
        override fun create(config: PlaybackConfig): AudioTrackAdapter = MeteredHandle().also { handles += it }
    }

    @Test fun `zero metrics are immutable and native acceptance defines duration jitter and buffering estimate`() {
        var now = 0L
        val platform = Platform()
        val player = AndroidAudioPlayer(PlaybackConfig(4_000, AudioFormat.CHANNEL_OUT_STEREO),
            AudioTrackFactory(platform), 64, { Thread(it).apply { isDaemon = true } }, 1_000, { now })
        val empty = PlaybackMetrics(0, null, null, 0.0, 0)
        assertEquals(empty, player.getMetrics()); assertNull(player.lastTelemetryError)
        player.start().getOrThrow()
        val handle = platform.handles.single()
        handle.delegate.actions.add { _, _, _ -> now = 1_000_000; 8 }
        handle.delegate.actions.add { _, _, _ -> now = 4_000_000; 8 }
        val frame = AudioFrame.fromSamples(ShortArray(8), 0, 4_000, 2)
        player.write(frame).getOrThrow(); player.write(frame).getOrThrow()
        handle.delegate.written(); handle.delegate.written()
        player.pause().getOrThrow()
        handle.head = 2; handle.underruns = 3
        val metrics = player.getMetrics()
        assertEquals(16L, metrics.totalSamplesWritten)
        assertEquals(3, metrics.underruns)
        assertEquals(1.5, metrics.estimatedLatencyMs!!, 0.0)
        assertEquals(2.0, metrics.averageWriteJitterMs, 0.0)
        assertEquals(2L, metrics.playbackDurationMs)
        assertEquals(empty, empty.copy())
        player.resume().getOrThrow()
        handle.delegate.actions.add { _, _, _ -> now = 1_000_000_000; 8 }
        player.write(frame).getOrThrow(); handle.delegate.written(); player.pause().getOrThrow()
        val resumed = player.getMetrics()
        assertEquals(24L, resumed.totalSamplesWritten)
        assertEquals(3L, resumed.playbackDurationMs)
        assertEquals(2.0, resumed.averageWriteJitterMs, 0.0) // Pause gap was excluded.
        player.stop().getOrThrow()
        assertEquals(resumed, player.getMetrics())
        player.start().getOrThrow()
        assertEquals(0L, player.getMetrics().totalSamplesWritten)
        assertEquals(0.0, player.getMetrics().averageWriteJitterMs, 0.0)
        player.close()
    }

    @Test fun `unsupported telemetry stays unknown and zero native writes do not count samples`() {
        val platform = AndroidAudioPlayerTest.Platform()
        val player = AndroidAudioPlayer(PlaybackConfig(), AudioTrackFactory(platform))
        player.start().getOrThrow()
        val handle = platform.handles.single()
        handle.accept(0)
        player.write(AudioFrame.fromSamples(shortArrayOf(1), 0, 24_000, 1)).getOrThrow()
        handle.written(); player.pause().getOrThrow()
        assertEquals(PlaybackMetrics(0, null, null, 0.0, 0), player.getMetrics())
        assertNull(player.lastTelemetryError)
        player.close()
    }

    @Test fun `telemetry failures and invalid counters are explicit recoverable and never stop audio`() {
        val platform = Platform()
        val player = AndroidAudioPlayer(PlaybackConfig(), AudioTrackFactory(platform))
        player.start().getOrThrow(); val handle = platform.handles.single()
        val cause = IllegalStateException("telemetry")
        handle.failure = cause
        assertNull(player.getMetrics().underruns); assertSame(cause, player.lastTelemetryError)
        assertTrue(player.isPlaying()); assertNull(player.lastError)
        handle.failure = null
        for (head in listOf(-1L, 0x1_0000_0000L)) {
            handle.head = head
            assertNull(player.getMetrics().estimatedLatencyMs)
            assertTrue(player.lastTelemetryError is IllegalArgumentException)
        }
        handle.head = 0; handle.underruns = -1
        assertNull(player.getMetrics().underruns)
        assertTrue(player.lastTelemetryError is IllegalArgumentException)
        handle.underruns = 4
        assertEquals(4, player.getMetrics().underruns); assertNull(player.lastTelemetryError)
        assertEquals(0.0, player.getMetrics().estimatedLatencyMs!!, 0.0)
        player.close()
        assertEquals(4, player.getMetrics().underruns)
    }

    @Test fun `statistics handle stereo scalars clock jitter long duration and unsigned native wrap`() {
        val statistics = PlaybackStatistics(4_000, 2)
        statistics.reset()
        assertEquals(PlaybackMetrics(0, null, null, 0.0, 0), statistics.snapshot())
        statistics.written(8_001, 10)
        statistics.observe(PlaybackTelemetry(2, 1), 8)
        assertEquals(1_000L, statistics.snapshot().playbackDurationMs)
        assertEquals(1000.5, statistics.snapshot().estimatedLatencyMs!!, 0.0)
        statistics.written(8, 2_000_250_010)
        assertEquals(1_000.125, statistics.snapshot().averageWriteJitterMs, 0.000001)
        statistics.reset()
        repeat(5) { statistics.written(Int.MAX_VALUE, it.toLong() * 1_000_000) }
        statistics.observe(PlaybackTelemetry(0xffff_ffffL, 6), 0)
        statistics.observe(PlaybackTelemetry(1, 8), 0)
        val totalFrames = Int.MAX_VALUE.toLong() * 5 / 2
        assertEquals((totalFrames - 0x1_0000_0001L) / 4.0,
            statistics.snapshot().estimatedLatencyMs!!, 0.000001)
        assertEquals(8, statistics.snapshot().underruns)
        statistics.observe(PlaybackTelemetry(0xffff_fffeL, 8), 0)
        assertEquals(0.0, statistics.snapshot().estimatedLatencyMs!!, 0.0)
        statistics.unavailable()
        assertNull(statistics.snapshot().estimatedLatencyMs); assertNull(statistics.snapshot().underruns)
    }
}
