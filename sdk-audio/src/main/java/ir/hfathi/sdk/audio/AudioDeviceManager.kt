package ir.hfathi.sdk.audio

interface AudioDeviceManager {
    fun getAvailableInputDevices(): List<AudioDevice.Microphone>
    fun getAvailableOutputDevices(): List<AudioDevice.Speaker>
    fun selectInputDevice(deviceId: Int): Result<Unit>
    fun selectOutputDevice(deviceId: Int): Result<Unit>
    fun getSelectedInputDevice(): AudioDevice.Microphone?
    fun getSelectedOutputDevice(): AudioDevice.Speaker?
    fun addDeviceListener(listener: AudioDeviceListener): Unit
}