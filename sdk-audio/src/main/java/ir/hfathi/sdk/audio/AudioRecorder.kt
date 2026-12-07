package ir.hfathi.sdk.audio

/** Implemented by [AndroidAudioRecorder]; permission prompts remain the host's job. */
interface AudioRecorder {
    fun start(): Result<Unit>
    fun stop(): Result<Unit>
    fun pause(): Result<Unit>
    fun resume(): Result<Unit>
    fun isRecording(): Boolean
    fun setAudioListener(listener: AudioFrameListener): Unit
    fun getMetrics(): RecordingMetrics
}
