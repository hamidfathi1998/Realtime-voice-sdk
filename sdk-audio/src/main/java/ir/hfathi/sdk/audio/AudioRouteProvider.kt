package ir.hfathi.sdk.audio

/**
 * Optional live-stream routing capability. A successful preference is not proof of
 * the hardware's actual routed device. Null requests Android's system default.
 * Observations report topology changes; callers must close their subscription.
 */
interface AudioRouteProvider : AudioDeviceProvider {
    fun preferInput(deviceId: Int?): Boolean
    fun preferOutput(deviceId: Int?): Boolean
    fun observe(onChanged: () -> Unit): AutoCloseable
}
