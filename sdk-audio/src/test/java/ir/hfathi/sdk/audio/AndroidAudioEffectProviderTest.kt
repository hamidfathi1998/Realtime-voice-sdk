package ir.hfathi.sdk.audio

import android.media.audiofx.AcousticEchoCanceler
import android.media.audiofx.AudioEffect
import android.media.audiofx.AutomaticGainControl
import android.media.audiofx.NoiseSuppressor
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.shadow.api.Shadow

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], manifest = Config.NONE, shadows = [NativeEffectShadow::class,
    AecEffectShadow::class, NsEffectShadow::class, AgcEffectShadow::class])
class AndroidAudioEffectProviderTest {
    @Before fun reset() {
        EffectFixture.available = false; EffectFixture.returnNull = false
        EffectFixture.enabled = true; EffectFixture.enableResult = AudioEffect.SUCCESS
        EffectFixture.created.clear(); EffectFixture.releases = 0
    }

    @Test fun `Android availability creation session activation and release are real delegated operations`() {
        val p = AndroidAudioEffectProvider()
        AudioEffectType.entries.forEach { assertFalse(p.isAvailable(it)) }
        EffectFixture.available = true
        for (type in AudioEffectType.entries) {
            assertTrue(p.isAvailable(type))
            EffectFixture.returnNull = true; assertNull(p.create(type, 18))
            EffectFixture.returnNull = false
            val handle = p.create(type, 18)!!; handle.enable(); handle.release()
        }
        assertEquals(3, EffectFixture.releases)
        assertEquals(AudioEffectType.entries.flatMap { listOf(it to 18, it to 18) }, EffectFixture.created)
    }

    @Test fun `native enable rejection or false enabled status never claims processing`() {
        val handle = AndroidAudioEffectProvider().create(AudioEffectType.NOISE_SUPPRESSION, 7)!!
        EffectFixture.enableResult = AudioEffect.ERROR_INVALID_OPERATION
        assertThrows(IllegalStateException::class.java) { handle.enable() }
        EffectFixture.enableResult = AudioEffect.SUCCESS; EffectFixture.enabled = false
        assertThrows(IllegalStateException::class.java) { handle.enable() }
        handle.release(); assertEquals(1, EffectFixture.releases)
    }
}

internal object EffectFixture {
    var available = false
    var returnNull = false
    var enableResult = AudioEffect.SUCCESS
    var enabled = true
    var releases = 0
    val created = mutableListOf<Pair<AudioEffectType, Int>>()
    fun <T> create(type: AudioEffectType, session: Int, klass: Class<T>): T? {
        created += type to session
        return if (returnNull) null else Shadow.newInstanceOf(klass)
    }
}

@Implements(AudioEffect::class)
open class NativeEffectShadow {
    @Implementation fun setEnabled(enabled: Boolean): Int { check(enabled); return EffectFixture.enableResult }
    @Implementation fun getEnabled(): Boolean = EffectFixture.enabled
    @Implementation fun release() { EffectFixture.releases++ }
}

@Implements(AcousticEchoCanceler::class)
class AecEffectShadow : NativeEffectShadow() {
    companion object {
        @JvmStatic @Implementation fun isAvailable(): Boolean = EffectFixture.available
        @JvmStatic @Implementation fun create(session: Int): AcousticEchoCanceler? = EffectFixture.create(
            AudioEffectType.ACOUSTIC_ECHO_CANCELLATION, session, AcousticEchoCanceler::class.java)
    }
}
@Implements(NoiseSuppressor::class)
class NsEffectShadow : NativeEffectShadow() {
    companion object {
        @JvmStatic @Implementation fun isAvailable(): Boolean = EffectFixture.available
        @JvmStatic @Implementation fun create(session: Int): NoiseSuppressor? = EffectFixture.create(
            AudioEffectType.NOISE_SUPPRESSION, session, NoiseSuppressor::class.java)
    }
}
@Implements(AutomaticGainControl::class)
class AgcEffectShadow : NativeEffectShadow() {
    companion object {
        @JvmStatic @Implementation fun isAvailable(): Boolean = EffectFixture.available
        @JvmStatic @Implementation fun create(session: Int): AutomaticGainControl? = EffectFixture.create(
            AudioEffectType.AUTOMATIC_GAIN_CONTROL, session, AutomaticGainControl::class.java)
    }
}
