package ir.hfathi.sdk.audio

import android.annotation.SuppressLint
import android.media.AudioRecord

/** All direct Android AudioRecord calls live here; tests replace the platform seam. */
internal class AndroidAudioRecordPlatform : AudioRecordPlatform {
    override fun minimumBufferSize(config: RecordingConfig): Int = AudioRecord.getMinBufferSize(
        config.sampleRate, config.channelConfig, config.audioFormat
    )

    @SuppressLint("MissingPermission") // The host owns permission checks/prompts; failures propagate to the factory.
    override fun create(config: RecordingConfig): AudioRecordAdapter = AndroidAudioRecordAdapter(
        AudioRecord(config.audioSource, config.sampleRate, config.channelConfig, config.audioFormat, config.bufferSize)
    )
}

internal class AndroidAudioRecordAdapter(private val record: AudioRecord) : AudioRecordAdapter {
    override val isInitialized: Boolean get() = record.state == AudioRecord.STATE_INITIALIZED
    override val audioSessionId: Int get() = record.audioSessionId

    @SuppressLint("MissingPermission") // Does not prompt; revoked permissions fail to the owner.
    override fun startRecording() = record.startRecording()

    override fun read(samples: ShortArray, offset: Int, size: Int): Int =
        record.read(samples, offset, size, AudioRecord.READ_BLOCKING)

    override fun stop() = record.stop()
    override fun release() = record.release()
}
