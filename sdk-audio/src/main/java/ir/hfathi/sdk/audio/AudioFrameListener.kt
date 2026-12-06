package ir.hfathi.sdk.audio

import ir.hfathi.sdk.core.models.AudioFrame

fun interface AudioFrameListener {
    fun onAudioFrame(frame: AudioFrame)
}