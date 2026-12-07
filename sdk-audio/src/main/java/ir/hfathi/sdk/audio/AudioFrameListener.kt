package ir.hfathi.sdk.audio

import ir.hfathi.sdk.core.models.AudioFrame

/**
 * AndroidAudioRecorder invokes this synchronously on its capture thread. Do not
 * block; listener removal/stop waits for an in-flight callback. Throwing an
 * Exception drops that chunk but does not stop capture. Frames own their PCM.
 */
fun interface AudioFrameListener {
    fun onAudioFrame(frame: AudioFrame)
}
