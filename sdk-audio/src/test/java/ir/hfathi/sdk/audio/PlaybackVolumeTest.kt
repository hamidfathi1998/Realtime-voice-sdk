package ir.hfathi.sdk.audio

import org.junit.Assert.*
import org.junit.Test

class PlaybackVolumeTest {
    private class Handle(val delegate: AndroidAudioPlayerTest.Handle = AndroidAudioPlayerTest.Handle()) :
        AudioTrackAdapter by delegate, PlaybackVolumeControl {
        val gains = mutableListOf<Float>()
        var failure: Exception? = null
        override fun setPlaybackVolume(volume: Float) { failure?.let { throw it }; gains += volume }
        override fun play() { assertTrue(gains.isNotEmpty()); delegate.play() }
        override fun write(samples: ShortArray, offset: Int, size: Int) = delegate.write(samples, offset, size)
        override fun release() = delegate.release()
    }
    private class Platform : AudioTrackPlatform {
        val handles = mutableListOf<Handle>()
        var configure: (Handle) -> Unit = {}
        override fun minimumBufferSize(config: PlaybackConfig) = 1
        override fun create(config: PlaybackConfig): AudioTrackAdapter = Handle().also { configure(it); handles += it }
    }

    @Test fun `gain bounds are strict desired volume survives mute pause and stop restart`() {
        val p = Platform(); val player = AndroidAudioPlayer(factory = AudioTrackFactory(p))
        assertEquals(1f, player.getVolume()); assertFalse(player.isMuted())
        for (invalid in listOf(Float.NaN, Float.POSITIVE_INFINITY, Float.NEGATIVE_INFINITY, -0.1f, 1.1f)) {
            assertTrue(player.setVolume(invalid).exceptionOrNull() is IllegalArgumentException)
            assertEquals(1f, player.getVolume())
        }
        player.setVolume(0f).getOrThrow(); player.setMuted(true).getOrThrow()
        player.setVolume(0.4f).getOrThrow(); assertTrue(player.isMuted())
        player.start().getOrThrow(); val h = p.handles.single()
        assertEquals(listOf(0f), h.gains)
        player.setVolume(0.6f).getOrThrow(); player.setMuted(false).getOrThrow()
        assertEquals(listOf(0f, 0f, 0.6f), h.gains)
        player.pause().getOrThrow(); player.setVolume(0.2f).getOrThrow()
        player.setMuted(true).getOrThrow(); player.resume().getOrThrow()
        h.delegate.accept(1)
        player.write(AudioFrame.fromSamples(shortArrayOf(1234), 0, 24_000, 1)).getOrThrow()
        assertArrayEquals(shortArrayOf(1234), h.delegate.written().samples) // Mute is native gain, not PCM corruption.
        player.stop().getOrThrow(); assertTrue(player.isMuted()); assertEquals(0.2f, player.getVolume())
        player.start().getOrThrow(); assertEquals(listOf(0f), p.handles.last().gains)
        player.setMuted(false).getOrThrow(); player.setVolume(1f).getOrThrow()
        assertEquals(1f, player.getVolume()); assertFalse(player.isMuted()); player.close()
        assertTrue(p.handles.all { it.delegate.releases.get() == 1 })
    }

    @Test fun `unsupported or failed native gain does not fake success or change desired state`() {
        val raw = AndroidAudioPlayerTest.Platform()
        val player = AndroidAudioPlayer(factory = AudioTrackFactory(raw))
        player.start().getOrThrow()
        assertTrue(player.setVolume(0.5f).isFailure); assertTrue(player.setMuted(true).isFailure)
        assertEquals(1f, player.getVolume()); assertFalse(player.isMuted())
        player.setVolume(1f).getOrThrow(); player.setMuted(false).getOrThrow(); player.stop().getOrThrow()
        player.setVolume(0.5f).getOrThrow()
        assertTrue(player.start().isFailure); assertFalse(player.isPlaying())
        assertEquals(1, raw.handles.last().releases.get()); player.close()

        val p = Platform(); val engine = AndroidAudioPlayer(factory = AudioTrackFactory(p))
        engine.start().getOrThrow(); val h = p.handles.single(); val cause = IllegalStateException("native gain")
        h.failure = cause
        assertSame(cause, engine.setVolume(0.3f).exceptionOrNull())
        assertSame(cause, engine.setMuted(true).exceptionOrNull())
        assertTrue(engine.isPlaying()); assertEquals(1f, engine.getVolume()); assertFalse(engine.isMuted())
        engine.stop().getOrThrow(); p.configure = { it.failure = cause }
        assertSame(cause, engine.start().exceptionOrNull()!!.cause)
        assertEquals(0, p.handles.last().delegate.plays.get())
        assertEquals(1, p.handles.last().delegate.releases.get()); engine.close()
    }
}
