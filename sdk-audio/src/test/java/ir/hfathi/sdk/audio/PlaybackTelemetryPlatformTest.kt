package ir.hfathi.sdk.audio

import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], manifest = Config.NONE, shadows = [PlaybackAudioTrackShadow::class])
class PlaybackTelemetryPlatformTest {
    @Before fun reset() = PlaybackAudioTrackShadow.reset()

    @Test fun `Android reports unsigned playback frames and the actual native underrun counter`() {
        val handle = AudioTrackFactory().create(PlaybackConfig()).getOrThrow()
        val telemetry = handle as PlaybackTelemetryProvider
        PlaybackAudioTrackShadow.headPosition = -1
        PlaybackAudioTrackShadow.underruns = 7
        assertEquals(PlaybackTelemetry(0xffff_ffffL, 7), telemetry.playbackTelemetry())
        PlaybackAudioTrackShadow.headPosition = 0
        PlaybackAudioTrackShadow.underruns = 0
        assertEquals(PlaybackTelemetry(0, 0), telemetry.playbackTelemetry())
        handle.release()
    }

    @Test fun `native telemetry query failures propagate without manufacturing a reading`() {
        val handle = AudioTrackFactory().create(PlaybackConfig()).getOrThrow()
        val cause = IllegalStateException("native metrics")
        PlaybackAudioTrackShadow.telemetryFailure = cause
        assertSame(cause, assertThrows(IllegalStateException::class.java) {
            (handle as PlaybackTelemetryProvider).playbackTelemetry()
        })
        handle.release()
    }
}
