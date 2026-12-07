package ir.hfathi.sdk.audio

/**
 * Injectable, low-level AudioRecord boundary. No thread or recorder lifecycle engine.
 * The owner serializes calls, handles partial reads/errors and releases a successful
 * allocation. Host apps declare/grant RECORD_AUDIO and own all permission prompts.
 */
interface AudioRecordAdapter {
    val isInitialized: Boolean
    val audioSessionId: Int
    fun startRecording()

    /**
     * Blocking read: offset, size and returned count are SHORT SAMPLES, not bytes.
     * Platform negative error codes/exceptions pass through unchanged.
     */
    fun read(samples: ShortArray, offset: Int, size: Int): Int
    fun stop()
    fun release()
}

/** Device support/allocation seam, allowing deterministic fakes without a microphone. */
interface AudioRecordPlatform {
    fun minimumBufferSize(config: RecordingConfig): Int
    fun create(config: RecordingConfig): AudioRecordAdapter
}
