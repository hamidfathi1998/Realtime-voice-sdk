package ir.hfathi.sdk.audio

enum class AudioEffectType { ACOUSTIC_ECHO_CANCELLATION, NOISE_SUPPRESSION, AUTOMATIC_GAIN_CONTROL }

interface AudioEffectAdapter {
    /** Throw if the native effect refuses activation; never substitute pass-through. */
    fun enable()
    fun release()
}

interface AudioEffectProvider {
    fun isAvailable(type: AudioEffectType): Boolean
    fun create(type: AudioEffectType, audioSessionId: Int): AudioEffectAdapter?
}

/** Owns explicitly requested native effects on a caller-owned live recording session. */
class AudioEffects(
    private val audioSessionId: Int,
    private val provider: AudioEffectProvider = AndroidAudioEffectProvider()
) : AutoCloseable {
    init { require(audioSessionId > 0) { "Effects require a positive recording session ID" } }
    private val lock = Any()
    private val effects = linkedMapOf<AudioEffectType, AudioEffectAdapter>()
    private var closed = false

    /** Query failure is a failure, not a manufactured unsupported capability. */
    fun getCapabilities(): Result<Map<AudioEffectType, Boolean>> = synchronized(lock) {
        runCatching { AudioEffectType.entries.associateWith { provider.isAvailable(it) } }
    }

    /** Reports accepted native activation, not measured signal-processing quality. */
    fun getEnabledEffects(): Set<AudioEffectType> = synchronized(lock) { effects.keys.toSet() }

    fun enable(type: AudioEffectType): Result<Unit> = synchronized(lock) {
        runCatching {
            check(!closed) { "Effects are closed" }
            if (!effects.containsKey(type)) {
                if (!provider.isAvailable(type)) throw UnsupportedOperationException("Effect unavailable: $type")
                val effect = checkNotNull(provider.create(type, audioSessionId)) { "Effect creation returned null: $type" }
                try { effect.enable() } catch (failure: Exception) {
                    try { effect.release() } catch (cleanup: Exception) {
                        if (failure !== cleanup) failure.addSuppressed(cleanup)
                    }
                    throw failure
                }
                effects[type] = effect
            }
        }
    }

    fun disable(type: AudioEffectType): Result<Unit> = synchronized(lock) {
        runCatching {
            check(!closed) { "Effects are closed" }
            effects.remove(type)?.release()
            Unit
        }
    }

    override fun close() = synchronized(lock) {
        closed = true
        val owned = effects.values.toList()
        effects.clear()
        var failure: Exception? = null
        for (effect in owned) try { effect.release() } catch (cleanup: Exception) {
            if (failure == null) failure = cleanup else if (failure !== cleanup) failure.addSuppressed(cleanup)
        }
        failure?.let { throw it }
        Unit
    }
}
