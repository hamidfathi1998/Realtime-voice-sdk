package ir.hfathi.sdk.audio

interface AudioDeviceListener {
    fun onInputDeviceChanged(device: AudioDevice.Microphone?)
    fun onOutputDeviceChanged(device: AudioDevice.Speaker?)
}