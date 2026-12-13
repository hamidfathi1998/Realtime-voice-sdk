package ir.hfathi.sdk.audio

class FakeAudioDeviceManager(
    private val inputs: List<AudioDevice.Microphone> = defaultInputs,
    private val outputs: List<AudioDevice.Speaker> = defaultOutputs
) : AudioDeviceManager {

    private var selectedInput: AudioDevice.Microphone? = null
    private var selectedOutput: AudioDevice.Speaker? = null
    private val listeners = mutableListOf<AudioDeviceListener>()

    override fun getAvailableInputDevices(): List<AudioDevice.Microphone> = inputs

    override fun getAvailableOutputDevices(): List<AudioDevice.Speaker> = outputs

    override fun selectInputDevice(deviceId: Int): Result<Unit> {
        val device = inputs.firstOrNull { it.id == deviceId }
            ?: return Result.failure(
                IllegalArgumentException("Input device not found: $deviceId")
            )

        selectedInput = device
        listeners.forEach { it.onInputDeviceChanged(device) }
        return Result.success(Unit)
    }

    override fun selectOutputDevice(deviceId: Int): Result<Unit> {
        val device = outputs.firstOrNull { it.id == deviceId }
            ?: return Result.failure(
                IllegalArgumentException("Output device not found: $deviceId")
            )

        selectedOutput = device
        listeners.forEach { it.onOutputDeviceChanged(device) }
        return Result.success(Unit)
    }

    override fun getSelectedInputDevice(): AudioDevice.Microphone? = selectedInput

    override fun getSelectedOutputDevice(): AudioDevice.Speaker? = selectedOutput

    override fun addDeviceListener(listener: AudioDeviceListener) {
        listeners += listener
    }

    override fun removeDeviceListener(listener: AudioDeviceListener) {
        listeners -= listener
    }

    companion object {
        private val defaultInputs = listOf(
            AudioDevice.Microphone(
                id = 1,
                name = "Built-in microphone",
                source = 1,
                sampleRate = 16_000,
                bufferSize = 2_048
            ),
            AudioDevice.Microphone(
                id = 2,
                name = "Bluetooth microphone",
                source = 7,
                sampleRate = 16_000,
                bufferSize = 1_024
            )
        )

        private val defaultOutputs = listOf(
            AudioDevice.Speaker(
                id = 10,
                name = "Earpiece",
                streamType = 0,
                maxVolume = 10,
                currentVolume = 5
            ),
            AudioDevice.Speaker(
                id = 11,
                name = "Speaker",
                streamType = 0,
                maxVolume = 15,
                currentVolume = 8
            )
        )
    }
}
