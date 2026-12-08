package ir.hfathi.sdk.audio

/** Explicit opt-in capture effects; the ordinary recording factory still enables none. */
class EffectAudioRecordPlatform(
    requestedEffects: Set<AudioEffectType>,
    private val provider: AudioEffectProvider = AndroidAudioEffectProvider(),
    private val platform: AudioRecordPlatform = AndroidAudioRecordPlatform()
) : AudioRecordPlatform {
    private val requested = requestedEffects.toSet()
    override fun minimumBufferSize(config: RecordingConfig): Int = platform.minimumBufferSize(config)
    override fun create(config: RecordingConfig): AudioRecordAdapter =
        EffectAudioRecordAdapter(platform.create(config), requested, provider)
}

internal class EffectAudioRecordAdapter(
    private val record: AudioRecordAdapter,
    private val requested: Set<AudioEffectType>,
    private val provider: AudioEffectProvider
) : AudioRecordAdapter {
    private var effects: AudioEffects? = null
    private var released = false
    override val isInitialized: Boolean get() = record.isInitialized
    override val audioSessionId: Int get() = record.audioSessionId
    override fun startRecording() {
        check(!released) { "Recording handle is released" }
        if (requested.isNotEmpty()) {
            val owned = effects ?: AudioEffects(audioSessionId, provider).also { effects = it }
            requested.forEach { owned.enable(it).getOrThrow() }
        }
        record.startRecording()
    }
    override fun read(samples: ShortArray, offset: Int, size: Int): Int = record.read(samples, offset, size)
    override fun stop() = record.stop()
    override fun release() {
        if (released) return
        released = true
        var failure: Exception? = null
        try { effects?.close() } catch (cleanup: Exception) { failure = cleanup }
        try { record.release() } catch (cleanup: Exception) {
            if (failure == null) failure = cleanup else if (failure !== cleanup) failure.addSuppressed(cleanup)
        }
        failure?.let { throw it }
    }
}
