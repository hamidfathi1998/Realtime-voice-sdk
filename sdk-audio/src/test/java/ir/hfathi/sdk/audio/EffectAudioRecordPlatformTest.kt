package ir.hfathi.sdk.audio

import org.junit.Assert.*
import org.junit.Test

class EffectAudioRecordPlatformTest {
    @Test fun `empty requests delegate without effects and low level handles retain native read stop semantics`() {
        EffectAudioRecordPlatform(emptySet()) // Public Android defaults allocate nothing.
        val raw = AndroidAudioRecorderTest.Platform()
        val p = AudioEffectsTest.Provider()
        val handle = AudioRecordFactory(EffectAudioRecordPlatform(emptySet(), p, raw)).create(RecordingConfig()).getOrThrow()
        assertTrue(handle.isInitialized); assertEquals(7, handle.audioSessionId)
        handle.startRecording(); val native = raw.handles.single()
        native.actions.put { samples -> samples[0] = -123; 1 }
        val samples = ShortArray(4)
        assertEquals(1, handle.read(samples, 0, 4)); assertEquals((-123).toShort(), samples[0])
        handle.stop(); handle.startRecording(); handle.release(); handle.release()
        assertEquals(2, native.starts.get()); assertEquals(1, native.stops.get()); assertEquals(1, native.releases.get())
        assertTrue(p.handles.isEmpty())
        assertThrows(IllegalStateException::class.java) { handle.startRecording() }
        AudioRecordFactory(EffectAudioRecordPlatform(emptySet(), platform = raw)).create(RecordingConfig()).getOrThrow().release()
    }

    @Test fun `recorder pause resume stop allocate and release opt in effects with each actual session`() {
        val raw = AndroidAudioRecorderTest.Platform(); val p = AudioEffectsTest.Provider()
        val requested = AudioEffectType.entries.toMutableSet()
        val platform = EffectAudioRecordPlatform(requested, p, raw); requested.clear()
        val recorder = AndroidAudioRecorder(factory = AudioRecordFactory(platform))
        recorder.start().getOrThrow(); raw.handles.last().awaitRead(); recorder.pause().getOrThrow()
        assertEquals(3, p.handles.size); assertTrue(p.handles.all { it.releases == 1 })
        recorder.resume().getOrThrow(); raw.handles.last().awaitRead(); recorder.stop().getOrThrow(); recorder.close()
        assertEquals(6, p.handles.size); assertTrue(p.handles.all { it.enables == 1 && it.releases == 1 })
        assertTrue(raw.handles.all { it.releases.get() == 1 }); assertTrue(p.sessions.all { it == 7 })
    }

    @Test fun `partial effect setup failure prevents capture and releases effects and native track`() {
        val raw = AndroidAudioRecorderTest.Platform(); val p = AudioEffectsTest.Provider()
        val cause = IllegalStateException("second effect failed")
        p.configure = { if (p.handles.size == 1) it.enableFailure = cause }
        val recorder = AndroidAudioRecorder(factory = AudioRecordFactory(
            EffectAudioRecordPlatform(AudioEffectType.entries.toSet(), p, raw)))
        assertSame(cause, recorder.start().exceptionOrNull()!!.cause)
        assertFalse(recorder.isRecording()); assertEquals(0, raw.handles.single().starts.get())
        assertEquals(1, raw.handles.single().releases.get()); assertEquals(2, p.handles.size)
        assertTrue(p.handles.all { it.releases == 1 }); recorder.close()
        p.configure = {}
        recorder.start().getOrThrow(); raw.handles.last().awaitRead(); recorder.close()
        assertTrue(p.handles.all { it.releases == 1 })
    }

    @Test fun `low level retries setup instead of silently passing through and retains effects across native restarts`() {
        val raw = AndroidAudioRecorderTest.Platform(); val p = AudioEffectsTest.Provider()
        p.createNull = true
        val handle = AudioRecordFactory(EffectAudioRecordPlatform(setOf(AudioEffectType.NOISE_SUPPRESSION), p, raw))
            .create(RecordingConfig()).getOrThrow()
        assertThrows(IllegalStateException::class.java) { handle.startRecording() }
        assertEquals(0, raw.handles.single().starts.get())
        p.createNull = false; handle.startRecording(); handle.stop(); handle.startRecording()
        assertEquals(1, p.handles.size); assertEquals(1, p.handles.single().enables)
        handle.release(); assertEquals(1, p.handles.single().releases)
    }

    @Test fun `effect cleanup errors do not skip native release and secondary cleanup is suppressed`() {
        for (effectFails in listOf(false, true)) for (recordFails in listOf(false, true)) {
            val raw = AndroidAudioRecorderTest.Platform(); val p = AudioEffectsTest.Provider()
            val handle = AudioRecordFactory(EffectAudioRecordPlatform(setOf(AudioEffectType.NOISE_SUPPRESSION), p, raw))
                .create(RecordingConfig()).getOrThrow()
            handle.startRecording()
            val first = IllegalStateException("effect release"); val second = IllegalStateException("record release")
            if (effectFails) p.handles.single().releaseFailure = first
            if (recordFails) raw.handles.single().releaseFailure = second
            val failure = runCatching { handle.release() }.exceptionOrNull()
            when {
                effectFails -> { assertSame(first, failure); assertEquals(if (recordFails) listOf(second) else emptyList<Exception>(), first.suppressed.toList()) }
                recordFails -> assertSame(second, failure)
                else -> assertNull(failure)
            }
            handle.release(); assertEquals(1, p.handles.single().releases); assertEquals(1, raw.handles.single().releases.get())
        }
        val raw = AndroidAudioRecorderTest.Platform().apply { configure = { it.isInitialized = false } }
        assertTrue(AudioRecordFactory(EffectAudioRecordPlatform(setOf(AudioEffectType.NOISE_SUPPRESSION),
            AudioEffectsTest.Provider(), raw)).create(RecordingConfig()).isFailure)
        assertEquals(1, raw.handles.single().releases.get())
    }

    @Test fun `the same exception from effect and record release remains the primary failure`() {
        val raw = AndroidAudioRecorderTest.Platform(); val p = AudioEffectsTest.Provider()
        val handle = AudioRecordFactory(EffectAudioRecordPlatform(setOf(AudioEffectType.NOISE_SUPPRESSION), p, raw))
            .create(RecordingConfig()).getOrThrow()
        handle.startRecording(); val cause = IllegalStateException("same cleanup exception")
        p.handles.single().releaseFailure = cause; raw.handles.single().releaseFailure = cause
        assertSame(cause, assertThrows(IllegalStateException::class.java) { handle.release() })
        assertTrue(cause.suppressed.isEmpty()); assertEquals(1, raw.handles.single().releases.get())
        handle.release()
    }
}
