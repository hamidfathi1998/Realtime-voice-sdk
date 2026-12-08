package ir.hfathi.sdk.audio

import org.junit.Assert.*
import org.junit.Test

class AudioEffectsTest {
    internal class Handle : AudioEffectAdapter {
        var enables = 0
        var releases = 0
        var enableFailure: Exception? = null
        var releaseFailure: Exception? = null
        override fun enable() { enables++; enableFailure?.let { throw it } }
        override fun release() { releases++; releaseFailure?.let { throw it } }
    }
    internal class Provider : AudioEffectProvider {
        val available = AudioEffectType.entries.toMutableSet()
        val handles = mutableListOf<Handle>()
        val sessions = mutableListOf<Int>()
        var queryFailure: Exception? = null
        var createFailure: Exception? = null
        var createNull = false
        var configure: (Handle) -> Unit = {}
        override fun isAvailable(type: AudioEffectType): Boolean { queryFailure?.let { throw it }; return type in available }
        override fun create(type: AudioEffectType, audioSessionId: Int): AudioEffectAdapter? {
            createFailure?.let { throw it }; sessions += audioSessionId
            if (createNull) return null
            return Handle().also { configure(it); handles += it }
        }
    }

    @Test fun `real capabilities explicit activation disable and close have independent ownership`() {
        for (session in listOf(0, -1)) assertThrows(IllegalArgumentException::class.java) { AudioEffects(session) }
        AudioEffects(7).close() // Default Android provider allocates nothing until requested.
        val p = Provider(); p.available.clear(); val effects = AudioEffects(9, p)
        assertTrue(effects.getCapabilities().getOrThrow().values.all { !it })
        assertTrue(effects.enable(AudioEffectType.NOISE_SUPPRESSION).exceptionOrNull() is UnsupportedOperationException)
        assertTrue(p.handles.isEmpty()); assertTrue(effects.getEnabledEffects().isEmpty())
        p.available += AudioEffectType.entries
        assertTrue(effects.getCapabilities().getOrThrow().values.all { it })
        AudioEffectType.entries.forEach { effects.enable(it).getOrThrow(); effects.enable(it).getOrThrow() }
        assertEquals(listOf(9, 9, 9), p.sessions); assertTrue(p.handles.all { it.enables == 1 })
        val snapshot = effects.getEnabledEffects()
        effects.disable(AudioEffectType.ACOUSTIC_ECHO_CANCELLATION).getOrThrow()
        effects.disable(AudioEffectType.ACOUSTIC_ECHO_CANCELLATION).getOrThrow()
        assertEquals(3, snapshot.size); assertEquals(2, effects.getEnabledEffects().size)
        effects.close(); effects.close(); assertTrue(effects.getEnabledEffects().isEmpty())
        assertTrue(p.handles.all { it.releases == 1 })
        assertTrue(effects.enable(AudioEffectType.NOISE_SUPPRESSION).isFailure)
        assertTrue(effects.disable(AudioEffectType.NOISE_SUPPRESSION).isFailure)
    }

    @Test fun `query allocation null activation and activation cleanup errors preserve truth and causes`() {
        val p = Provider(); val effects = AudioEffects(7, p); val type = AudioEffectType.NOISE_SUPPRESSION
        val cause = IllegalStateException("effect failure")
        p.queryFailure = cause
        assertSame(cause, effects.getCapabilities().exceptionOrNull()); assertSame(cause, effects.enable(type).exceptionOrNull())
        p.queryFailure = null; p.createFailure = cause
        assertSame(cause, effects.enable(type).exceptionOrNull()); p.createFailure = null
        p.createNull = true; assertTrue(effects.enable(type).isFailure); p.createNull = false
        p.configure = { it.enableFailure = cause }
        assertSame(cause, effects.enable(type).exceptionOrNull()); assertEquals(1, p.handles.last().releases)
        val cleanup = IllegalStateException("release after enable")
        p.configure = { it.enableFailure = cause; it.releaseFailure = cleanup }
        assertSame(cause, effects.enable(type).exceptionOrNull()); assertEquals(listOf(cleanup), cause.suppressed.toList())
        assertTrue(effects.getEnabledEffects().isEmpty()); effects.close()
        assertTrue(p.handles.all { it.releases == 1 })
    }

    @Test fun `close releases every effect once despite errors and disable release failures cannot double free`() {
        val p = Provider(); val effects = AudioEffects(7, p)
        AudioEffectType.entries.forEach { effects.enable(it).getOrThrow() }
        val failures = List(2) { IllegalStateException("cleanup $it") }
        p.handles[0].releaseFailure = failures[0]; p.handles[1].releaseFailure = failures[1]
        assertSame(failures[0], assertThrows(IllegalStateException::class.java) { effects.close() })
        assertEquals(listOf(failures[1]), failures[0].suppressed.toList())
        effects.close(); assertTrue(p.handles.all { it.releases == 1 })
        val other = AudioEffects(7, p); other.enable(AudioEffectType.NOISE_SUPPRESSION).getOrThrow()
        p.handles.last().releaseFailure = failures[1]
        assertSame(failures[1], other.disable(AudioEffectType.NOISE_SUPPRESSION).exceptionOrNull())
        other.close(); assertEquals(1, p.handles.last().releases)
    }

    @Test fun `a reused native exception cannot abort remaining cleanup through self suppression`() {
        val p = Provider(); val cause = IllegalStateException("reused native exception")
        val effects = AudioEffects(7, p)
        p.configure = { it.enableFailure = cause; it.releaseFailure = cause }
        assertSame(cause, effects.enable(AudioEffectType.NOISE_SUPPRESSION).exceptionOrNull())
        assertTrue(cause.suppressed.isEmpty()); p.configure = { it.releaseFailure = cause }
        AudioEffectType.entries.forEach { effects.enable(it).getOrThrow() }
        assertSame(cause, assertThrows(IllegalStateException::class.java) { effects.close() })
        assertTrue(cause.suppressed.isEmpty()); assertTrue(p.handles.all { it.releases == 1 })
    }
}
